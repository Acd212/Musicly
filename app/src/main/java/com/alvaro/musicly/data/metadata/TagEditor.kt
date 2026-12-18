package com.alvaro.musicly.data.metadata

import android.content.Context
import android.media.MediaScannerConnection
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.TagOptionSingleton
import org.jaudiotagger.tag.images.AndroidArtwork
import org.jaudiotagger.tag.reference.ID3V2Version
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import java.util.logging.Logger

data class EditableTags(
    val title: String = "",
    val artist: String = "",
    val albumArtist: String = "",
    val album: String = "",
    val genre: String = "",
    val year: String = "",
    val trackNumber: String = "",
    val discNumber: String = "",
    val composer: String = "",
    val comment: String = "",
    val lyrics: String = "",
    val artworkBytes: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EditableTags) return false
        return title == other.title && artist == other.artist && albumArtist == other.albumArtist &&
            album == other.album && genre == other.genre && year == other.year &&
            trackNumber == other.trackNumber && discNumber == other.discNumber &&
            composer == other.composer && comment == other.comment && lyrics == other.lyrics &&
            artworkBytes.contentEquals(other.artworkBytes)
    }

    override fun hashCode(): Int {
        var result = title.hashCode()
        result = 31 * result + artist.hashCode()
        result = 31 * result + albumArtist.hashCode()
        result = 31 * result + album.hashCode()
        result = 31 * result + genre.hashCode()
        result = 31 * result + year.hashCode()
        result = 31 * result + trackNumber.hashCode()
        result = 31 * result + discNumber.hashCode()
        result = 31 * result + composer.hashCode()
        result = 31 * result + comment.hashCode()
        result = 31 * result + lyrics.hashCode()
        result = 31 * result + (artworkBytes?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * Lectura y escritura segura de etiquetas con jaudiotagger (MP3, FLAC, M4A,
 * OGG, Opus y WAV). La escritura se hace sobre una copia temporal, se
 * verifica y solo entonces se reemplaza el original.
 */
object TagEditor {

    private var configured = false

    @Synchronized
    private fun configure() {
        if (configured) return
        runCatching {
            TagOptionSingleton.getInstance().apply {
                setID3V2Version(ID3V2Version.ID3_V23)
                setId3v1Save(false)
            }
        }
        Logger.getLogger("org.jaudiotagger").level = Level.OFF
        configured = true
    }

    fun read(file: File): EditableTags? {
        configure()
        if (!file.isFile || !file.canRead()) return null
        if (file.extension.equals("opus", ignoreCase = true)) {
            return OpusVorbisTagEditor.read(file)
        }
        return runCatching {
            val tag = AudioFileIO.read(file).tag ?: return@runCatching null
            EditableTags(
                title = first(tag, FieldKey.TITLE),
                artist = first(tag, FieldKey.ARTIST),
                albumArtist = first(tag, FieldKey.ALBUM_ARTIST),
                album = first(tag, FieldKey.ALBUM),
                genre = first(tag, FieldKey.GENRE),
                year = first(tag, FieldKey.YEAR),
                trackNumber = first(tag, FieldKey.TRACK),
                discNumber = first(tag, FieldKey.DISC_NO),
                composer = first(tag, FieldKey.COMPOSER),
                comment = first(tag, FieldKey.COMMENT),
                lyrics = first(tag, FieldKey.LYRICS),
                artworkBytes = runCatching { tag.firstArtwork?.binaryData }.getOrNull(),
            )
        }.getOrNull()
    }

    fun save(
        context: Context,
        file: File,
        tags: EditableTags,
        newArtwork: ByteArray?,
        removeArtwork: Boolean,
    ): Result<Unit> = runCatching {
        configure()
        if (!file.isFile) error("No se encuentra el archivo original")
        if (!file.canWrite() && file.parentFile?.canWrite() != true) {
            error("Sin permiso de escritura en la carpeta")
        }
        val extension = file.extension.lowercase()
        if (extension == "aac") {
            error("Los archivos AAC sin contenedor no permiten editar etiquetas")
        }
        if (extension == "wav") {
            error("La edición de etiquetas WAV no está soportada por jaudiotagger 2.2.3")
        }
        val parent = file.parentFile ?: error("Ruta de archivo no válida")
        val suffix = "." + extension.ifEmpty { "audio" }
        val stamp = System.currentTimeMillis()
        val temp = File(parent, ".musicly_tmp_$stamp$suffix")
        val backup = File(parent, ".musicly_bak_$stamp$suffix")

        file.inputStream().use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        }

        try {
            if (extension == "opus") {
                OpusVorbisTagEditor.write(temp, tags, newArtwork, removeArtwork)
                val check = OpusVorbisTagEditor.read(temp)
                    ?: error("No se pudo releer la etiqueta Opus escrita")
                verify(tags, newArtwork, check)
            } else {
                val audioFile = AudioFileIO.read(temp)
                val tag = audioFile.tagOrCreateAndSetDefault

                setField(tag, FieldKey.TITLE, tags.title)
                setField(tag, FieldKey.ARTIST, tags.artist)
                setField(tag, FieldKey.ALBUM_ARTIST, tags.albumArtist)
                setField(tag, FieldKey.ALBUM, tags.album)
                setField(tag, FieldKey.GENRE, tags.genre)
                setField(tag, FieldKey.YEAR, tags.year.trim().takeIf { it.isNotEmpty() }?.let {
                    it.toIntOrNull()?.toString() ?: it
                }.orEmpty())
                setField(tag, FieldKey.TRACK, tags.trackNumber.trim().takeIf { it.isNotEmpty() }?.let {
                    it.toIntOrNull()?.toString() ?: it
                }.orEmpty())
                setField(tag, FieldKey.DISC_NO, tags.discNumber.trim().takeIf { it.isNotEmpty() }?.let {
                    it.toIntOrNull()?.toString() ?: it
                }.orEmpty())
                setField(tag, FieldKey.COMPOSER, tags.composer)
                setField(tag, FieldKey.COMMENT, tags.comment)
                setField(tag, FieldKey.LYRICS, tags.lyrics)

                if (removeArtwork || newArtwork != null) {
                    runCatching { if (tag.firstArtwork != null) tag.deleteArtworkField() }
                    if (newArtwork != null) {
                        val artwork = AndroidArtwork().apply {
                            binaryData = newArtwork
                            mimeType = "image/jpeg"
                            description = "Cover"
                            pictureType = 3
                        }
                        tag.setField(artwork)
                    }
                }

                audioFile.commit()

                // Releer la copia temporal para verificar antes de tocar el original.
                val check = AudioFileIO.read(temp)
                val checkTag = check.tag ?: error("No se pudo releer la etiqueta escrita")
                val expectedTitle = tags.title.trim()
                val expectedArtist = tags.artist.trim()
                val expectedAlbum = tags.album.trim()
                if (expectedTitle.isNotEmpty() && first(checkTag, FieldKey.TITLE) != expectedTitle) {
                    error("La verificación del título falló")
                }
                if (expectedArtist.isNotEmpty() && first(checkTag, FieldKey.ARTIST) != expectedArtist) {
                    error("La verificación del artista falló")
                }
                if (expectedAlbum.isNotEmpty() && first(checkTag, FieldKey.ALBUM) != expectedAlbum) {
                    error("La verificación del álbum falló")
                }
                if (newArtwork != null && checkTag.firstArtwork == null) {
                    error("La verificación de la carátula falló")
                }
            }

            if (!file.renameTo(backup)) error("No se pudo preparar el reemplazo del original")
            if (!temp.renameTo(file)) {
                backup.renameTo(file)
                error("No se pudo reemplazar el archivo original")
            }
            runCatching { backup.delete() }

            val latch = CountDownLatch(1)
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(file.absolutePath),
                null,
            ) { _, _ -> latch.countDown() }
            latch.await(5, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            runCatching { if (temp.exists()) temp.delete() }
            runCatching {
                if (backup.exists() && !file.exists()) backup.renameTo(file)
            }
            throw t
        }
    }

    private fun verify(expected: EditableTags, newArtwork: ByteArray?, check: EditableTags) {
        val title = expected.title.trim()
        val artist = expected.artist.trim()
        val album = expected.album.trim()
        if (title.isNotEmpty() && check.title != title) error("La verificación del título falló")
        if (artist.isNotEmpty() && check.artist != artist) error("La verificación del artista falló")
        if (album.isNotEmpty() && check.album != album) error("La verificación del álbum falló")
        if (newArtwork != null && check.artworkBytes == null) {
            error("La verificación de la carátula falló")
        }
    }

    private fun setField(tag: Tag, key: FieldKey, value: String) {
        val trimmed = value.trim()
        runCatching {
            if (trimmed.isEmpty()) {
                if (tag.hasField(key)) tag.deleteField(key)
            } else {
                tag.setField(key, trimmed)
            }
        }
    }

    private fun first(tag: Tag, key: FieldKey): String =
        runCatching { tag.getFirst(key) }.getOrNull().orEmpty()
}
