package com.alvaro.musicly.util

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.alvaro.musicly.data.local.Song

object M3u {

    fun parse(lines: List<String>): List<String> =
        lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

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
