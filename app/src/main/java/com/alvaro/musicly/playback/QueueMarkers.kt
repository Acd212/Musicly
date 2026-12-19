package com.alvaro.musicly.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

/**
 * Marca en los metadatos los elementos añadidos a mano a la cola, para poder
 * separarlos del contexto de reproducción (la lista desde la que se empezó).
 * Vive en `playback` porque lo usan tanto la interfaz como [PlaybackService].
 */
object QueueMarkers {

    private const val KEY_MANUAL = "musicly.manual"

    fun manualExtras(): Bundle = Bundle().apply { putBoolean(KEY_MANUAL, true) }

    fun isManual(item: MediaItem): Boolean =
        item.mediaMetadata.extras?.getBoolean(KEY_MANUAL) == true

    /** Copia los metadatos añadiendo la marca manual si hace falta. */
    fun metadata(metadata: MediaMetadata, manual: Boolean): MediaMetadata {
        if (!manual) return metadata
        val extras = metadata.extras?.let { android.os.Bundle(it) } ?: Bundle()
        extras.putBoolean(KEY_MANUAL, true)
        return metadata.buildUpon().setExtras(extras).build()
    }

    /** Marca un elemento existente como añadido a mano a la cola. */
    fun markManual(item: MediaItem): MediaItem =
        item.buildUpon()
            .setMediaMetadata(metadata(item.mediaMetadata, manual = true))
            .build()
}
