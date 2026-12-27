package com.acd212.musicly.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Una reproducción de YouTube / YouTube Music (`yt:` o `ytlocal:`). Tabla
 * separada de [PlayEvent] (biblioteca offline): cada fila es un evento con los
 * metadatos visibles al reproducir, así el historial puede mostrar título,
 * canal, miniatura y duración sin depender de ninguna otra tabla.
 */
@Entity(tableName = "youtube_play_events", indices = [Index("videoId")])
data class YouTubePlayEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val durationMs: Long,
    val playedAt: Long,
)
