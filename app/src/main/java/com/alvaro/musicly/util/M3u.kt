package com.alvaro.musicly.util

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.alvaro.musicly.data.local.Song
import java.io.IOException
import java.io.InputStream

object M3u {

    private const val MAX_BYTES = 5L * 1024 * 1024
    private const val MAX_LINES = 100_000

    fun parse(lines: List<String>): List<String> =
        lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

    /** Lee una lista con límite de tamaño y líneas; lanza [IOException] si se excede. */
    fun readLimited(
        input: InputStream,
        maxBytes: Long = MAX_BYTES,
        maxLines: Int = MAX_LINES,
    ): List<String> {
        val lines = mutableListOf<String>()
        var total = 0L
        input.bufferedReader().use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                total += line.length + 1
                if (total > maxBytes) throw IOException("La lista M3U supera el tamaño máximo")
                if (lines.size >= maxLines) throw IOException("La lista M3U tiene demasiadas líneas")
                lines += line
            }
        }
        return lines
    }

    fun build(songs: List<Song>): String = buildString {
        appendLine("#EXTM3U")
        songs.forEach { song ->
            appendLine("#EXTINF:${song.durationMs / 1000},${song.artist} - ${song.title}")
            appendLine(song.filePath ?: song.contentUri)
        }
    }

    fun displayName(context: Context, uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
}
