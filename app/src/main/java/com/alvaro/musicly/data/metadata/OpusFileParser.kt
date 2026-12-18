package com.alvaro.musicly.data.metadata

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class OpusMetadata(
    val title: String?,
    val artist: String?,
    val album: String?,
    val genre: String? = null,
    val year: Int?,
    val trackNumber: Int?,
    val durationMs: Long,
)

/**
 * Lector mínimo de archivos Ogg/Opus (.opus) para API 24, donde MediaStore y
 * MediaMetadataRetriever no los indexan como audio.
 *
 * Extrae las etiquetas Vorbis/OpusTags y la duración desde el número de
 * granule de la última página Ogg (reloj Opus a 48 kHz).
 */
object OpusFileParser {

    private const val OPUS_SAMPLE_RATE = 48_000L

    fun parse(file: File): OpusMetadata? {
        if (!file.isFile || !file.canRead()) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLength = raf.length()
                if (fileLength <= 0) return@use null

                val head = ByteArray(minOf(fileLength, 131_072L).toInt())
                raf.seek(0)
                raf.readFully(head)

                val opusHeadIndex = indexOf(head, "OpusHead".toByteArray(Charsets.US_ASCII))
                val preSkip = if (opusHeadIndex >= 0 && opusHeadIndex + 12 <= head.size) {
                    ByteBuffer.wrap(head, opusHeadIndex + 10, 2)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .short.toInt() and 0xFFFF
                } else {
                    0
                }

                val tags = parseComments(head, indexOf(head, "OpusTags".toByteArray(Charsets.US_ASCII)))
                val durationMs = readDurationMs(raf, fileLength, preSkip)

                OpusMetadata(
                    title = tags["title"]?.takeIf { it.isNotBlank() },
                    artist = tags["artist"]?.takeIf { it.isNotBlank() },
                    album = tags["album"]?.takeIf { it.isNotBlank() },
                    genre = tags["genre"]?.takeIf { it.isNotBlank() },
                    year = tags["date"]?.take(4)?.toIntOrNull(),
                    trackNumber = tags["tracknumber"]?.substringBefore('/')?.trim()?.toIntOrNull(),
                    durationMs = durationMs,
                )
            }
        }.getOrNull()
    }

    private fun parseComments(data: ByteArray, tagsIndex: Int): Map<String, String> {
        if (tagsIndex < 0) return emptyMap()
        val result = mutableMapOf<String, String>()
        val buffer = ByteBuffer.wrap(data, tagsIndex + 8, data.size - tagsIndex - 8)
            .order(ByteOrder.LITTLE_ENDIAN)

        runCatching {
            val vendorLength = buffer.int
            if (vendorLength < 0 || vendorLength > buffer.remaining()) return@runCatching
            buffer.position(buffer.position() + vendorLength)
            val commentCount = buffer.int
            if (commentCount < 0) return@runCatching
            repeat(commentCount) {
                if (buffer.remaining() < 4) return@runCatching
                val length = buffer.int
                if (length < 0 || length > buffer.remaining()) return@runCatching
                val bytes = ByteArray(length)
                buffer.get(bytes)
                val comment = String(bytes, Charsets.UTF_8)
                val separator = comment.indexOf('=')
                if (separator > 0) {
                    val key = comment.substring(0, separator).lowercase()
                    val value = comment.substring(separator + 1).trim()
                    if (value.isNotEmpty()) result.putIfAbsent(key, value)
                }
            }
        }
        return result
    }

    private fun readDurationMs(raf: RandomAccessFile, fileLength: Long, preSkip: Int): Long {
        val tailLength = minOf(fileLength, 65_536L).toInt()
        val tail = ByteArray(tailLength)
        raf.seek(fileLength - tailLength)
        raf.readFully(tail)

        val oggSignature = "OggS".toByteArray(Charsets.US_ASCII)
        var searchFrom = tailLength - 4
        while (searchFrom >= 0) {
            val index = lastIndexOf(tail, oggSignature, searchFrom)
            if (index < 0) break
            if (index + 14 <= tailLength) {
                val granule = ByteBuffer.wrap(tail, index + 6, 8)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .long
                if (granule > 0) {
                    val samples = (granule - preSkip).coerceAtLeast(0)
                    return samples * 1000L / OPUS_SAMPLE_RATE
                }
            }
            searchFrom = index - 1
        }
        return 0L
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray): Int {
        if (pattern.isEmpty() || data.size < pattern.size) return -1
        outer@ for (i in 0..data.size - pattern.size) {
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun lastIndexOf(data: ByteArray, pattern: ByteArray, start: Int): Int {
        if (pattern.isEmpty() || data.size < pattern.size) return -1
        val from = start.coerceAtMost(data.size - pattern.size)
        for (i in from downTo 0) {
            var match = true
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
        }
        return -1
    }
}
