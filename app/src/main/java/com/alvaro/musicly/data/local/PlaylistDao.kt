package com.alvaro.musicly.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaylistDao {

    @Query(
        """
        SELECT p.*, (
            (SELECT COUNT(*) FROM playlist_songs ps WHERE ps.playlistId = p.id) +
            (SELECT COUNT(*) FROM playlist_youtube py WHERE py.playlistId = p.id)
        ) AS songCount
        FROM playlists p
        ORDER BY p.name COLLATE NOCASE
        """,
    )
    fun observeSummaries(): Flow<List<PlaylistSummary>>

    @Query(
        """
        SELECT p.*, (
            (SELECT COUNT(*) FROM playlist_songs ps WHERE ps.playlistId = p.id) +
            (SELECT COUNT(*) FROM playlist_youtube py WHERE py.playlistId = p.id)
        ) AS songCount
        FROM playlists p
        ORDER BY p.name COLLATE NOCASE
        """,
    )
    suspend fun summariesOnce(): List<PlaylistSummary>

    @Query("SELECT * FROM playlists WHERE id = :id")
    fun observePlaylist(id: Long): Flow<Playlist?>

    @Query(
        """
        SELECT s.*, ps.position AS position FROM playlist_songs ps
        JOIN songs s ON s.mediaId = ps.songId
        WHERE ps.playlistId = :playlistId
        ORDER BY ps.position
        """,
    )
    fun observeSongEntries(playlistId: Long): Flow<List<PlaylistSongEntry>>

    @Query(
        """
        SELECT s.* FROM playlist_songs ps
        JOIN songs s ON s.mediaId = ps.songId
        WHERE ps.playlistId = :playlistId
        ORDER BY ps.position
        """,
    )
    suspend fun songsOf(playlistId: Long): List<Song>

    @Query(
        """
        SELECT s.*, ps.position AS position FROM playlist_songs ps
        JOIN songs s ON s.mediaId = ps.songId
        WHERE ps.playlistId = :playlistId
        ORDER BY ps.position
        """,
    )
    suspend fun songEntriesOnce(playlistId: Long): List<PlaylistSongEntry>

    @Insert
    suspend fun insert(playlist: Playlist): Long

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(
        """
        SELECT COALESCE(MAX(pos), -1) + 1 FROM (
            SELECT MAX(position) AS pos FROM playlist_songs WHERE playlistId = :playlistId
            UNION ALL
            SELECT MAX(position) AS pos FROM playlist_youtube WHERE playlistId = :playlistId
        )
        """,
    )
    suspend fun nextPosition(playlistId: Long): Int

    @Query("SELECT songId FROM playlist_songs WHERE playlistId = :playlistId ORDER BY position")
    suspend fun songIds(playlistId: Long): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSong(item: PlaylistSong): Long

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun removeSong(playlistId: Long, songId: Long)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun clearSongs(playlistId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongs(items: List<PlaylistSong>)

    @Transaction
    suspend fun addSong(playlistId: Long, songId: Long) {
        insertSong(PlaylistSong(playlistId, songId, nextPosition(playlistId)))
    }

    @Transaction
    suspend fun addSongs(playlistId: Long, songIds: List<Long>): Int {
        var added = 0
        songIds.forEach { songId ->
            if (insertSong(PlaylistSong(playlistId, songId, nextPosition(playlistId))) != -1L) {
                added++
            }
        }
        return added
    }

    @Transaction
    suspend fun addSongChecked(playlistId: Long, songId: Long): Boolean =
        insertSong(PlaylistSong(playlistId, songId, nextPosition(playlistId))) != -1L

    @Query("UPDATE playlist_songs SET position = :position WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun updatePosition(playlistId: Long, songId: Long, position: Int)

    @Transaction
    suspend fun reorderSongs(playlistId: Long, songIds: List<Long>) {
        songIds.forEachIndexed { index, songId -> updatePosition(playlistId, songId, index) }
    }

    @Transaction
    suspend fun replaceSongs(playlistId: Long, songIds: List<Long>) {
        clearSongs(playlistId)
        insertSongs(songIds.mapIndexed { index, id -> PlaylistSong(playlistId, id, index) })
    }

    // --- Elementos de YouTube (sin descargar) ---

    @Query("SELECT * FROM playlist_youtube WHERE playlistId = :playlistId ORDER BY position")
    fun observeYouTubeItems(playlistId: Long): Flow<List<PlaylistYouTubeItem>>

    @Query("SELECT * FROM playlist_youtube WHERE playlistId = :playlistId ORDER BY position")
    suspend fun youTubeItemsOnce(playlistId: Long): List<PlaylistYouTubeItem>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertYouTubeItem(item: PlaylistYouTubeItem): Long

    @Transaction
    suspend fun addYouTubeItem(item: PlaylistYouTubeItem) {
        insertYouTubeItem(item.copy(position = nextPosition(item.playlistId)))
    }

    @Query("DELETE FROM playlist_youtube WHERE playlistId = :playlistId AND videoId = :videoId")
    suspend fun removeYouTubeItem(playlistId: Long, videoId: String)

    @Query("UPDATE playlist_youtube SET position = :position WHERE playlistId = :playlistId AND videoId = :videoId")
    suspend fun updateYouTubePosition(playlistId: Long, videoId: String, position: Int)
}
