package com.alvaro.musicly.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "queue_items")
data class QueueItem(
    @PrimaryKey val position: Int,
    val songId: Long,
    /** Añadida a mano a la cola; el resto son el contexto de reproducción. */
    @ColumnInfo(defaultValue = "0") val manual: Boolean = false,
)

@Entity(tableName = "queue_state")
data class QueueState(
    @PrimaryKey val id: Int = 1,
    val currentIndex: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeatMode: Int,
)
