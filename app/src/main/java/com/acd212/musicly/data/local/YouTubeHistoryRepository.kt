package com.acd212.musicly.data.local

import kotlinx.coroutines.flow.Flow

/**
 * Historial de reproducciones de YouTube, separado del historial offline de
 * [MusicLibraryRepository]. Room es la única fuente de verdad.
 */
class YouTubeHistoryRepository(
    private val dao: YouTubeHistoryDao,
) {

    fun observeRecent(limit: Int = 100): Flow<List<YouTubeHistoryEntry>> =
        dao.observeRecent(limit)

    fun observeMostPlayed(limit: Int = 100): Flow<List<YouTubeHistoryEntry>> =
        dao.observeMostPlayed(limit)

    suspend fun recordPlay(
        videoId: String,
        title: String,
        artist: String,
        thumbnailUrl: String?,
        durationMs: Long,
        playedAt: Long = System.currentTimeMillis(),
    ) {
        dao.record(
            YouTubePlayEvent(
                videoId = videoId,
                title = title,
                artist = artist,
                thumbnailUrl = thumbnailUrl,
                durationMs = durationMs,
                playedAt = playedAt,
            ),
        )
    }

    suspend fun remove(videoId: String) = dao.deleteByVideoId(videoId)

    suspend fun clearAll() = dao.clearAll()
}
