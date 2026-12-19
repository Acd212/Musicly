package com.alvaro.musicly.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CloudDao {

    @Query("SELECT * FROM cloud_links ORDER BY addedAt")
    fun observeLinks(): Flow<List<CloudLink>>

    @Query("SELECT * FROM cloud_links ORDER BY addedAt")
    suspend fun linksOnce(): List<CloudLink>

    @Query("SELECT * FROM cloud_links WHERE linkId = :linkId")
    suspend fun linkById(linkId: String): CloudLink?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLink(link: CloudLink)

    @Update
    suspend fun updateLink(link: CloudLink)

    @Query("DELETE FROM cloud_links WHERE linkId = :linkId")
    suspend fun deleteLinkRow(linkId: String)

    @Query("SELECT * FROM cloud_folders WHERE linkId = :linkId ORDER BY relativePath, name COLLATE NOCASE")
    fun observeFolders(linkId: String): Flow<List<CloudFolder>>

    @Query("SELECT * FROM cloud_folders ORDER BY linkId, relativePath, name COLLATE NOCASE")
    fun observeAllFolders(): Flow<List<CloudFolder>>

    @Query("SELECT * FROM cloud_folders WHERE linkId = :linkId")
    suspend fun foldersOnce(linkId: String): List<CloudFolder>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolders(folders: List<CloudFolder>)

    @Query("DELETE FROM cloud_folders WHERE linkId = :linkId")
    suspend fun deleteFolders(linkId: String)

    suspend fun replaceFolders(linkId: String, folders: List<CloudFolder>) {
        deleteFolders(linkId)
        insertFolders(folders)
    }

    /** Canciones de una carpeta de Drive: streaming y copias descargadas disponibles. */
    @Query(
        """
        SELECT * FROM songs
        WHERE cloudLinkId = :linkId
          AND remoteId IS NOT NULL
          AND cloudAvailable = 1
        ORDER BY title COLLATE NOCASE
        """,
    )
    fun observeLinkSongs(linkId: String): Flow<List<Song>>

    @Query(
        """
        SELECT * FROM songs
        WHERE cloudLinkId = :linkId
          AND remoteId IS NOT NULL
          AND cloudAvailable = 1
        ORDER BY title COLLATE NOCASE
        """,
    )
    suspend fun linkSongsOnce(linkId: String): List<Song>

    /** Todas las filas de origen nube (incluidas las ocultas) para sincronizar. */
    @Query("SELECT * FROM songs WHERE cloudLinkId = :linkId AND remoteId IS NOT NULL")
    suspend fun allCloudRowsForLink(linkId: String): List<Song>

    @Query("SELECT * FROM songs WHERE remoteId IS NOT NULL")
    suspend fun allCloudRows(): List<Song>

    @Query("SELECT * FROM songs WHERE mediaId = :id LIMIT 1")
    suspend fun songById(id: Long): Song?

    @Query(
        """
        SELECT * FROM songs
        WHERE remoteId = :remoteId AND cloudLinkId = :linkId AND source = 'local'
        LIMIT 1
        """,
    )
    suspend fun localCopyFor(remoteId: String, linkId: String?): Song?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSong(song: Song)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSongs(songs: List<Song>)

    @Query("DELETE FROM songs WHERE mediaId = :id")
    suspend fun deleteSong(id: Long)

    // --- Remapeo de referencias al convertir streaming → copia local ---

    @Query("UPDATE OR IGNORE favorites SET songId = :newId WHERE songId = :oldId")
    suspend fun remapFavorite(newId: Long, oldId: Long)

    @Query("DELETE FROM favorites WHERE songId = :oldId")
    suspend fun deleteFavoriteRef(oldId: Long)

    @Query("UPDATE play_events SET songId = :newId WHERE songId = :oldId")
    suspend fun remapHistory(newId: Long, oldId: Long)

    @Query("UPDATE OR IGNORE queue_items SET songId = :newId WHERE songId = :oldId")
    suspend fun remapQueue(newId: Long, oldId: Long)

    @Query("DELETE FROM queue_items WHERE songId = :oldId")
    suspend fun deleteQueueRef(oldId: Long)

    @Query("UPDATE OR IGNORE playlist_songs SET songId = :newId WHERE songId = :oldId")
    suspend fun remapPlaylistSongs(newId: Long, oldId: Long)

    @Query("DELETE FROM playlist_songs WHERE songId = :oldId")
    suspend fun deletePlaylistRef(oldId: Long)

    @Query("DELETE FROM favorites WHERE songId = :songId")
    suspend fun deleteFavorite(songId: Long)

    @Query("DELETE FROM play_events WHERE songId = :songId")
    suspend fun deleteHistory(songId: Long)

    @Query("DELETE FROM queue_items WHERE songId = :songId")
    suspend fun deleteQueueItem(songId: Long)

    @Query("DELETE FROM playlist_songs WHERE songId = :songId")
    suspend fun deletePlaylistSong(songId: Long)

    suspend fun deleteSongWithRefs(songId: Long) {
        deleteFavorite(songId)
        deleteHistory(songId)
        deleteQueueItem(songId)
        deletePlaylistSong(songId)
        deleteSong(songId)
    }

    /** Convierte una pista en streaming en copia local conservando referencias. */
    suspend fun replaceSongWithRemap(oldId: Long, localSong: Song) {
        val localId = localSong.mediaId
        remapFavorite(localId, oldId)
        deleteFavoriteRef(oldId)
        remapHistory(localId, oldId)
        remapQueue(localId, oldId)
        deleteQueueRef(oldId)
        remapPlaylistSongs(localId, oldId)
        deletePlaylistRef(oldId)
        deleteSong(oldId)
        upsertSong(localSong)
    }
}
