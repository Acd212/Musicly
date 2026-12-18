package com.alvaro.musicly.data.metadata

import android.graphics.BitmapFactory
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Lector/escritor de etiquetas Vorbis Comment para Ogg/Opus (.opus).
 *
 * jaudiotagger 2.2.3 no soporta Opus (espera el encabezado Vorbis), así que
 * se reescriben las páginas Ogg de cabecera (OpusTags) y se renumeran las
 * páginas de audio. La carátula se guarda como METADATA_BLOCK_PICTURE.
 */
object OpusVorbisTagEditor {

    private const val OPUS_TAGS = "OpusTags"
    private const val MAX_SEGMENTS_PER_PAGE = 255
    private const val MAX_SEGMENT_SIZE = 255

    private val CRC_TABLE = IntArray(256) { index ->
        var value = index shl 24
        repeat(8) {
            value = if (value and 0x80000000.toInt() != 0) {
                (value shl 1) xor 0x04c11db7
            } else {
                value shl 1
            }
        }
        value
    }

    private val MANAGED_KEYS = mapOf(
        "TITLE" to { tags: EditableTags -> tags.title },
        "ARTIST" to { tags: EditableTags -> tags.artist },
        "ALBUMARTIST" to { tags: EditableTags -> tags.albumArtist },
        "ALBUM" to { tags: EditableTags -> tags.album },
        "GENRE" to { tags: EditableTags -> tags.genre },
        "DATE" to { tags: EditableTags -> normalizeNumber(tags.year) },
        "TRACKNUMBER" to { tags: EditableTags -> normalizeNumber(tags.trackNumber) },
        "DISCNUMBER" to { tags: EditableTags -> normalizeNumber(tags.discNumber) },
        "COMPOSER" to { tags: EditableTags -> tags.composer },
        "COMMENT" to { tags: EditableTags -> tags.comment },
        "LYRICS" to { tags: EditableTags -> tags.lyrics },
    )

    private data class OggPage(
        val raw: ByteArray,
        val headerType: Int,
        val serial: Int,
        val seq: Int,
        val lacing: IntArray,
        val payload: ByteArray,
    )

    private data class ParsedTags(
        val vendor: String,
        val comments: List<String>,
    )

    private data class OggHead(
        val serial: Int,
        val firstTagsSeq: Int,
        val oldTagsPageCount: Int,
        val firstTagsPageOffset: Long,
        val audioOffset: Long,
        val tagsPacket: ByteArray,
    )

    fun read(file: File): EditableTags? = runCatching {
        if (!file.isFile || !file.canRead()) return null
        val head = RandomAccessFile(file, "r").use { raf -> readHead(raf) } ?: return null
        val parsed = parseTagPacket(head.tagsPacket) ?: return null
        val map = mutableMapOf<String, String>()
        for (comment in parsed.comments) {
            val separator = comment.indexOf('=')
            if (separator <= 0) continue
            val key = comment.substring(0, separator).uppercase()
            val value = comment.substring(separator + 1)
            if (value.isNotBlank()) map.putIfAbsent(key, value)
        }
        EditableTags(
            title = map["TITLE"].orEmpty(),
            artist = map["ARTIST"].orEmpty(),
            albumArtist = map["ALBUMARTIST"] ?: map["ALBUM ARTIST"].orEmpty(),
            album = map["ALBUM"].orEmpty(),
            genre = map["GENRE"].orEmpty(),
            year = map["DATE"] ?: map["YEAR"].orEmpty(),
            trackNumber = map["TRACKNUMBER"] ?: map["TRACK"].orEmpty(),
            discNumber = map["DISCNUMBER"] ?: map["DISC"].orEmpty(),
            composer = map["COMPOSER"].orEmpty(),
            comment = map["COMMENT"] ?: map["DESCRIPTION"].orEmpty(),
            lyrics = map["LYRICS"] ?: map["UNSYNCEDLYRICS"].orEmpty(),
            artworkBytes = extractPicture(map["METADATA_BLOCK_PICTURE"]),
        )
    }.getOrNull()

    fun write(
        file: File,
        tags: EditableTags,
        newArtwork: ByteArray?,
        removeArtwork: Boolean,
    ) {
        val input = RandomAccessFile(file, "r")
        try {
            val head = readHead(input) ?: error("No es un archivo Opus/Ogg válido")
            val parsed = parseTagPacket(head.tagsPacket) ?: error("Etiquetas Opus ilegibles")
            val comments = mutableListOf<String>()
            val changedKeys = MANAGED_KEYS.keys + setOf(
                "ALBUM ARTIST", "YEAR", "TRACK", "DISC", "DESCRIPTION", "UNSYNCEDLYRICS",
                "METADATA_BLOCK_PICTURE", "COVERART", "COVERARTMIME",
            )
            for (comment in parsed.comments) {
                val key = comment.substringBefore('=').uppercase()
                if (key !in changedKeys) comments += comment
            }
            for ((key, valueOf) in MANAGED_KEYS) {
                val value = valueOf(tags).trim()
                if (value.isNotEmpty()) comments += "$key=$value"
            }
            if (removeArtwork || newArtwork != null) {
                // Las claves de imagen ya se descartaron en el bucle anterior.
            }
            if (newArtwork != null) {
                comments += "METADATA_BLOCK_PICTURE=" + buildPictureComment(newArtwork)
            }

            val packet = buildTagPacket(parsed.vendor, comments)
            val newTagPages = buildTagPages(
                packet = packet,
                serial = head.serial,
                firstSeq = head.firstTagsSeq,
            )
            val delta = newTagPages.size - head.oldTagsPageCount

            val outputFile = File(file.parentFile, file.name + ".rewrite")
            runCatching { outputFile.delete() }
            RandomAccessFile(outputFile, "rw").use { output ->
                // Página 0 (OpusHead) intacta.
                input.seek(0)
                val headerBytes = ByteArray(head.firstTagsPageOffset.toInt())
                input.readFully(headerBytes)
                output.write(headerBytes)

                for (page in newTagPages) output.write(page)

                input.seek(head.audioOffset)
                while (true) {
                    val page = readPage(input) ?: break
                    val raw = page.raw
                    if (delta != 0) writeIntLE(raw, 18, page.seq + delta)
                    zeroCrc(raw)
                    writeIntLE(raw, 22, oggCrc(raw))
                    output.write(raw)
                }
            }
            input.close()
            if (!outputFile.renameTo(file)) {
                file.delete()
                if (!outputFile.renameTo(file)) {
                    outputFile.delete()
                    error("No se pudo reemplazar el archivo Opus")
                }
            }
        } finally {
            runCatching { input.close() }
        }
    }

    private fun readHead(raf: RandomAccessFile): OggHead? {
        raf.seek(0)
        var firstTagsPageOffset = -1L
        var audioOffset = -1L
        var firstTagsSeq = -1
        var serial = 0
        var oldTagsPageCount = 0
        val packets = mutableListOf<ByteArray>()
        val current = ByteArrayOutputStream()
        var pageIndex = 0

        while (packets.size < 2) {
            if (pageIndex == 1) firstTagsPageOffset = raf.filePointer
            val page = readPage(raf) ?: return null
            if (pageIndex == 0) serial = page.serial
            var payloadOffset = 0
            for (lacing in page.lacing) {
                if (packets.size == 1 && current.size() == 0 && firstTagsSeq == -1) {
                    firstTagsSeq = page.seq
                }
                if (payloadOffset + lacing > page.payload.size) return null
                current.write(page.payload, payloadOffset, lacing)
                payloadOffset += lacing
                if (lacing < MAX_SEGMENT_SIZE) {
                    packets += current.toByteArray()
                    current.reset()
                }
            }
            pageIndex++
        }
        audioOffset = raf.filePointer
        oldTagsPageCount = pageIndex - 1
        val headPacket = packets.firstOrNull() ?: return null
        val tagsPacket = packets.getOrNull(1) ?: return null
        if (headPacket.size < 8 || String(headPacket, 0, 8, Charsets.US_ASCII) != "OpusHead") return null
        if (tagsPacket.size < 8 || String(tagsPacket, 0, 8, Charsets.US_ASCII) != OPUS_TAGS) return null
        if (firstTagsPageOffset < 0 || firstTagsSeq < 0 || audioOffset <= firstTagsPageOffset) return null
        return OggHead(
            serial = serial,
            firstTagsSeq = firstTagsSeq,
            oldTagsPageCount = oldTagsPageCount,
            firstTagsPageOffset = firstTagsPageOffset,
            audioOffset = audioOffset,
            tagsPacket = tagsPacket,
        )
    }

    private fun readPage(raf: RandomAccessFile): OggPage? {
        val first = raf.read()
        if (first == -1) return null
        val header = ByteArray(27)
        header[0] = first.toByte()
        raf.readFully(header, 1, 26)
        if (String(header, 0, 4, Charsets.US_ASCII) != "OggS") return null
        val headerType = header[5].toInt() and 0xff
        val serial = readIntLE(header, 14)
        val seq = readIntLE(header, 18)
        val segmentCount = header[26].toInt() and 0xff
        val segmentTable = ByteArray(segmentCount)
        if (segmentCount > 0) raf.readFully(segmentTable)
        val lacing = IntArray(segmentCount) { segmentTable[it].toInt() and 0xff }
        val payloadLength = lacing.sum()
        val payload = ByteArray(payloadLength)
        if (payloadLength > 0) raf.readFully(payload)
        val raw = ByteArray(27 + segmentCount + payloadLength)
        System.arraycopy(header, 0, raw, 0, 27)
        if (segmentCount > 0) System.arraycopy(segmentTable, 0, raw, 27, segmentCount)
        if (payloadLength > 0) System.arraycopy(payload, 0, raw, 27 + segmentCount, payloadLength)
        return OggPage(raw, headerType, serial, seq, lacing, payload)
    }

    private fun parseTagPacket(packet: ByteArray): ParsedTags? {
        if (packet.size < 16) return null
        if (String(packet, 0, 8, Charsets.US_ASCII) != OPUS_TAGS) return null
        return runCatching {
            val buffer = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
            buffer.position(8)
            val vendorLength = buffer.int
            if (vendorLength < 0 || vendorLength > buffer.remaining()) return null
            val vendorBytes = ByteArray(vendorLength)
            buffer.get(vendorBytes)
            val vendor = String(vendorBytes, Charsets.UTF_8)
            val count = buffer.int
            if (count < 0) return null
            val comments = mutableListOf<String>()
            repeat(count) {
                if (buffer.remaining() < 4) return null
                val length = buffer.int
                if (length < 0 || length > buffer.remaining()) return null
                val bytes = ByteArray(length)
                buffer.get(bytes)
                comments += String(bytes, Charsets.UTF_8)
            }
            ParsedTags(vendor, comments)
        }.getOrNull()
    }

    private fun buildTagPacket(vendor: String, comments: List<String>): ByteArray {
        val vendorBytes = vendor.toByteArray(Charsets.UTF_8)
        val commentBytes = comments.map { it.toByteArray(Charsets.UTF_8) }
        val out = ByteArrayOutputStream()
        out.write(OPUS_TAGS.toByteArray(Charsets.US_ASCII))
        writeIntLE(out, vendorBytes.size)
        out.write(vendorBytes)
        writeIntLE(out, commentBytes.size)
        for (bytes in commentBytes) {
            writeIntLE(out, bytes.size)
            out.write(bytes)
        }
        return out.toByteArray()
    }

    private fun buildTagPages(packet: ByteArray, serial: Int, firstSeq: Int): List<ByteArray> {
        val lacing = mutableListOf<Int>()
        var remaining = packet.size
        while (remaining >= MAX_SEGMENT_SIZE) {
            lacing += MAX_SEGMENT_SIZE
            remaining -= MAX_SEGMENT_SIZE
        }
        lacing += remaining

        val pages = mutableListOf<ByteArray>()
        var segmentIndex = 0
        var payloadOffset = 0
        var pageIndex = 0
        while (segmentIndex < lacing.size) {
            val count = minOf(MAX_SEGMENTS_PER_PAGE, lacing.size - segmentIndex)
            val pageLacing = lacing.subList(segmentIndex, segmentIndex + count)
            val payloadLength = pageLacing.sum()
            val raw = ByteArray(27 + count + payloadLength)
            raw[0] = 'O'.code.toByte()
            raw[1] = 'g'.code.toByte()
            raw[2] = 'g'.code.toByte()
            raw[3] = 'S'.code.toByte()
            raw[4] = 0
            raw[5] = if (pageIndex == 0) 0 else 0x01
            writeLongLE(raw, 6, 0L)
            writeIntLE(raw, 14, serial)
            writeIntLE(raw, 18, firstSeq + pageIndex)
            writeIntLE(raw, 22, 0)
            raw[26] = count.toByte()
            for (i in 0 until count) {
                raw[27 + i] = pageLacing[i].toByte()
            }
            val payloadStart = 27 + count
            System.arraycopy(packet, payloadOffset, raw, payloadStart, payloadLength)
            payloadOffset += payloadLength
            writeIntLE(raw, 22, oggCrc(raw))
            pages += raw
            segmentIndex += count
            pageIndex++
        }
        return pages
    }

    private fun buildPictureComment(bytes: ByteArray): String {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth.coerceAtLeast(0)
        val height = bounds.outHeight.coerceAtLeast(0)
        val mime = "image/jpeg".toByteArray(Charsets.US_ASCII)
        val description = "Cover".toByteArray(Charsets.UTF_8)
        val buffer = ByteBuffer.allocate(32 + mime.size + description.size + bytes.size)
            .order(ByteOrder.BIG_ENDIAN)
        buffer.putInt(3) // front cover
        buffer.putInt(mime.size)
        buffer.put(mime)
        buffer.putInt(description.size)
        buffer.put(description)
        buffer.putInt(width)
        buffer.putInt(height)
        buffer.putInt(24)
        buffer.putInt(0)
        buffer.putInt(bytes.size)
        buffer.put(bytes)
        return Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
    }

    private fun extractPicture(encoded: String?): ByteArray? {
        if (encoded.isNullOrBlank()) return null
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            buffer.int // picture type
            val mimeLength = buffer.int
            if (mimeLength < 0 || mimeLength > buffer.remaining()) return null
            buffer.position(buffer.position() + mimeLength)
            val descriptionLength = buffer.int
            if (descriptionLength < 0 || descriptionLength > buffer.remaining()) return null
            buffer.position(buffer.position() + descriptionLength)
            buffer.int // width
            buffer.int // height
            buffer.int // depth
            buffer.int // colors
            val dataLength = buffer.int
            if (dataLength < 0 || dataLength > buffer.remaining()) return null
            val data = ByteArray(dataLength)
            buffer.get(data)
            data
        }.getOrNull()
    }

    private fun normalizeNumber(value: String): String {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return ""
        return trimmed.toIntOrNull()?.toString() ?: trimmed
    }

    private fun oggCrc(data: ByteArray): Int {
        var crc = 0
        for (byte in data) {
            crc = (crc shl 8) xor CRC_TABLE[((crc ushr 24) xor (byte.toInt() and 0xff)) and 0xff]
        }
        return crc
    }

    private fun zeroCrc(raw: ByteArray) {
        raw[22] = 0
        raw[23] = 0
        raw[24] = 0
        raw[25] = 0
    }

    private fun readIntLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)

    private fun writeIntLE(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xff).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xff).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xff).toByte()
        bytes[offset + 3] = ((value ushr 24) and 0xff).toByte()
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xff)
        out.write((value ushr 8) and 0xff)
        out.write((value ushr 16) and 0xff)
        out.write((value ushr 24) and 0xff)
    }

    private fun writeLongLE(bytes: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) {
            bytes[offset + i] = ((value ushr (8 * i)) and 0xff).toByte()
        }
    }
}
