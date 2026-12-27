package com.acd212.musicly.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Ecualizador paramétrico propio (estilo Poweramp) como `AudioProcessor` de
 * Media3, para la cadena de [androidx.media3.exoplayer.audio.DefaultAudioSink]
 * vía `DefaultAudioSink.DefaultAudioProcessorChain`.
 *
 * Cadena DSP por muestra y canal:
 * 1. Preamp (-12..+12 dB) con suavizado para evitar clics.
 * 2. Banco de 10 filtros biquad RBJ: low-shelf (31 Hz), peaking (62 Hz–8 kHz,
 *    Q = 1.1) y high-shelf (16 kHz), ganancia -12..+12 dB por banda.
 * 3. Soft-clip de salida (codo suave a partir de 0.8) para que boosts fuertes
 *    no recorten en duro.
 *
 * Hilos: los parámetros llegan desde la UI mediante [updateParameters], que
 * publica una instantánea inmutable ([Snapshot], `@Volatile`); el hilo de
 * audio la lee sin bloqueos y recalcula los coeficientes solo cuando cambia
 * la versión. El hot path no asigna memoria (arrays preasignados en
 * `onConfigure`).
 *
 * Bypass: si el ecualizador está desactivado o todo es plano (bandas a 0 y
 * preamp a 0), [queueInput] copia la entrada sin aplicar ningún filtro. El
 * procesador se anuncia activo en `onConfigure` para formatos PCM soportados
 * para que activar/desactivar desde la UI surta efecto en plena reproducción
 * sin esperar a una reconfiguración de la cadena de Media3; para formatos no
 * soportados devuelve `NOT_SET` y la cadena lo salta por completo.
 *
 * Formatos: PCM 16-bit y PCM 32-bit entero y float, mono o multicanal
 * (hasta [MAX_CHANNELS] canales entrelazados). La codificación de salida es
 * siempre la de entrada (procesado in situ sobre el búfer de salida).
 */
@androidx.annotation.OptIn(UnstableApi::class)
class MusiclyEqAudioProcessor : BaseAudioProcessor() {

    /** Instantánea inmutable de parámetros publicada por la UI. */
    private class Snapshot(
        val bandsDb: FloatArray,
        val preampDb: Float,
        val active: Boolean,
        val version: Long,
    )

    private val paramLock = Any()

    @Volatile
    private var snapshot = Snapshot(
        bandsDb = FloatArray(EqualizerPresets.BAND_COUNT),
        preampDb = 0f,
        active = false,
        version = 0L,
    )

    private var versionCounter = 0L

    // --- Estado del hilo de audio (solo se toca desde onConfigure/queueInput) ---

    private var sampleRateHz = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_PCM_16BIT
    private var bytesPerFrame = 0
    private var appliedVersion = -1L
    private var preampTargetLinear = 1f
    private var preampCurrentLinear = 1f

    /** Coeficientes normalizados por banda: b0, b1, b2, a1, a2. */
    private val coefficients = FloatArray(EqualizerPresets.BAND_COUNT * COEFFS_PER_BAND)

    /** false en bandas a 0 dB: se saltan en el bucle por muestra. */
    private val bandActive = BooleanArray(EqualizerPresets.BAND_COUNT)

    /** Historial DF-I por canal y banda: x1, x2, y1, y2. */
    private var states = FloatArray(0)

    /**
     * Publica nuevos parámetros de forma thread-safe. No-op seguro si se llama
     * antes de configurar el procesador: los coeficientes se calcularán en el
     * primer bloque o en [onConfigure].
     */
    fun updateParameters(bandGainsDb: FloatArray, preampDb: Float, active: Boolean) {
        synchronized(paramLock) {
            versionCounter++
            snapshot = Snapshot(
                bandsDb = EqualizerPresets.sanitizeBands(bandGainsDb),
                preampDb = EqualizerPresets.sanitizePreamp(preampDb),
                active = active,
                version = versionCounter,
            )
        }
    }

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        val supported = inputAudioFormat.channelCount in 1..MAX_CHANNELS &&
            inputAudioFormat.sampleRate > 0 &&
            (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
                inputAudioFormat.encoding == C.ENCODING_PCM_32BIT ||
                inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT)
        if (!supported) {
            sampleRateHz = 0
            channelCount = 0
            bytesPerFrame = 0
            return AudioProcessor.AudioFormat.NOT_SET
        }

        val formatChanged = inputAudioFormat.sampleRate != sampleRateHz ||
            inputAudioFormat.channelCount != channelCount ||
            inputAudioFormat.encoding != encoding
        sampleRateHz = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding
        bytesPerFrame = inputAudioFormat.bytesPerFrame

        if (formatChanged) {
            val needed = channelCount * EqualizerPresets.BAND_COUNT * STATE_PER_BAND
            if (states.size != needed) {
                states = FloatArray(needed)
            }
            resetStates()
            appliedVersion = -1L
        }

        val snap = snapshot
        preampTargetLinear = dbToLinear(snap.preampDb)
        preampCurrentLinear = preampTargetLinear
        if (appliedVersion != snap.version) {
            computeCoefficients(snap.bandsDb, sampleRateHz)
            appliedVersion = snap.version
        }
        // Misma codificación de entrada y salida: procesado en sitio.
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        resetStates()
        // Los coeficientes se recalculan si la versión cambió; el preamp se
        // fija al objetivo para no arrastrar una rampa del flujo anterior.
        val snap = snapshot
        preampTargetLinear = dbToLinear(snap.preampDb)
        preampCurrentLinear = preampTargetLinear
        if (appliedVersion != snap.version && sampleRateHz > 0) {
            computeCoefficients(snap.bandsDb, sampleRateHz)
            appliedVersion = snap.version
        }
    }

    override fun onReset() {
        resetStates()
        sampleRateHz = 0
        channelCount = 0
        bytesPerFrame = 0
        appliedVersion = -1L
        preampCurrentLinear = 1f
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        val output = replaceOutputBuffer(remaining)

        if (remaining == 0) {
            output.flip()
            return
        }

        val snap = snapshot
        if (!snap.active || isFlat(snap) || sampleRateHz <= 0 ||
            channelCount <= 0 || bytesPerFrame <= 0
        ) {
            // Bypass: copia sin filtros, preamp ni limitador.
            output.put(inputBuffer)
            output.flip()
            return
        }

        if (appliedVersion != snap.version) {
            computeCoefficients(snap.bandsDb, sampleRateHz)
            appliedVersion = snap.version
            preampTargetLinear = dbToLinear(snap.preampDb)
        }

        val frames = remaining / bytesPerFrame
        val leftoverBytes = remaining - frames * bytesPerFrame
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> processFloatFrames(inputBuffer, output, frames)
            C.ENCODING_PCM_32BIT -> processInt32Frames(inputBuffer, output, frames)
            else -> processInt16Frames(inputBuffer, output, frames)
        }
        // Bytes sueltos de un frame incompleto (fin de flujo): pasan tal cual.
        repeat(leftoverBytes) {
            output.put(inputBuffer.get())
        }
        output.flip()
    }

    // --- Bucle DSP por codificación -------------------------------------------
    // Sin asignaciones: lectura secuencial de la entrada y escritura en el
    // búfer de salida preasignado por BaseAudioProcessor.

    private fun processInt16Frames(input: ByteBuffer, output: ByteBuffer, frames: Int) {
        repeat(frames) {
            advancePreampSmoothing()
            for (channel in 0 until channelCount) {
                val sample = input.short.toFloat() / 32768f
                output.putShort((softClip(processSample(sample, channel)) * 32767f).toInt()
                    .coerceIn(-32768, 32767).toShort())
            }
        }
    }

    private fun processInt32Frames(input: ByteBuffer, output: ByteBuffer, frames: Int) {
        repeat(frames) {
            advancePreampSmoothing()
            for (channel in 0 until channelCount) {
                val sample = input.int.toFloat() / 2147483648f
                val result = softClip(processSample(sample, channel))
                output.putInt((result * 2147483647f).toInt())
            }
        }
    }

    private fun processFloatFrames(input: ByteBuffer, output: ByteBuffer, frames: Int) {
        repeat(frames) {
            advancePreampSmoothing()
            for (channel in 0 until channelCount) {
                output.putFloat(softClip(processSample(input.float, channel)))
            }
        }
    }

    /** Aplica preamp al inicio del frame y el banco biquad del canal. */
    private fun processSample(sample: Float, channel: Int): Float {
        var x = sample * preampCurrentLinear
        val channelBase = channel * EqualizerPresets.BAND_COUNT * STATE_PER_BAND
        for (band in 0 until EqualizerPresets.BAND_COUNT) {
            if (!bandActive[band]) continue
            val c = band * COEFFS_PER_BAND
            val s = channelBase + band * STATE_PER_BAND
            val y = coefficients[c] * x +
                coefficients[c + 1] * states[s] +
                coefficients[c + 2] * states[s + 1] -
                coefficients[c + 3] * states[s + 2] -
                coefficients[c + 4] * states[s + 3]
            val out = flushDenormal(y)
            states[s + 1] = states[s]
            states[s] = x
            states[s + 3] = states[s + 2]
            states[s + 2] = out
            x = out
        }
        return x
    }

    private fun advancePreampSmoothing() {
        val current = preampCurrentLinear
        val target = preampTargetLinear
        if (current != target) {
            preampCurrentLinear = current + (target - current) * PREAMP_SMOOTHING
        }
    }

    /**
     * Soft-clip con codo suave: lineal hasta [SOFT_CLIP_THRESHOLD] y compresión
     * exponencial hacia ±1 después, para evitar el recorte duro del DAC.
     */
    private fun softClip(sample: Float): Float {
        val magnitude = abs(sample)
        if (magnitude <= SOFT_CLIP_THRESHOLD) return sample
        val excess = magnitude - SOFT_CLIP_THRESHOLD
        val compressed = SOFT_CLIP_THRESHOLD +
            (1f - SOFT_CLIP_THRESHOLD) * (1f - kotlin.math.exp(-excess / (1f - SOFT_CLIP_THRESHOLD)))
        return if (sample < 0f) -compressed else compressed
    }

    private fun flushDenormal(value: Float): Float =
        if (value > -DENORMAL_EPSILON && value < DENORMAL_EPSILON) 0f else value

    private fun resetStates() {
        states.fill(0f)
    }

    private fun isFlat(snap: Snapshot): Boolean {
        if (snap.preampDb != 0f) return false
        for (gain in snap.bandsDb) {
            if (gain != 0f) return false
        }
        return true
    }

    // --- Diseño de filtros (RBJ Audio EQ Cookbook) ----------------------------

    private fun computeCoefficients(bandsDb: FloatArray, sampleRate: Int) {
        val sr = sampleRate.toFloat()
        for (band in 0 until EqualizerPresets.BAND_COUNT) {
            val gainDb = bandsDb[band]
            val offset = band * COEFFS_PER_BAND
            if (gainDb == 0f) {
                // Identidad: se salta en el bucle por muestra.
                coefficients[offset] = 1f
                coefficients[offset + 1] = 0f
                coefficients[offset + 2] = 0f
                coefficients[offset + 3] = 0f
                coefficients[offset + 4] = 0f
                bandActive[band] = false
                continue
            }
            bandActive[band] = true
            val frequency = EqualizerPresets.BAND_FREQUENCIES_HZ[band].toFloat()
                .coerceIn(10f, sr * 0.45f)
            val a = 10f.pow(gainDb / 40f)
            val w0 = (2f * PI.toFloat() * frequency / sr).toDouble()
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            var b0 = 1.0
            var b1 = 0.0
            var b2 = 0.0
            var a0 = 1.0
            var a1 = 0.0
            var a2 = 0.0
            when (band) {
                0 -> { // Low-shelf
                    val alpha = sinW0 / (2.0 * SHELF_Q)
                    val sqrtA = sqrt(a.toDouble())
                    b0 = a * ((a + 1) - (a - 1) * cosW0 + 2 * sqrtA * alpha)
                    b1 = 2.0 * a * ((a - 1) - (a + 1) * cosW0)
                    b2 = a * ((a + 1) - (a - 1) * cosW0 - 2 * sqrtA * alpha)
                    a0 = (a + 1) + (a - 1) * cosW0 + 2 * sqrtA * alpha
                    a1 = -2.0 * ((a - 1) + (a + 1) * cosW0)
                    a2 = (a + 1) + (a - 1) * cosW0 - 2 * sqrtA * alpha
                }
                EqualizerPresets.BAND_COUNT - 1 -> { // High-shelf
                    val alpha = sinW0 / (2.0 * SHELF_Q)
                    val sqrtA = sqrt(a.toDouble())
                    b0 = a * ((a + 1) + (a - 1) * cosW0 + 2 * sqrtA * alpha)
                    b1 = -2.0 * a * ((a - 1) + (a + 1) * cosW0)
                    b2 = a * ((a + 1) + (a - 1) * cosW0 - 2 * sqrtA * alpha)
                    a0 = (a + 1) - (a - 1) * cosW0 + 2 * sqrtA * alpha
                    a1 = 2.0 * ((a - 1) - (a + 1) * cosW0)
                    a2 = (a + 1) - (a - 1) * cosW0 - 2 * sqrtA * alpha
                }
                else -> { // Peaking
                    val alpha = sinW0 / (2.0 * PEAKING_Q)
                    b0 = 1 + alpha * a
                    b1 = -2 * cosW0
                    b2 = 1 - alpha * a
                    a0 = 1 + alpha / a
                    a1 = -2 * cosW0
                    a2 = 1 - alpha / a
                }
            }
            coefficients[offset] = (b0 / a0).toFloat()
            coefficients[offset + 1] = (b1 / a0).toFloat()
            coefficients[offset + 2] = (b2 / a0).toFloat()
            coefficients[offset + 3] = (a1 / a0).toFloat()
            coefficients[offset + 4] = (a2 / a0).toFloat()
        }
    }

    private fun dbToLinear(db: Float): Float = 10f.pow(db / 20f)

    private companion object {
        const val COEFFS_PER_BAND = 5 // b0, b1, b2, a1, a2 (normalizados)
        const val STATE_PER_BAND = 4 // x1, x2, y1, y2
        const val MAX_CHANNELS = 8
        const val PEAKING_Q = 1.1
        const val SHELF_Q = 0.707
        const val PREAMP_SMOOTHING = 0.005f
        const val SOFT_CLIP_THRESHOLD = 0.8f
        const val DENORMAL_EPSILON = 1e-18f
    }
}
