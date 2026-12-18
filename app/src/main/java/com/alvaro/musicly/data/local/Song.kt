package com.alvaro.musicly.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "songs",
    indices = [Index("title"), Index("artist"), Index("album"), Index("genre")],
)
data class Song(
    @PrimaryKey val mediaId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val trackNumber: Int,
    val genre: String = "",
    val year: Int,
    val dateAdded: Long,
    val contentUri: String,
    val filePath: String? = null,
)
