package com.alvaro.musicly.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "queue_items")
data class QueueItem(
    @PrimaryKey val position: Int,
    val songId: Long,
)

@Entity(tableName = "queue_state")
data class QueueState(
    @PrimaryKey val id: Int = 1,
    val currentIndex: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeatMode: Int,
)
