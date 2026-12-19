package com.alvaro.musicly.data.local

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import com.alvaro.musicly.R
import com.alvaro.musicly.data.metadata.OpusFileParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

data class LibraryScanResult(
    val total: Int,
    val newSongs: List<Song>,
)

data class SavedQueueEntry(
    val song: Song,
    val manual: Boolean,
)

data class SavedQueue(
    val entries: List<SavedQueueEntry>,
    val currentIndex: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeatMode: Int,
)

/**
 * Descubre el audio del dispositivo con MediaStore y lo mantiene en Room.
 * Room es la fuente de verdad para la UI; MediaStore solo se usa al escanear.
 */
class MusicLibraryRepository(
    private val context: Context,
    private val songDao: SongDao,
    private val favoriteDao: FavoriteDao,
    private val historyDao: HistoryDao,
    private val queueDao: QueueDao,
    private val settings: AppSettings,
) {

    val songs: Flow<List<Song>> = songDao.observeAll()
    val favoriteIds: Flow<List<Long>> = favoriteDao.observeIds()

    fun search(query: String): Flow<List<Song>> = songDao.search("%${query.trim()}%")

    val recentlyPlayed: Flow<List<Song>> = historyDao.observeRecentlyPlayed()
    val mostPlayed: Flow<List<Song>> = historyDao.observeMostPlayed()
    val history: Flow<List<HistoryEntry>> = historyDao.observeHistory()

    suspend fun clearHistory() = historyDao.clearAll()

    suspend fun allSongsOnce(): List<Song> = songDao.allOnce()

    suspend fun songById(id: Long): Song? = songDao.byId(id)

    suspend fun updateSongInfo(
        song: Song,
        title: String,
        artist: String,
        album: String,
        trackNumber: Int,
        year: Int,
        genre: String = song.genre,
    ) {
        songDao.insertAll(
            listOf(
                song.copy(
                    title = title,
                    artist = artist,
                    album = album,
                    trackNumber = trackNumber,
                    year = year,
                    genre = genre,
                ),
            ),
        )
    }

    suspend fun toggleFavorite(songId: Long) {
        if (favoriteDao.isFavorite(songId)) {
            favoriteDao.remove(songId)
        } else {
            favoriteDao.add(Favorite(songId = songId, addedAt = System.currentTimeMillis()))
        }
    }

    suspend fun recordPlay(songId: Long) {
        historyDao.record(PlayEvent(songId = songId, playedAt = System.currentTimeMillis()))
    }

    suspend fun saveQueue(
        items: List<QueueItem>,
        currentIndex: Int,
        positionMs: Long,
        shuffle: Boolean,
        repeatMode: Int,
    ) {
        if (items.isEmpty()) return
        queueDao.saveQueue(
            items = items,
            state = QueueState(
                currentIndex = currentIndex,
                positionMs = positionMs,
                shuffle = shuffle,
                repeatMode = repeatMode,
            ),
        )
    }

    suspend fun loadQueue(): SavedQueue? {
        val items = queueDao.loadItems()
        val state = queueDao.loadState()
        if (items.isEmpty() || state == null) return null
        val byId = songDao.byIds(items.map { it.songId }).associateBy { it.mediaId }
        val entries = items.mapNotNull { item ->
            byId[item.songId]?.let { SavedQueueEntry(it, item.manual) }
        }
        if (entries.isEmpty()) return null
        return SavedQueue(
            entries = entries,
            currentIndex = state.currentIndex.coerceIn(0, entries.lastIndex),
            positionMs = state.positionMs.coerceAtLeast(0),
            shuffle = state.shuffle,
            repeatMode = state.repeatMode,
        )
    }

    suspend fun scan(): LibraryScanResult = withContext(Dispatchers.IO) {
        val existingSongs = songDao.allOnce().associateBy { it.mediaId }
        val existingIds = existingSongs.keys
        val existingGenres = existingSongs.mapValues { it.value.genre }
        // Las copias descargadas de Drive ya tienen fila propia con icono de nube:
        // el escaneo de MediaStore no debe crear una segunda fila duplicada.
        val cloudCopyIds = existingSongs.values
            .filter { it.isCloudDownloaded }
            .mapTo(hashSetOf()) { it.mediaId }
        val cloudCopyPaths = existingSongs.values
            .filter { it.isCloudDownloaded }
            .mapNotNullTo(hashSetOf()) { it.filePath }
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.SIZE,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE"

        val unknownArtist = context.getString(R.string.unknown_artist)
        val unknownAlbum = context.getString(R.string.unknown_album)
        val untitled = context.getString(R.string.untitled_song)
        val found = mutableListOf<Song>()
        val genreByMediaId = loadGenreMap(resolver)

        val minDurationMs = settings.minDurationSec * 1000L
        val minSizeBytes = settings.minSizeKb * 1024L
        val folderRoots = MusicFolders.folders(context, settings.songFolderUris).map { it.path }

        resolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val albumIdColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val trackColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            val yearColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
            val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val dataColumn = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
            val sizeColumn = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val durationMs = cursor.getLong(durationColumn)
                val sizeBytes = if (sizeColumn >= 0) cursor.getLong(sizeColumn) else 0L
                val path = if (dataColumn >= 0) cursor.getString(dataColumn) else null
                if (id in cloudCopyIds || (path != null && path in cloudCopyPaths)) continue
                if (!passesFilters(path, durationMs, sizeBytes, minDurationMs, minSizeBytes, folderRoots)) {
                    continue
                }
                found += Song(
                    mediaId = id,
                    title = cursor.getString(titleColumn) ?: untitled,
                    artist = cursor.getString(artistColumn)?.takeUnless { it == MediaStore.UNKNOWN_STRING } ?: unknownArtist,
                    album = cursor.getString(albumColumn)?.takeUnless { it == MediaStore.UNKNOWN_STRING } ?: unknownAlbum,
                    albumId = cursor.getLong(albumIdColumn),
                    durationMs = durationMs,
                    trackNumber = cursor.getInt(trackColumn),
                    // Si el proveedor de MediaStore no trae género, se conserva el
                    // editado previamente en la app en lugar de borrarlo al reescanear.
                    genre = genreByMediaId[id]?.takeIf { it.isNotBlank() }
                        ?: existingGenres[id].orEmpty(),
                    year = cursor.getInt(yearColumn),
                    dateAdded = cursor.getLong(dateAddedColumn),
                    contentUri = ContentUris.withAppendedId(collection, id).toString(),
                    filePath = path,
                )
            }
        }

        found += scanUnindexedOpus(
            resolver = resolver,
            indexedPaths = found.mapNotNull { it.filePath }.toHashSet() + cloudCopyPaths,
            unknownArtist = unknownArtist,
            unknownAlbum = unknownAlbum,
            minDurationMs = minDurationMs,
            minSizeBytes = minSizeBytes,
            folderRoots = folderRoots,
            previousGenres = existingGenres,
            excludedIds = cloudCopyIds,
        )

        val newSongs = found.filter { it.mediaId !in existingIds }
        songDao.replaceAll(found)
        LibraryScanResult(total = found.size, newSongs = newSongs)
    }

    /**
     * Mapa mediaId → género desde el proveedor de géneros de MediaStore
     * (la columna `genre` directa no es fiable en todos los dispositivos).
     * Si el proveedor falla o no existe, devuelve un mapa vacío y la
     * pestaña de Géneros simplemente no mostrará grupos.
     */
    private fun loadGenreMap(
        resolver: android.content.ContentResolver,
    ): Map<Long, String> = runCatching {
        val result = mutableMapOf<Long, String>()
        val genresUri = MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI
        val genreProjection = arrayOf(
            MediaStore.Audio.Genres._ID,
            MediaStore.Audio.GenresColumns.NAME,
        )
        resolver.query(genresUri, genreProjection, null, null, null)?.use { genreCursor ->
            val genreIdColumn = genreCursor.getColumnIndexOrThrow(MediaStore.Audio.Genres._ID)
            val genreNameColumn = genreCursor.getColumnIndexOrThrow(MediaStore.Audio.GenresColumns.NAME)
            while (genreCursor.moveToNext()) {
                val genreId = genreCursor.getLong(genreIdColumn)
                val genreName = genreCursor.getString(genreNameColumn)?.trim().orEmpty()
                if (genreName.isEmpty()) continue
                val membersUri = MediaStore.Audio.Genres.Members.getContentUri("external", genreId)
                val memberProjection = arrayOf(MediaStore.Audio.Media._ID)
                runCatching {
                    resolver.query(membersUri, memberProjection, null, null, null)?.use { members ->
                        val memberIdColumn = members.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                        while (members.moveToNext()) {
                            result.putIfAbsent(members.getLong(memberIdColumn), genreName)
                        }
                    }
                }
            }
        }
        result
    }.getOrDefault(emptyMap())

    /**
     * En Android 7 MediaStore no indexa los .opus como audio (a veces ni como
     * archivo con nombre). Se buscan en la tabla de archivos y se leen sus
     * etiquetas/duración con [OpusFileParser].
     */
    private fun passesFilters(
        path: String?,
        durationMs: Long,
        sizeBytes: Long,
        minDurationMs: Long,
        minSizeBytes: Long,
        folderRoots: List<String>,
    ): Boolean {
        if (isNonMusicPath(path)) return false
        if (minDurationMs > 0 && durationMs < minDurationMs) return false
        if (minSizeBytes > 0 && sizeBytes < minSizeBytes) return false
        return MusicFolders.matches(path, folderRoots)
    }

    /**
     * Carpetas que nunca se tratan como música aunque MediaStore las marque como
     * audio o el respaldo de Opus las encuentre: tonos del sistema y audios de WhatsApp.
     */
    private fun isNonMusicPath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return path.split('/').any { segment ->
            segment.equals("WhatsApp", ignoreCase = true) ||
                segment.equals("Ringtones", ignoreCase = true) ||
                segment.equals("Notifications", ignoreCase = true) ||
                segment.equals("Alarms", ignoreCase = true)
        }
    }

    private fun scanUnindexedOpus(
        resolver: android.content.ContentResolver,
        indexedPaths: Set<String>,
        unknownArtist: String,
        unknownAlbum: String,
        minDurationMs: Long,
        minSizeBytes: Long,
        folderRoots: List<String>,
        previousGenres: Map<Long, String>,
        excludedIds: Set<Long> = emptySet(),
    ): List<Song> {
        val results = mutableListOf<Song>()
        val filesCollection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DATA,
        )
        val selection = "${MediaStore.Files.FileColumns.DATA} LIKE '%.opus'"

        runCatching {
            resolver.query(filesCollection, projection, selection, null, null)?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val dataColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)
                while (cursor.moveToNext()) {
                    val path = cursor.getString(dataColumn) ?: continue
                    if (path in indexedPaths) continue
                    val file = java.io.File(path)
                    if (!file.isFile || !file.canRead()) continue

                    val fileId = cursor.getLong(idColumn)
                    if (fileId in excludedIds || -fileId in excludedIds) continue
                    val metadata = OpusFileParser.parse(file)
                    val durationMs = metadata?.durationMs ?: 0L
                    if (!passesFilters(
                            path = path,
                            durationMs = durationMs,
                            sizeBytes = file.length(),
                            minDurationMs = minDurationMs,
                            minSizeBytes = minSizeBytes,
                            folderRoots = folderRoots,
                        )
                    ) {
                        continue
                    }
                    results += Song(
                        mediaId = -fileId,
                        title = metadata?.title ?: file.nameWithoutExtension,
                        artist = metadata?.artist ?: unknownArtist,
                        album = metadata?.album ?: unknownAlbum,
                        albumId = 0L,
                        durationMs = durationMs,
                        trackNumber = metadata?.trackNumber ?: 0,
                        genre = metadata?.genre?.takeIf { it.isNotBlank() }
                            ?: previousGenres[-fileId].orEmpty(),
                        year = metadata?.year ?: 0,
                        dateAdded = file.lastModified() / 1000,
                        contentUri = android.content.ContentUris.withAppendedId(filesCollection, fileId).toString(),
                        filePath = path,
                    )
                }
            }
        }
        return results
    }
}
