package com.alvaro.musicly.ui.common

import androidx.media3.common.MediaItem

/** Estado de reproducción compartido por los indicadores de las listas. */
data class PlaybackUiState(
    val mediaKey: String? = null,
    val isPlaying: Boolean = false,
)

/**
 * Clave estable de un elemento: el `mediaId` del reproductor.
 * Local: id de la canción. YouTube: `yt:<videoId>`.
 */
fun MediaItem.playbackKey(): String = mediaId
