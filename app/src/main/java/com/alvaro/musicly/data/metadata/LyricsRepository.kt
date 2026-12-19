package com.alvaro.musicly.data.metadata

import com.alvaro.musicly.data.local.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File

/**
 * Obtiene la letra de una canción: archivo `.lrc`/`.txt` junto al audio o
 * letra incrustada en la etiqueta.
 */
class LyricsRepository {

    suspend fun load(song: Song): String? = withContext(Dispatchers.IO) {
        val path = song.filePath ?: return@withContext null
        val base = path.substringBeforeLast('.', path)
        for (extension in listOf("lrc", "txt")) {
            val file = File("$base.$extension")
            if (file.isFile && file.canRead() && file.length() <= MAX_LYRICS_BYTES) {
                val text = parseLrc(file.readText())
                if (text.isNotBlank()) return@withContext text
            }
        }
        val embedded = runCatching {
            val file = File(path)
            // jaudiotagger no entiende .opus; se lee el Vorbis Comment propio.
            if (path.substringAfterLast('.', "").equals("opus", ignoreCase = true)) {
                OpusVorbisTagEditor.read(file)?.lyrics
            } else {
                AudioFileIO.read(file).tag?.getFirst(FieldKey.LYRICS)
            }
        }.getOrNull()
        embedded?.takeIf { it.isNotBlank() }?.let { parseLrc(it) }
    }

    /** Quita timestamps `[mm:ss.xx]` y metadatos `[ar:…]` de un LRC. */
    private fun parseLrc(raw: String): String {
        val timestamp = Regex("\\[\\d{1,2}:\\d{2}(?:[.:]\\d{1,3})?\\]")
        val metadata = Regex(
            "\\[(?:ar|ti|al|by|offset|re|ve|length):[^\\]]*\\]",
            RegexOption.IGNORE_CASE,
        )
        return raw.replace("\r\n", "\n").lines()
            .joinToString("\n") { line ->
                timestamp.replace(metadata.replace(line, ""), "").trimEnd()
            }
            .trim()
    }

    private companion object {
        const val MAX_LYRICS_BYTES = 2L * 1024 * 1024
    }
}
