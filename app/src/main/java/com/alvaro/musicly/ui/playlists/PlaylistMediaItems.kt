package com.alvaro.musicly.ui.playlists

import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.alvaro.musicly.data.local.PlaylistEntry
import com.alvaro.musicly.data.local.PlaylistYouTubeItem
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.youtube.YouTubeAudio
import com.alvaro.musicly.data.youtube.YouTubeRepository
import com.alvaro.musicly.data.youtube.YouTubeVideo

/** Convierte una lista de reproducción en elementos del reproductor. */
object PlaylistMediaItems {

    data class Result(val items: List<MediaItem>, val skipped: Int)

    /**
     * Construye la lista en orden. Las canciones locales se añaden directas;
     * los vídeos de YouTube se resuelven al vuelo y se omiten si fallan.
     */
    suspend fun build(
        entries: List<PlaylistEntry>,
        youTubeRepository: YouTubeRepository,
    ): Result {
        val items = mutableListOf<MediaItem>()
        var skipped = 0
        for (entry in entries) {
            when (entry) {
                is PlaylistEntry.Local -> items += localMediaItem(entry.song)
                is PlaylistEntry.YouTube -> {
                    val audio = runCatching {
                        youTubeRepository.resolveAudio(youTubeVideo(entry.item))
                    }.getOrNull()
                    if (audio == null) {
                        skipped++
                    } else {
                        items += youTubeMediaItem(entry.item, audio)
                    }
                }
            }
        }
        return Result(items, skipped)
    }

    fun localMediaItem(song: Song): MediaItem =
        MediaItem.Builder()
            .setMediaId(song.mediaId.toString())
            .setUri(song.contentUri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.artist)
                    .setAlbumTitle(song.album)
                    .build(),
            )
            .build()

    fun youTubeMediaItem(item: PlaylistYouTubeItem, audio: YouTubeAudio): MediaItem =
        MediaItem.Builder()
            .setMediaId("yt:${item.videoId}")
            .setUri(audio.url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(item.title)
                    .setArtist(item.uploader)
                    .setDurationMs(item.durationSeconds * 1000)
                    .setArtworkUri(item.thumbnailUrl?.toUri())
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build(),
            )
            .build()

    fun youTubeVideo(item: PlaylistYouTubeItem): YouTubeVideo = YouTubeVideo(
        videoId = item.videoId,
        url = "https://www.youtube.com/watch?v=${item.videoId}",
        title = item.title,
        uploader = item.uploader,
        durationSeconds = item.durationSeconds,
        thumbnailUrl = item.thumbnailUrl,
    )
}
