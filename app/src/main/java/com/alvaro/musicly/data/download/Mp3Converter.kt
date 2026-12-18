package com.alvaro.musicly.data.download

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

/**
 * Convierte un archivo de audio (M4A/AAC, WebM/Opus, OGG…) a MP3:
 * MediaExtractor + MediaCodec decodifican a PCM 16 bits y LAME codifica.
 */
class Mp3Converter {

    suspend fun convert(
        input: File,
        output: File,
        bitrateKbps: Int,
        onProgress: suspend (Int) -> Unit,
        ensureActive: () -> Unit = {},
    ) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var lameHandle = 0L
        try {
            extractor.setDataSource(input.absolutePath)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index)
                    .getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: throw IOException("El archivo no contiene audio")
            extractor.selectTrack(trackIndex)
            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("Formato de audio desconocido")
            val durationUs =
                if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                    inputFormat.getLong(MediaFormat.KEY_DURATION)
                } else {
                    0L
                }

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            val mp3Buffer = ByteArray(64 * 1024)
            val info = MediaCodec.BufferInfo()

            output.parentFile?.mkdirs()
            output.outputStream().use { out ->
                var inputDone = false
                var outputDone = false

                while (!outputDone) {
                    ensureActive()

                    if (!inputDone) {
                        val inIndex = decoder.dequeueInputBuffer(10_000)
                        if (inIndex >= 0) {
                            val inBuffer = decoder.getInputBuffer(inIndex)
                            val size = if (inBuffer != null) extractor.readSampleData(inBuffer, 0) else -1
                            if (size < 0) {
                                decoder.queueInputBuffer(
                                    inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(
                                    inIndex, 0, size, extractor.sampleTime, 0,
                                )
                                extractor.advance()
                                if (durationUs > 0) {
                                    val percent = (extractor.sampleTime.coerceAtLeast(0) * 95 /
                                        durationUs).toInt().coerceIn(0, 95)
                                    onProgress(percent)
                                }
                            }
                        }
                    }

                    when (val outIndex = decoder.dequeueOutputBuffer(info, 10_000)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFormat = decoder.outputFormat
                            sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            pcmEncoding = if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            } else {
                                AudioFormat.ENCODING_PCM_16BIT
                            }
                            if (lameHandle == 0L) {
                                lameHandle = LameEncoder.nativeInit(
                                    sampleRate,
                                    channels,
                                    bitrateKbps,
                                )
                            }
                            if (lameHandle == 0L) throw IOException("LAME no se pudo inicializar")
                        }

                        MediaCodec.INFO_TRY_AGAIN_LATER -> Unit

                        else -> if (outIndex >= 0) {
                            val outBuffer = decoder.getOutputBuffer(outIndex)
                            val isConfig =
                                info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                            if (outBuffer != null && info.size > 0 && !isConfig) {
                                if (lameHandle == 0L) {
                                    lameHandle = LameEncoder.nativeInit(
                                        sampleRate,
                                        channels,
                                        bitrateKbps,
                                    )
                                }
                                outBuffer.position(info.offset)
                                outBuffer.limit(info.offset + info.size)
                                val pcm = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                    val floats = FloatArray(info.size / 4)
                                    outBuffer.order(ByteOrder.nativeOrder())
                                        .asFloatBuffer().get(floats)
                                    ShortArray(floats.size) { index ->
                                        (floats[index].coerceIn(-1f, 1f) * 32767f)
                                            .toInt().toShort()
                                    }
                                } else {
                                    val shorts = ShortArray(info.size / 2)
                                    outBuffer.order(ByteOrder.nativeOrder())
                                        .asShortBuffer().get(shorts)
                                    shorts
                                }
                                val samplesPerChannel = pcm.size / channels
                                if (samplesPerChannel > 0 && lameHandle != 0L) {
                                    val written = LameEncoder.nativeEncode(
                                        lameHandle,
                                        pcm,
                                        samplesPerChannel,
                                        mp3Buffer,
                                    )
                                    if (written < 0) throw IOException("Error al codificar MP3")
                                    if (written > 0) out.write(mp3Buffer, 0, written)
                                }
                            }
                            decoder.releaseOutputBuffer(outIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                outputDone = true
                            }
                        }
                    }
                }

                if (lameHandle != 0L) {
                    val flushed = LameEncoder.nativeFlush(lameHandle, mp3Buffer)
                    if (flushed > 0) out.write(mp3Buffer, 0, flushed)
                }
            }
            onProgress(100)
        } finally {
            if (lameHandle != 0L) LameEncoder.nativeClose(lameHandle)
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }
}
