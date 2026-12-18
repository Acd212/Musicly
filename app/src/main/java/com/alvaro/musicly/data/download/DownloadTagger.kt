package com.alvaro.musicly.data.download

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.AndroidArtwork
import java.io.File

/** Escribe título/artista/álbum/carátula en el archivo descargado (MP3/M4A). */
object DownloadTagger {

    fun tag(
        file: File,
        audioMimeType: String,
        title: String,
        artist: String,
        album: String?,
        coverBytes: ByteArray?,
    ) {
        val supported = audioMimeType == "audio/mpeg" || audioMimeType == "audio/mp4"
        if (!supported) return

        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tagOrCreateAndSetDefault
        tag.setField(FieldKey.TITLE, title)
        tag.setField(FieldKey.ARTIST, artist)
        if (!album.isNullOrBlank()) tag.setField(FieldKey.ALBUM, album)
        if (coverBytes != null) {
            // La carátula es opcional: si el contenedor no la admite, se guardan
            // igualmente el resto de etiquetas.
            runCatching {
                runCatching { if (tag.firstArtwork != null) tag.deleteArtworkField() }
                tag.setField(
                    AndroidArtwork().apply {
                        binaryData = coverBytes
                        mimeType = "image/jpeg"
                        description = "Cover"
                        pictureType = 3
                    },
                )
            }.onFailure {
                android.util.Log.w("MusiclyDownload", "No se pudo añadir carátula: ${it.message}")
            }
        }
        audioFile.commit()

        val check = AudioFileIO.read(file)
        val checkTag = check.tag ?: error("No se pudo releer la etiqueta escrita")
        if (checkTag.getFirst(FieldKey.TITLE) != title) error("Verificación del título falló")
        if (checkTag.getFirst(FieldKey.ARTIST) != artist) error("Verificación del artista falló")
    }
}
