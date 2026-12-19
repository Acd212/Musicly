package com.alvaro.musicly.ui.queue

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

/**
 * Marca en los metadatos los elementos añadidos a mano a la cola, para poder
 * separarlos del contexto de reproducción (la lista desde la que se empezó).
 */
object QueueMarkers {

    private const val KEY_MANUAL = "musicly.manual"

    fun manualExtras(): Bundle = Bundle().apply { putBoolean(KEY_MANUAL, true) }

    fun isManual(item: MediaItem): Boolean =
        item.mediaMetadata.extras?.getBoolean(KEY_MANUAL) == true

    /** Copia los metadatos añadiendo la marca manual si hace falta. */
    fun metadata(metadata: MediaMetadata, manual: Boolean): MediaMetadata =
        if (!manual) metadata else metadata.buildUpon().setExtras(manualExtras()).build()

    /** Marca un elemento existente como añadido a mano a la cola. */
    fun markManual(item: MediaItem): MediaItem =
        item.buildUpon()
            .setMediaMetadata(metadata(item.mediaMetadata, manual = true))
            .build()
}

/**
 * Operaciones puras sobre la línea de tiempo del reproductor:
 * [contexto automático] + [elementos manuales contiguos tras la canción actual].
 */
object QueueModel {

    /** Índices de los elementos manuales pendientes (posteriores a la actual). */
    fun pendingManual(manualFlags: List<Boolean>, currentIndex: Int): List<Int> {
        if (currentIndex < 0) return emptyList()
        return ((currentIndex + 1) until manualFlags.size).filter { manualFlags[it] }
    }

    /** Índices visibles en la pantalla Cola: la actual y los manuales pendientes. */
    fun visible(manualFlags: List<Boolean>, currentIndex: Int): List<Int> =
        manualFlags.indices.filter { index ->
            index == currentIndex || (index > currentIndex && manualFlags[index])
        }

    /** Posición donde insertar nuevos manuales: al inicio o al final del bloque manual. */
    fun insertIndex(manualFlags: List<Boolean>, currentIndex: Int, atFront: Boolean): Int {
        if (manualFlags.isEmpty()) return 0
        var index = (currentIndex + 1).coerceIn(0, manualFlags.size)
        if (!atFront) {
            while (index < manualFlags.size && manualFlags[index]) index++
        }
        return index
    }
}
