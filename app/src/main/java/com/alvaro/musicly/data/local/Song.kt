package com.alvaro.musicly.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "songs",
    indices = [
        Index("title"),
        Index("artist"),
        Index("album"),
        Index("genre"),
        Index("remoteId"),
        Index("cloudLinkId"),
        Index("cloudFolderId"),
    ],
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
    /** `local` (archivo editable) o `cloud` (streaming de Google Drive). */
    @ColumnInfo(defaultValue = "local") val source: String = SOURCE_LOCAL,
    /** Id del archivo/carpeta en Google Drive (se conserva en copias descargadas). */
    val remoteId: String? = null,
    /** Carpeta pública de Drive a la que pertenece la pista. */
    val cloudLinkId: String? = null,
    /** Carpeta directa de Drive que contiene la pista. */
    val cloudFolderId: String? = null,
    /** Ruta relativa dentro de la carpeta de Drive vinculada. */
    val remotePath: String? = null,
    val mimeType: String? = null,
    @ColumnInfo(defaultValue = "0") val sizeBytes: Long = 0L,
    val etag: String? = null,
    val modifiedTime: String? = null,
    val thumbnailUrl: String? = null,
    /** False cuando la copia ya no está en Drive; la copia local se conserva. */
    @ColumnInfo(defaultValue = "1") val cloudAvailable: Boolean = true,
) {
    val isCloudStreaming: Boolean get() = source == SOURCE_CLOUD
    val isCloudDownloaded: Boolean
        get() = source == SOURCE_LOCAL && remoteId != null && cloudLinkId != null
    val isCloudOrigin: Boolean get() = remoteId != null && cloudLinkId != null
    val showCloudIcon: Boolean
        get() = remoteId != null && cloudAvailable && (isCloudStreaming || isCloudDownloaded)

    companion object {
        const val SOURCE_LOCAL = "local"
        const val SOURCE_CLOUD = "cloud"
        const val CLOUD_URI_PREFIX = "musicly-cloud://gdrive/"
    }
}
