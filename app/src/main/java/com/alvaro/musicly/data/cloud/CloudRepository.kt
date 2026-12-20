package com.alvaro.musicly.data.cloud

import android.content.Context
import androidx.room.withTransaction
import com.alvaro.musicly.R
import com.alvaro.musicly.data.local.CloudFolder
import com.alvaro.musicly.data.local.CloudLink
import com.alvaro.musicly.data.local.MusiclyDatabase
import com.alvaro.musicly.data.local.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Sincroniza carpetas públicas de Google Drive con la biblioteca local:
 * recorre el árbol completo, guarda la jerarquía real de carpetas y conserva
 * las copias descargadas aunque el archivo desaparezca de Drive.
 */
class CloudRepository(
    private val context: Context,
    private val database: MusiclyDatabase,
    private val settings: CloudSettings,
    private val network: NetworkMonitor,
    private val client: GoogleDriveClient,
) {
    private val cloudDao = database.cloudDao()
    private val songDao = database.songDao()

    val links: Flow<List<CloudLink>> = cloudDao.observeLinks()
    val folders: Flow<List<CloudFolder>> = cloudDao.observeAllFolders()

    suspend fun foldersOnce(linkId: String): List<CloudFolder> = cloudDao.foldersOnce(linkId)
    suspend fun linkSongsOnce(linkId: String): List<Song> = cloudDao.linkSongsOnce(linkId)
    suspend fun songById(id: Long): Song? = songDao.byId(id)

    private fun requireReady() {
        if (!settings.isEnabled) throw CloudException(CloudException.Kind.NOT_CONFIGURED)
        if (settings.apiKey.isBlank()) throw CloudException(CloudException.Kind.NOT_CONFIGURED)
        if (!network.isOnlineNow) throw CloudException(CloudException.Kind.OFFLINE)
    }

    /** Valida y añade una carpeta pública; la sincroniza de inmediato. */
    suspend fun addLink(input: String): CloudLink = withContext(Dispatchers.IO) {
        if (!settings.isEnabled) throw CloudException(CloudException.Kind.NOT_CONFIGURED)
        if (settings.apiKey.isBlank()) throw CloudException(CloudException.Kind.NOT_CONFIGURED)
        val folderId = DriveLinks.folderIdFromUrl(input)
            ?: throw CloudException(CloudException.Kind.INVALID_LINK)
        if (cloudDao.linkById(folderId) != null) {
            throw CloudException(CloudException.Kind.ALREADY_LINKED)
        }
        if (!network.isOnlineNow) throw CloudException(CloudException.Kind.OFFLINE)
        val name = try {
            client.folderName(folderId, settings.apiKey)
        } catch (e: DriveException) {
            throw e.toCloudException()
        }
        val link = CloudLink(
            linkId = folderId,
            url = DriveLinks.canonicalUrl(folderId),
            name = name,
            addedAt = System.currentTimeMillis(),
        )
        cloudDao.upsertLink(link)
        try {
            syncLink(folderId)
            cloudDao.linkById(folderId) ?: link
        } catch (e: CloudException) {
            // Si la primera sincronización falla no se deja un enlace a medias.
            cloudDao.deleteFolders(folderId)
            cloudDao.deleteLinkRow(folderId)
            throw e
        }
    }

    suspend fun unlink(linkId: String) {
        database.withTransaction {
            val rows = cloudDao.allCloudRowsForLink(linkId)
            for (row in rows) {
                if (row.source == Song.SOURCE_CLOUD) {
                    cloudDao.deleteSongWithRefs(row.mediaId)
                } else {
                    // La copia descargada queda como canción local normal.
                    cloudDao.upsertSong(
                        row.copy(
                            source = Song.SOURCE_LOCAL,
                            remoteId = null,
                            cloudLinkId = null,
                            cloudFolderId = null,
                            remotePath = null,
                            mimeType = null,
                            sizeBytes = 0L,
                            etag = null,
                            modifiedTime = null,
                            thumbnailUrl = null,
                            cloudAvailable = true,
                        ),
                    )
                }
            }
            cloudDao.deleteFolders(linkId)
            cloudDao.deleteLinkRow(linkId)
        }
    }

    /** Sincronización completa de una carpeta vinculada. No muta nada si falla la red. */
    suspend fun syncLink(linkId: String): Int = withContext(Dispatchers.IO) {
        requireReady()
        val link = cloudDao.linkById(linkId)
            ?: throw CloudException(CloudException.Kind.NOT_PUBLIC_OR_MISSING)
        try {
            syncLinkWithClient(link)
        } catch (e: CloudException) {
            cloudDao.updateLink(link.copy(lastError = e.kind.name))
            throw e
        } catch (e: DriveException) {
            val mapped = e.toCloudException()
            cloudDao.updateLink(link.copy(lastError = mapped.kind.name))
            throw mapped
        }
    }

    suspend fun syncAll() {
        if (!settings.isReady) throw CloudException(CloudException.Kind.NOT_CONFIGURED)
        if (!network.isOnlineNow) throw CloudException(CloudException.Kind.OFFLINE)
        var firstError: CloudException? = null
        for (link in cloudDao.linksOnce()) {
            try {
                syncLink(link.linkId)
            } catch (e: CloudException) {
                if (firstError == null) firstError = e
            }
        }
        firstError?.let { throw it }
    }

    private suspend fun syncLinkWithClient(link: CloudLink): Int {
        val key = settings.apiKey
        val rootId = link.linkId
        val rootName = try {
            client.folderName(rootId, key)
        } catch (e: DriveException) {
            throw e.toCloudException()
        }

        data class RemoteAudio(
            val file: GoogleDriveClient.DriveFile,
            val folderId: String,
            val folderPath: String,
            val title: String,
        )

        val allFolders = mutableListOf<CloudFolder>()
        allFolders += CloudFolder(
            linkId = link.linkId,
            folderId = rootId,
            parentId = null,
            name = rootName,
            relativePath = "",
        )
        val audios = mutableListOf<RemoteAudio>()
        val queue = ArrayDeque<Pair<String, String>>()
        queue.add(rootId to "")

        while (queue.isNotEmpty()) {
            val (folderId, path) = queue.removeFirst()
            val children = try {
                client.listChildren(folderId, key)
            } catch (e: DriveException) {
                throw e.toCloudException()
            }
            for (child in children) {
                if (child.isFolder) {
                    val childPath = if (path.isBlank()) child.name else "$path/${child.name}"
                    allFolders += CloudFolder(
                        linkId = link.linkId,
                        folderId = child.id,
                        parentId = folderId,
                        name = child.name,
                        relativePath = childPath,
                    )
                    queue.add(child.id to childPath)
                } else if (child.isAudio) {
                    val baseName = child.name.substringBeforeLast('.').ifBlank { child.name }
                    audios += RemoteAudio(child, folderId, path, baseName)
                }
            }
        }

        // Solo se guardan ramas con música en algún descendiente.
        val parentById = allFolders.associate { it.folderId to it.parentId }
        val dirsWithMusic = mutableSetOf<String>()
        audios.forEach { audio ->
            var current: String? = audio.folderId
            while (current != null && dirsWithMusic.add(current)) {
                current = parentById[current]
            }
        }
        val foldersToKeep = allFolders.filter {
            it.folderId == rootId || it.folderId in dirsWithMusic
        }

        val unknownArtist = context.getString(R.string.unknown_artist)
        val unknownAlbum = context.getString(R.string.unknown_album)
        val untitled = context.getString(R.string.untitled_song)

        database.withTransaction {
            val existingRows = cloudDao.allCloudRowsForLink(link.linkId)
            val existingByRemote = existingRows.groupBy { it.remoteId }.mapValues { (_, rows) ->
                rows.sortedBy { if (it.source == Song.SOURCE_LOCAL) 0 else 1 }
            }
            val seenRemoteIds = audios.map { it.file.id }.toSet()

            for (audio in audios) {
                val file = audio.file
                val remotePath = if (audio.folderPath.isBlank()) {
                    file.name
                } else {
                    "${audio.folderPath}/${file.name}"
                }
                val matches = existingByRemote[file.id].orEmpty()
                val localCopy = matches.firstOrNull { it.source == Song.SOURCE_LOCAL }
                val streaming = matches.firstOrNull { it.source == Song.SOURCE_CLOUD }
                if (localCopy != null) {
                    cloudDao.upsertSong(
                        localCopy.copy(
                            cloudLinkId = link.linkId,
                            cloudFolderId = audio.folderId,
                            remotePath = remotePath,
                            mimeType = file.mimeType.ifBlank { localCopy.mimeType },
                            sizeBytes = file.sizeBytes,
                            etag = file.md5Checksum,
                            modifiedTime = file.modifiedTime,
                            thumbnailUrl = file.thumbnailLink ?: localCopy.thumbnailUrl,
                            cloudAvailable = true,
                        ),
                    )
                    if (streaming != null && streaming.mediaId != localCopy.mediaId) {
                        cloudDao.deleteSongWithRefs(streaming.mediaId)
                    }
                } else if (streaming != null) {
                    cloudDao.upsertSong(
                        streaming.copy(
                            title = audio.title.ifBlank { untitled },
                            cloudLinkId = link.linkId,
                            cloudFolderId = audio.folderId,
                            remotePath = remotePath,
                            mimeType = file.mimeType,
                            sizeBytes = file.sizeBytes,
                            etag = file.md5Checksum,
                            modifiedTime = file.modifiedTime,
                            thumbnailUrl = file.thumbnailLink,
                            cloudAvailable = true,
                        ),
                    )
                } else {
                    val mediaId = CloudIds.mediaIdFor(file.id)
                    val existingById = cloudDao.songById(mediaId)
                    if (existingById != null && existingById.remoteId != file.id) {
                        // Hash poco probable en colisión: se evita sobrescribir otra pista.
                        continue
                    }
                    cloudDao.upsertSong(
                        Song(
                            mediaId = mediaId,
                            title = audio.title.ifBlank { untitled },
                            artist = unknownArtist,
                            album = unknownAlbum,
                            albumId = 0L,
                            durationMs = 0L,
                            trackNumber = 0,
                            genre = "",
                            year = 0,
                            dateAdded = System.currentTimeMillis() / 1000,
                            contentUri = CloudIds.cloudUri(file.id),
                            filePath = null,
                            source = Song.SOURCE_CLOUD,
                            remoteId = file.id,
                            cloudLinkId = link.linkId,
                            cloudFolderId = audio.folderId,
                            remotePath = remotePath,
                            mimeType = file.mimeType,
                            sizeBytes = file.sizeBytes,
                            etag = file.md5Checksum,
                            modifiedTime = file.modifiedTime,
                            thumbnailUrl = file.thumbnailLink,
                            cloudAvailable = true,
                        ),
                    )
                }
            }

            for (row in existingRows) {
                if (row.remoteId == null || row.remoteId in seenRemoteIds) continue
                if (row.source == Song.SOURCE_CLOUD) {
                    // Una pista solo en streaming que ya no está en Drive desaparece.
                    cloudDao.deleteSongWithRefs(row.mediaId)
                } else if (row.cloudAvailable) {
                    // La copia local se conserva; solo pierde el icono de nube.
                    cloudDao.upsertSong(row.copy(cloudAvailable = false))
                }
            }

            cloudDao.replaceFolders(link.linkId, foldersToKeep)
            cloudDao.updateLink(
                link.copy(
                    name = rootName,
                    lastSyncAt = System.currentTimeMillis(),
                    lastError = null,
                ),
            )
        }
        repairMissingDurations(link.linkId)
        return audios.size
    }

    /** Completa la duración de copias descargadas antiguas que se guardaron sin ella. */
    private suspend fun repairMissingDurations(linkId: String) {
        val rows = cloudDao.linkSongsOnce(linkId).filter {
            it.isCloudDownloaded && it.durationMs <= 0L && it.filePath != null
        }
        for (row in rows) {
            val file = row.filePath?.let(::File) ?: continue
            val duration = AudioDuration.of(file)
            if (duration > 0L) cloudDao.upsertSong(row.copy(durationMs = duration))
        }
    }

    /** Canciones en streaming de una carpeta y todas sus subcarpetas. */
    suspend fun streamingTargets(linkId: String, folderId: String): List<Song> {
        val folders = cloudDao.foldersOnce(linkId)
        val childrenByParent = folders.groupBy { it.parentId }
        val descendants = mutableSetOf(folderId)
        val stack = ArrayDeque<String>()
        stack.add(folderId)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            childrenByParent[current].orEmpty().forEach { child ->
                if (descendants.add(child.folderId)) stack.add(child.folderId)
            }
        }
        return cloudDao.linkSongsOnce(linkId).filter {
            it.source == Song.SOURCE_CLOUD &&
                it.cloudAvailable &&
                (it.cloudFolderId == folderId || it.cloudFolderId in descendants)
        }
    }

    suspend fun replaceWithLocalCopy(oldSong: Song, localSong: Song) {
        database.withTransaction {
            val current = cloudDao.songById(oldSong.mediaId)
            if (current != null) {
                cloudDao.replaceSongWithRemap(oldSong.mediaId, localSong)
            } else {
                cloudDao.upsertSong(localSong)
            }
        }
    }

    suspend fun findLocalCopy(remoteId: String, linkId: String?): Song? =
        cloudDao.localCopyFor(remoteId, linkId)

    /** Al borrar una copia descargada se elimina su fila; un próximo sync recrea el streaming. */
    suspend fun deleteDownloadedCopy(song: Song) {
        database.withTransaction { cloudDao.deleteSongWithRefs(song.mediaId) }
    }
}
