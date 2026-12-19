package com.alvaro.musicly.data.download

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<DownloadItem>>

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC, id DESC")
    suspend fun all(): List<DownloadItem>

    @Query(
        """
        SELECT * FROM downloads
        WHERE status = 'PENDING'
        ORDER BY createdAt, id
        LIMIT 1
        """,
    )
    suspend fun nextPending(): DownloadItem?

    @Query("SELECT COUNT(*) FROM downloads WHERE status = 'PENDING'")
    suspend fun pendingCount(): Int

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun byId(id: Long): DownloadItem?

    @Insert
    suspend fun insert(item: DownloadItem): Long

    @Update
    suspend fun update(item: DownloadItem)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(
        """
        UPDATE downloads
        SET status = 'PENDING', progress = 0, error = NULL,
            downloadedBytes = 0, totalBytes = 0
        WHERE status IN ('DOWNLOADING', 'CONVERTING', 'TAGGING')
        """,
    )
    suspend fun resetInterrupted()

    @Query("DELETE FROM downloads WHERE status IN ('COMPLETED', 'CANCELLED')")
    suspend fun clearFinished()

    @Query("UPDATE downloads SET status = 'CANCELLED' WHERE id = :id AND status = 'PENDING'")
    suspend fun cancelPending(id: Long)

    @Query("UPDATE downloads SET status = 'PAUSED' WHERE id = :id AND status = 'PENDING'")
    suspend fun pausePending(id: Long)

    @Query("UPDATE downloads SET status = 'PAUSED' WHERE status = 'PENDING'")
    suspend fun pausePending()

    @Query("UPDATE downloads SET status = 'PENDING', error = NULL WHERE status = 'PAUSED'")
    suspend fun resumePaused()

    /** Reclama un pendiente de forma atómica: solo un worker puede pasar de PENDING a DOWNLOADING. */
    @Query("UPDATE downloads SET status = 'DOWNLOADING' WHERE id = :id AND status = 'PENDING'")
    suspend fun markDownloading(id: Long): Int

    @Transaction
    suspend fun claimNextPending(): DownloadItem? {
        val item = nextPending() ?: return null
        return if (markDownloading(item.id) > 0) {
            item.copy(status = DownloadStatus.DOWNLOADING)
        } else {
            null
        }
    }

    /** Elemento en cola (incluida pausa) para no duplicar descargas del mismo vídeo. */
    @Query(
        """
        SELECT * FROM downloads
        WHERE videoId = :videoId
          AND status IN ('PENDING', 'DOWNLOADING', 'CONVERTING', 'TAGGING', 'PAUSED')
        LIMIT 1
        """,
    )
    suspend fun findQueuedByVideoId(videoId: String): DownloadItem?
}
