package com.alvaro.musicly.data.local

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Canción del historial con su número de reproducciones y la última fecha. */
data class HistoryEntry(
    @Embedded val song: Song,
    val playCount: Int,
    val lastPlayedAt: Long,
)

@Dao
interface HistoryDao {

    @Insert
    suspend fun record(event: PlayEvent)

    @Query(
        """
        SELECT s.* FROM play_events p
        JOIN songs s ON s.mediaId = p.songId
        GROUP BY p.songId
        ORDER BY MAX(p.playedAt) DESC
        LIMIT :limit
        """,
    )
    suspend fun recentlyPlayed(limit: Int = 50): List<Song>

    @Query(
        """
        SELECT s.* FROM play_events p
        JOIN songs s ON s.mediaId = p.songId
        GROUP BY p.songId
        ORDER BY MAX(p.playedAt) DESC
        LIMIT :limit
        """,
    )
    fun observeRecentlyPlayed(limit: Int = 50): Flow<List<Song>>

    @Query(
        """
        SELECT s.* FROM play_events p
        JOIN songs s ON s.mediaId = p.songId
        GROUP BY p.songId
        ORDER BY COUNT(*) DESC, MAX(p.playedAt) DESC
        LIMIT :limit
        """,
    )
    fun observeMostPlayed(limit: Int = 50): Flow<List<Song>>

    /** Historial completo agrupado por canción, con contador y última reproducción. */
    @Query(
        """
        SELECT s.*, COUNT(*) AS playCount, MAX(p.playedAt) AS lastPlayedAt
        FROM play_events p
        JOIN songs s ON s.mediaId = p.songId
        GROUP BY p.songId
        ORDER BY lastPlayedAt DESC
        """,
    )
    fun observeHistory(): Flow<List<HistoryEntry>>

    @Query("DELETE FROM play_events")
    suspend fun clearAll()
}
