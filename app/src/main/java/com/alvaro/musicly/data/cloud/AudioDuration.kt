package com.alvaro.musicly.data.cloud

import android.media.MediaMetadataRetriever
import java.io.File

/** Utilidades de audio local para las copias descargadas de la Nube. */
object AudioDuration {

    /** Duración en milisegundos de un archivo de audio; 0 si no se puede leer. */
    fun of(file: File): Long = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrDefault(0L)
}
