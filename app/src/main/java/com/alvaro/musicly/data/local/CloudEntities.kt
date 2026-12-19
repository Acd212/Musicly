package com.alvaro.musicly.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Carpeta pública de Google Drive vinculada por el usuario. */
@Entity(tableName = "cloud_links")
data class CloudLink(
    @PrimaryKey val linkId: String,
    val url: String,
    val name: String,
    val addedAt: Long,
    val lastSyncAt: Long = 0L,
    val lastError: String? = null,
)

/** Árbol real de carpetas descubierto en Drive (se navega jerárquicamente). */
@Entity(
    tableName = "cloud_folders",
    primaryKeys = ["linkId", "folderId"],
    indices = [Index("linkId", "parentId")],
)
data class CloudFolder(
    val linkId: String,
    val folderId: String,
    val parentId: String?,
    val name: String,
    /** "" para la carpeta raíz vinculada; "Género/Artista" en subcarpetas. */
    val relativePath: String,
)
