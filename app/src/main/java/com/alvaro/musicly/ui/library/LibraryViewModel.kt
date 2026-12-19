package com.alvaro.musicly.ui.library

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.R
import com.alvaro.musicly.data.local.CloudFolder
import com.alvaro.musicly.data.local.CloudLink
import com.alvaro.musicly.data.local.QueueItem
import com.alvaro.musicly.data.local.SavedQueue
import com.alvaro.musicly.data.local.Song
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LibraryFilter { ALL, FAVORITES, RECENT, MOST_PLAYED }

enum class LibraryTab { SONGS, PLAYLISTS, ALBUMS, ARTISTS, GENRES, FOLDERS }

/** Elemento de la lista de grupos (álbum, artista, género o carpeta). */
data class GroupEntry(
    val key: String,
    val title: String,
    val subtitle: String,
    val count: Int,
    val iconRes: Int,
    /** Canción representativa: en álbumes se usa su carátula incrustada. */
    val coverSong: Song? = null,
    /** Indica que el grupo contiene pistas de nube (icono junto al contador). */
    val hasCloud: Boolean = false,
    /** Si no es null, el grupo es una carpeta navegable de Google Drive. */
    val cloudLinkId: String? = null,
    val cloudFolderId: String? = null,
)

/** Grupo abierto: muestra las canciones que lo componen. */
data class GroupSelection(
    val tab: LibraryTab,
    val key: String,
    val title: String,
)

/** Ubicación actual dentro del árbol de carpetas de Google Drive. */
data class CloudLocation(
    val linkId: String,
    val linkName: String,
    val folderId: String,
    val folderName: String,
    val parentFolderId: String?,
    val breadcrumb: String,
) {
    val isRoot: Boolean get() = parentFolderId == null
}

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MusiclyApp
    private val repository = app.libraryRepository
    private val cloudRepository = app.cloudRepository
    private val cloudReady: StateFlow<Boolean> = app.cloudSettings.ready
    private val cloudLinks: StateFlow<List<CloudLink>> = cloudRepository.links.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList(),
    )
    private val cloudFolders: StateFlow<List<CloudFolder>> = cloudRepository.folders.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList(),
    )

    private val _favoriteIds = MutableStateFlow<Set<Long>>(emptySet())
    val favoriteIds: StateFlow<Set<Long>> = _favoriteIds.asStateFlow()

    init {
        viewModelScope.launch {
            repository.favoriteIds.collect { _favoriteIds.value = it.toHashSet() }
        }
        viewModelScope.launch { app.downloadRepository.recoverInterrupted() }
    }

    private val query = MutableStateFlow("")
    val queryText: StateFlow<String> = query.asStateFlow()
    private val _filter = MutableStateFlow(LibraryFilter.ALL)
    val filter: StateFlow<LibraryFilter> = _filter.asStateFlow()

    private val _tab = MutableStateFlow(LibraryTab.SONGS)
    val tab: StateFlow<LibraryTab> = _tab.asStateFlow()

    private val _selection = MutableStateFlow<GroupSelection?>(null)
    val selection: StateFlow<GroupSelection?> = _selection.asStateFlow()

    private val _cloudLocation = MutableStateFlow<CloudLocation?>(null)
    val cloudLocation: StateFlow<CloudLocation?> = _cloudLocation.asStateFlow()

    /** Canciones visibles respetando que el streaming se oculta con Nube desactivada. */
    private val visibleAllSongs: StateFlow<List<Song>> = combine(
        repository.songs,
        cloudReady,
    ) { songs, ready ->
        if (ready) songs else songs.filter { !it.isCloudStreaming }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    private val visibleSongs = combine(query, _filter, cloudReady) { text, filter, ready ->
        Triple(text, filter, ready)
    }.flatMapLatest { (text, filter, ready) ->
        val source = if (text.isNotBlank()) {
            repository.search(text)
        } else {
            when (filter) {
                LibraryFilter.ALL, LibraryFilter.FAVORITES -> repository.songs
                LibraryFilter.RECENT -> repository.recentlyPlayed
                LibraryFilter.MOST_PLAYED -> repository.mostPlayed
            }
        }
        source.map { list ->
            if (ready) list else list.filter { !it.isCloudStreaming }
        }
    }

    val songs: StateFlow<List<SongListItem>> =
        combine(visibleSongs, repository.favoriteIds, _filter, _selection) {
                list, favoriteIds, filter, selection ->
            val favorites = favoriteIds.toHashSet()
            list.asSequence()
                .filter { song ->
                    selection != null || filter != LibraryFilter.FAVORITES ||
                        song.mediaId in favorites
                }
                .filter { song -> selection == null || song.matches(selection) }
                .map { SongListItem(song = it, isFavorite = it.mediaId in favorites) }
                .toList()
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    /** Canciones directas de la carpeta de Drive abierta (streaming + copias locales). */
    val cloudFolderSongs: StateFlow<List<SongListItem>> =
        combine(visibleAllSongs, repository.favoriteIds, _cloudLocation) {
                songs, favoriteIds, location ->
            if (location == null) {
                emptyList()
            } else {
                val favorites = favoriteIds.toHashSet()
                songs.asSequence()
                    .filter {
                        it.cloudLinkId == location.linkId &&
                            it.cloudFolderId == location.folderId
                    }
                    .map { SongListItem(song = it, isFavorite = it.mediaId in favorites) }
                    .toList()
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    /** Subcarpetas reales de la carpeta abierta con su total recursivo de canciones. */
    val cloudSubfolders: StateFlow<List<GroupEntry>> =
        combine(cloudFolders, visibleAllSongs, _cloudLocation) {
                folders, songs, location ->
            if (location == null) emptyList() else buildCloudSubfolders(folders, songs, location)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    val groups: StateFlow<List<GroupEntry>> =
        combine(visibleAllSongs, _tab, query, cloudLinks, cloudReady) {
                songs, tab, text, links, ready ->
            buildGroups(songs, tab, text, links, ready)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    fun scan() {
        if (_scanning.value) return
        viewModelScope.launch {
            _scanning.value = true
            val outcome = try {
                repository.scan()
            } finally {
                _scanning.value = false
            }
            if (outcome.newSongs.isNotEmpty()) {
                app.autoMetadataResolver.launchResolve(outcome.newSongs)
            }
        }
    }

    fun setQuery(text: String) {
        query.value = text
    }

    fun setFilter(filter: LibraryFilter) {
        _filter.value = filter
    }

    fun setTab(tab: LibraryTab) {
        _tab.value = tab
        _selection.value = null
        _cloudLocation.value = null
    }

    fun openGroup(entry: GroupEntry) {
        val linkId = entry.cloudLinkId
        val folderId = entry.cloudFolderId
        if (linkId != null && folderId != null) {
            openCloudFolder(linkId, folderId)
            return
        }
        openGroup(_tab.value, entry.key, entry.title)
    }

    fun openGroup(tab: LibraryTab, key: String, title: String) {
        _cloudLocation.value = null
        _tab.value = tab
        _selection.value = GroupSelection(tab, key, title)
        query.value = ""
    }

    /** Abre una carpeta de Drive (raíz o subcarpeta) manteniendo el árbol real. */
    fun openCloudFolder(linkId: String, folderId: String) {
        val folders = cloudFolders.value
        val links = cloudLinks.value
        val folder = folders.firstOrNull { it.linkId == linkId && it.folderId == folderId }
        val link = links.firstOrNull { it.linkId == linkId }
        val root = folders.firstOrNull { it.linkId == linkId && it.parentId == null }
        val rootName = root?.name ?: link?.name ?: app.getString(R.string.cloud_drive_label)
        val pathParts = folder?.relativePath
            ?.split('/')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        val crumbs = buildList {
            add(app.getString(R.string.cloud_drive_label))
            add(rootName)
            pathParts.forEach { add(it) }
        }
        _cloudLocation.value = CloudLocation(
            linkId = linkId,
            linkName = link?.name ?: rootName,
            folderId = folderId,
            folderName = folder?.name ?: rootName,
            parentFolderId = folder?.parentId,
            breadcrumb = crumbs.joinToString(" / "),
        )
        _selection.value = null
        _tab.value = LibraryTab.FOLDERS
        query.value = ""
    }

    /** Vuelve una carpeta arriba; desde la raíz de Drive vuelve a la lista de carpetas. */
    fun navigateCloudUp() {
        val location = _cloudLocation.value ?: return
        val parent = location.parentFolderId
        if (parent == null) {
            _cloudLocation.value = null
            _selection.value = null
        } else {
            openCloudFolder(location.linkId, parent)
        }
    }

    fun clearGroup() {
        _selection.value = null
        _cloudLocation.value = null
    }

    fun toggleFavorite(song: Song) {
        viewModelScope.launch { repository.toggleFavorite(song.mediaId) }
    }

    fun recordPlay(songId: Long) {
        viewModelScope.launch { repository.recordPlay(songId) }
    }

    fun saveQueue(
        items: List<QueueItem>,
        currentIndex: Int,
        positionMs: Long,
        shuffle: Boolean,
        repeatMode: Int,
    ) {
        viewModelScope.launch {
            repository.saveQueue(items, currentIndex, positionMs, shuffle, repeatMode)
        }
    }

    suspend fun loadSavedQueue(): SavedQueue? = repository.loadQueue()

    private fun buildCloudSubfolders(
        folders: List<CloudFolder>,
        songs: List<Song>,
        location: CloudLocation,
    ): List<GroupEntry> {
        val linkFolders = folders.filter { it.linkId == location.linkId }
        val children = linkFolders.filter { it.parentId == location.folderId }
        if (children.isEmpty()) return emptyList()
        val songsByFolder = songs
            .filter { it.cloudLinkId == location.linkId && it.cloudFolderId != null }
            .groupBy { it.cloudFolderId }
        val childrenByParent = linkFolders.groupBy { it.parentId }

        fun totalSongs(folderId: String): Int {
            var total = songsByFolder[folderId]?.size ?: 0
            val visited = hashSetOf(folderId)
            val stack = ArrayDeque<String>()
            stack.add(folderId)
            while (stack.isNotEmpty()) {
                val current = stack.removeLast()
                childrenByParent[current].orEmpty().forEach { child ->
                    if (visited.add(child.folderId)) {
                        total += songsByFolder[child.folderId]?.size ?: 0
                        stack.add(child.folderId)
                    }
                }
            }
            return total
        }

        return children.mapNotNull { child ->
            val count = totalSongs(child.folderId)
            if (count <= 0) return@mapNotNull null
            GroupEntry(
                key = "${location.linkId}:${child.folderId}",
                title = child.name,
                subtitle = "",
                count = count,
                iconRes = R.drawable.ic_folder,
                hasCloud = true,
                cloudLinkId = location.linkId,
                cloudFolderId = child.folderId,
            )
        }.sortedBy { it.title.lowercase() }
    }

    private fun countSongsInLink(songs: List<Song>, linkId: String): Int =
        songs.count { it.cloudLinkId == linkId }

    private fun buildGroups(
        songs: List<Song>,
        tab: LibraryTab,
        text: String,
        links: List<CloudLink>,
        cloudReady: Boolean,
    ): List<GroupEntry> {
        val app = getApplication<Application>()
        val queryText = text.trim().lowercase()
        val entries: List<GroupEntry> = when (tab) {
            LibraryTab.SONGS -> emptyList()
            LibraryTab.ALBUMS -> songs.groupBy { it.album.trim() }
                .map { (name, list) ->
                    GroupEntry(
                        key = name,
                        title = name.ifBlank { app.getString(R.string.unknown_album) },
                        subtitle = "",
                        count = list.size,
                        iconRes = R.drawable.ic_album,
                        coverSong = list.firstOrNull { it.albumId > 0 } ?: list.firstOrNull(),
                        hasCloud = list.any { it.showCloudIcon || (it.isCloudStreaming && it.cloudAvailable) },
                    )
                }
            LibraryTab.ARTISTS -> songs.groupBy { it.artist.trim() }
                .map { (name, list) ->
                    GroupEntry(
                        key = name,
                        title = name.ifBlank { app.getString(R.string.unknown_artist) },
                        subtitle = "",
                        count = list.size,
                        iconRes = R.drawable.ic_artist,
                        hasCloud = list.any { it.showCloudIcon || (it.isCloudStreaming && it.cloudAvailable) },
                    )
                }
            LibraryTab.GENRES -> songs.groupBy { it.genre.trim() }
                .filterKeys { it.isNotBlank() }
                .map { (name, list) ->
                    GroupEntry(
                        key = name,
                        title = name,
                        subtitle = "",
                        count = list.size,
                        iconRes = R.drawable.ic_genre,
                        hasCloud = list.any { it.showCloudIcon || (it.isCloudStreaming && it.cloudAvailable) },
                    )
                }
            LibraryTab.FOLDERS -> {
                val localFolders = songs
                    .filter { it.cloudLinkId == null }
                    .groupBy { it.filePath?.substringBeforeLast('/') ?: "" }
                    .filterKeys { it.isNotBlank() }
                    .map { (path, list) ->
                        GroupEntry(
                            key = path,
                            title = path.substringAfterLast('/'),
                            subtitle = path,
                            count = list.size,
                            iconRes = R.drawable.ic_folder,
                        )
                    }
                val cloudEntries = links.mapNotNull { link ->
                    val count = countSongsInLink(songs, link.linkId)
                    if (!cloudReady && count == 0) return@mapNotNull null
                    GroupEntry(
                        key = "cloud:${link.linkId}",
                        title = app.getString(R.string.cloud_drive_folder_prefix, link.name),
                        subtitle = "",
                        count = count,
                        iconRes = R.drawable.ic_cloud,
                        hasCloud = false,
                        cloudLinkId = link.linkId,
                        cloudFolderId = link.linkId,
                    )
                }
                cloudEntries + localFolders
            }
            LibraryTab.PLAYLISTS -> emptyList()
        }
        return entries
            .filter {
                queryText.isEmpty() ||
                    it.title.lowercase().contains(queryText) ||
                    it.subtitle.lowercase().contains(queryText)
            }
            .sortedBy { it.title.lowercase() }
    }
}

private fun Song.matches(selection: GroupSelection): Boolean = when (selection.tab) {
    LibraryTab.ALBUMS -> album.trim() == selection.key
    LibraryTab.ARTISTS -> artist.trim() == selection.key
    LibraryTab.GENRES -> genre.trim() == selection.key
    LibraryTab.FOLDERS -> cloudLinkId == null && filePath?.substringBeforeLast('/') == selection.key
    LibraryTab.SONGS, LibraryTab.PLAYLISTS -> true
}
