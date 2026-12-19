package com.alvaro.musicly.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

@Dao
interface QueueDao {

    @Query("SELECT * FROM queue_items ORDER BY position")
    suspend fun loadItems(): List<QueueItem>

    @Query("SELECT * FROM queue_state WHERE id = 1")
    suspend fun loadState(): QueueState?

    @Query("DELETE FROM queue_items")
    suspend fun clearItems()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItems(items: List<QueueItem>)

    @Upsert
    suspend fun saveState(state: QueueState)

    @Transaction
    suspend fun saveQueue(items: List<QueueItem>, state: QueueState) {
        clearItems()
        insertItems(items.mapIndexed { index, item -> item.copy(position = index) })
        saveState(state)
    }
}
