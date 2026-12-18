package com.alvaro.musicly.data.download

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class DownloadFormat { MP3, ORIGINAL }

enum class DownloadStatus {
    PENDING,
    DOWNLOADING,
    CONVERTING,
    TAGGING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

@Entity(tableName = "downloads")
data class DownloadItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val videoId: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String?,
    val durationSeconds: Long,
    val format: DownloadFormat,
    val bitrateKbps: Int,
    val status: DownloadStatus = DownloadStatus.PENDING,
    val progress: Int = 0,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val error: String? = null,
    val savedPath: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)
