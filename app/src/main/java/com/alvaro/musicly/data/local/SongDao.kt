package com.alvaro.musicly.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
abstract class SongDao {

    @Query("SELECT * FROM songs ORDER BY title COLLATE NOCASE")
    abstract fun observeAll(): Flow<List<Song>>

    @Query(
        """
        SELECT * FROM songs
        WHERE title LIKE :pattern OR artist LIKE :pattern OR album LIKE :pattern
            OR genre LIKE :pattern OR filePath LIKE :pattern
        ORDER BY title COLLATE NOCASE
        """,
    )
    abstract fun search(pattern: String): Flow<List<Song>>

    @Query("SELECT * FROM songs WHERE mediaId = :id LIMIT 1")
    abstract suspend fun byId(id: Long): Song?

    @Query("SELECT * FROM songs WHERE mediaId IN (:ids)")
    abstract suspend fun byIds(ids: List<Long>): List<Song>

    @Query("SELECT * FROM songs")
    abstract suspend fun allOnce(): List<Song>

    @Query("SELECT * FROM songs ORDER BY title COLLATE NOCASE")
    abstract suspend fun allOnceOrdered(): List<Song>

    @Query("SELECT COUNT(*) FROM songs")
    abstract suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAll(songs: List<Song>)

    /** Solo borra canciones locales normales; conserva las de nube y copias descargadas. */
    @Query("DELETE FROM songs WHERE source = 'local' AND cloudLinkId IS NULL")
    abstract suspend fun deleteScannedLocals()

    @Transaction
    open suspend fun replaceAll(songs: List<Song>) {
        deleteScannedLocals()
        insertAll(songs)
    }
}
