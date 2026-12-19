package com.alvaro.musicly.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.alvaro.musicly.data.local.Song

/** Elementos de reproducción construidos de forma uniforme para toda la app. */
object SongMediaItems {

    const val KEY_CLOUD_AVAILABLE = "musicly.cloud_available"

    fun metadata(song: Song): MediaMetadata {
        val builder = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.artist)
            .setAlbumTitle(song.album)
            .setGenre(song.genre.takeIf { it.isNotBlank() })
            .setTrackNumber(song.trackNumber.takeIf { it > 0 })
            .setDurationMs(song.durationMs.takeIf { it > 0L })
            .setArtworkUri(song.thumbnailUrl?.takeIf { it.isNotBlank() }?.let(android.net.Uri::parse))
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        if (song.isCloudStreaming) {
            builder.setExtras(android.os.Bundle().apply {
                putBoolean(KEY_CLOUD_AVAILABLE, song.cloudAvailable)
            })
        }
        return builder.build()
    }

    fun mediaItem(song: Song, manual: Boolean = false): MediaItem =
        MediaItem.Builder()
            .setMediaId(song.mediaId.toString())
            .setUri(song.contentUri)
            .setMediaMetadata(QueueMarkers.metadata(metadata(song), manual))
            .build()

    fun isCloudStreaming(item: MediaItem): Boolean =
        item.localConfiguration?.uri?.toString()?.startsWith(Song.CLOUD_URI_PREFIX) == true

    fun isCloudAvailable(item: MediaItem): Boolean =
        item.mediaMetadata.extras?.getBoolean(KEY_CLOUD_AVAILABLE, true) ?: true
}
