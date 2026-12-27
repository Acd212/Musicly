package com.acd212.musicly.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Vídeo del historial de YouTube con su contador y la última reproducción. */
data class YouTubeHistoryEntry(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val durationMs: Long,
    val playCount: Int,
    val lastPlayedAt: Long,
)

@Dao
interface YouTubeHistoryDao {

    @Insert
    suspend fun record(event: YouTubePlayEvent)

    /**
     * Recientes agrupados por vídeo: los metadatos visibles son los del último
     * evento de cada vídeo (el de mayor `id`, que coincide con el mayor
     * `playedAt` porque ambos crecen al insertar), con su contador total.
     */
    @Query(
        """
        SELECT e.videoId, e.title, e.artist, e.thumbnailUrl, e.durationMs,
            agg.playCount AS playCount, agg.lastPlayedAt AS lastPlayedAt
        FROM youtube_play_events e
        JOIN (
            SELECT videoId, COUNT(*) AS playCount, MAX(playedAt) AS lastPlayedAt, MAX(id) AS latestId
            FROM youtube_play_events
            GROUP BY videoId
        ) agg ON agg.latestId = e.id
        ORDER BY agg.lastPlayedAt DESC
        LIMIT :limit
        """,
    )
    fun observeRecent(limit: Int = 100): Flow<List<YouTubeHistoryEntry>>

    /** Más reproducidos: primero por contador y, a igualdad, por más reciente. */
    @Query(
        """
        SELECT e.videoId, e.title, e.artist, e.thumbnailUrl, e.durationMs,
            agg.playCount AS playCount, agg.lastPlayedAt AS lastPlayedAt
        FROM youtube_play_events e
        JOIN (
            SELECT videoId, COUNT(*) AS playCount, MAX(playedAt) AS lastPlayedAt, MAX(id) AS latestId
            FROM youtube_play_events
            GROUP BY videoId
        ) agg ON agg.latestId = e.id
        ORDER BY agg.playCount DESC, agg.lastPlayedAt DESC
        LIMIT :limit
        """,
    )
    fun observeMostPlayed(limit: Int = 100): Flow<List<YouTubeHistoryEntry>>

    @Query("DELETE FROM youtube_play_events WHERE videoId = :videoId")
    suspend fun deleteByVideoId(videoId: String)

    @Query("DELETE FROM youtube_play_events")
    suspend fun clearAll()
}
