package com.alvaro.musicly.data.download

/**
 * Puente JNI con LAME (libmp3lame compilada para la ABI del dispositivo).
 * Cada instancia nativa se identifica con un handle opaco.
 */
object LameEncoder {

    init {
        System.loadLibrary("lame")
    }

    external fun nativeInit(sampleRate: Int, channels: Int, bitrateKbps: Int): Long
    external fun nativeEncode(
        handle: Long,
        pcm: ShortArray,
        samplesPerChannel: Int,
        out: ByteArray,
    ): Int
    external fun nativeFlush(handle: Long, out: ByteArray): Int
    external fun nativeClose(handle: Long)
}
