package com.alvaro.musicly.ui.common

import android.view.View
import android.widget.ImageView
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.media3.common.MediaItem
import coil.load
import com.alvaro.musicly.data.metadata.AlbumArtLoader
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Carga la carátula del mini-reproductor: imagen incrustada para pistas locales
 * y `artworkUri` remota (YouTube) con Coil.
 */
class MiniPlayerCoverLoader(
    private val scope: LifecycleCoroutineScope,
    private val albumArtLoader: AlbumArtLoader,
    private val cover: ImageView,
    private val fallback: ImageView,
) {

    private var job: Job? = null
    private var key: String? = null

    fun clear() {
        job?.cancel()
        key = null
    }

    fun load(item: MediaItem) {
        val newKey = item.mediaId
        if (key == newKey) return
        key = newKey
        job?.cancel()
        cover.setImageDrawable(null)
        cover.visibility = View.GONE
        fallback.visibility = View.VISIBLE

        val localId = newKey.toLongOrNull()
        val localUri = item.localConfiguration?.uri?.toString()
        val artworkUri = item.mediaMetadata.artworkUri?.toString()
        val cloudUri = localUri?.startsWith(com.alvaro.musicly.data.local.Song.CLOUD_URI_PREFIX) == true

        if (localId != null && localUri != null && !cloudUri) {
            job = scope.launch {
                val bitmap = albumArtLoader.load(localId, localUri)
                if (key != newKey) return@launch
                if (bitmap != null) {
                    cover.setImageBitmap(bitmap)
                    cover.visibility = View.VISIBLE
                    fallback.visibility = View.GONE
                } else {
                    cover.visibility = View.GONE
                    fallback.visibility = View.VISIBLE
                }
            }
        } else if (artworkUri != null) {
            cover.visibility = View.VISIBLE
            fallback.visibility = View.GONE
            cover.load(artworkUri) {
                crossfade(false)
                listener(
                    onError = { _, _ ->
                        if (key == newKey) {
                            cover.visibility = View.GONE
                            fallback.visibility = View.VISIBLE
                        }
                    },
                )
            }
        }
    }
}
