package com.alvaro.musicly.data.local

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "playlists")
data class Playlist(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
)

@Entity(
    tableName = "playlist_songs",
    primaryKeys = ["playlistId", "songId"],
    foreignKeys = [
        ForeignKey(
            entity = Playlist::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("songId"), Index("playlistId", "position")],
)
data class PlaylistSong(
    val playlistId: Long,
    val songId: Long,
    val position: Int,
)

/**
 * Elemento de YouTube guardado en una lista sin descargar: solo metadatos.
 * Al reproducirlo se resuelve el stream en ese momento (la URL caduca).
 */
@Entity(
    tableName = "playlist_youtube",
    primaryKeys = ["playlistId", "videoId"],
    foreignKeys = [
        ForeignKey(
            entity = Playlist::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("playlistId", "position")],
)
data class PlaylistYouTubeItem(
    val playlistId: Long,
    val videoId: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String?,
    val durationSeconds: Long,
    val position: Int,
)

data class PlaylistSummary(
    @Embedded val playlist: Playlist,
    val songCount: Int,
)

/** Canción de una lista con su posición (orden compartido con los vídeos de YouTube). */
data class PlaylistSongEntry(
    @Embedded val song: Song,
    val position: Int,
)

/** Entrada de una lista: canción local o vídeo de YouTube, con su posición común. */
sealed interface PlaylistEntry {
    val position: Int

    data class Local(val song: Song, override val position: Int = 0) : PlaylistEntry

    data class YouTube(val item: PlaylistYouTubeItem, override val position: Int = 0) :
        PlaylistEntry
}

/** Entrada para añadir a una lista conservando el orden mixto de la cola. */
sealed interface PlaylistAppend {
    data class Song(val songId: Long) : PlaylistAppend

    data class YouTube(val item: PlaylistYouTubeItem) : PlaylistAppend
}
