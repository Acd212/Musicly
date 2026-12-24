package com.alvaro.musicly.data.youtube

/** Resultado de búsqueda de YouTube listo para la UI. */
data class YouTubeVideo(
    val videoId: String,
    val url: String,
    val title: String,
    val uploader: String,
    val durationSeconds: Long,
    val thumbnailUrl: String?,
)

/** Lista de YouTube resuelta desde un enlace (`list=...`), lista para la UI. */
data class YouTubePlaylist(
    val playlistId: String,
    val url: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String?,
)

/** Stream de audio resuelto para reproducir en streaming (URL temporal firmada). */
data class YouTubeAudio(
    val url: String,
    val mimeType: String,
    val bitrateKbps: Int,
)
