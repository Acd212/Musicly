package com.acd212.musicly.playback

import kotlinx.serialization.Serializable

/**
 * Preajuste de ecualizador: 10 bandas con ganancia en dB y preamp en dB.
 *
 * Es serializable para persistir los preajustes personalizados del usuario
 * como JSON en SharedPreferences (lo gestiona [PlaybackEffects]).
 */
@Serializable
data class EqPreset(
    val name: String,
    val bandsDb: List<Float>,
    val preampDb: Float = 0f,
    val builtIn: Boolean = false,
)

/**
 * Definición fija de bandas y catálogo de preajustes integrados.
 *
 * Las frecuencias son las clásicas de 10 bandas (31 Hz – 16 kHz); la primera
 * banda se procesa como low-shelf, las centrales como peaking y la última
 * como high-shelf (ver [MusiclyEqAudioProcessor]).
 */
object EqualizerPresets {

    const val BAND_COUNT = 10
    const val MIN_GAIN_DB = -12f
    const val MAX_GAIN_DB = 12f
    const val MIN_PREAMPS_DB = -12f
    const val MAX_PREAMPS_DB = 12f

    /** Nombre que se muestra cuando los valores no coinciden con ningún preajuste. */
    const val CUSTOM_NAME = "Personalizado"

    val BAND_FREQUENCIES_HZ = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)

    private fun preset(name: String, preampDb: Float, vararg bandsDb: Float): EqPreset =
        EqPreset(name = name, bandsDb = bandsDb.toList(), preampDb = preampDb, builtIn = true)

    val FLAT: EqPreset = preset(
        "Flat", 0f,
        0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
    )

    val BUILT_IN: List<EqPreset> = listOf(
        FLAT,
        preset(
            "Rock", -3f,
            8f, 5f, 2f, -1f, -2f, 0f, 2f, 4f, 7f, 8f,
        ),
        preset(
            "Pop", 0f,
            -2f, 0f, 2f, 4f, 3f, 1f, -1f, -2f, -1f, 0f,
        ),
        preset(
            "Jazz", -1f,
            4f, 3f, 1f, 2f, -1f, -1f, 0f, 2f, 3f, 4f,
        ),
        preset(
            "Clásica", 0f,
            5f, 3f, 2f, 1f, -1f, -2f, -2f, -1f, 1f, 3f,
        ),
        preset(
            "Vocal", 0f,
            -4f, -2f, 0f, 3f, 5f, 5f, 3f, 1f, -2f, -4f,
        ),
        preset(
            "Bass Boost", -6f,
            10f, 9f, 7f, 4f, 1f, -1f, -2f, -2f, -3f, -3f,
        ),
        preset(
            "Treble Boost", -3f,
            -3f, -2f, -1f, 0f, 1f, 2f, 4f, 6f, 9f, 10f,
        ),
        preset(
            "Electrónica", -4f,
            8f, 6f, 3f, 0f, -1f, 0f, 1f, 3f, 6f, 7f,
        ),
    )

    /** Deja las bandas en [BAND_COUNT] valores acotados a -12..+12 dB. */
    fun sanitizeBands(bandsDb: List<Float>): List<Float> = List(BAND_COUNT) { index ->
        bandsDb.getOrElse(index) { 0f }.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
    }

    fun sanitizeBands(values: FloatArray): FloatArray = FloatArray(BAND_COUNT) { index ->
        values.getOrElse(index) { 0f }.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
    }

    fun sanitizePreamp(preampDb: Float): Float =
        preampDb.coerceIn(MIN_PREAMPS_DB, MAX_PREAMPS_DB)

    /** Primer preajuste de [candidates] con valores (y preamp) iguales, o null. */
    fun matchingPreset(
        bandsDb: FloatArray,
        preampDb: Float,
        candidates: List<EqPreset>,
    ): EqPreset? = candidates.firstOrNull { preset ->
        if (kotlin.math.abs(preset.preampDb - preampDb) > EPSILON_DB) {
            false
        } else {
            preset.bandsDb.size == BAND_COUNT &&
                bandsDb.indices.all { index ->
                    kotlin.math.abs(preset.bandsDb[index] - bandsDb[index]) <= EPSILON_DB
                }
        }
    }

    private const val EPSILON_DB = 0.01f
}
