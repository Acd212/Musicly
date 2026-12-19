package com.alvaro.musicly.ui.library

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.R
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
)

/** Grupo abierto: muestra las canciones que lo componen. */
data class GroupSelection(
    val tab: LibraryTab,
    val key: String,
    val title: String,
)

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MusiclyApp
    private val repository = app.libraryRepository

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

    private val visibleSongs = combine(query, _filter) { text, filter -> text to filter }
        .flatMapLatest { (text, filter) ->
            if (text.isNotBlank()) {
                repository.search(text)
            } else {
                when (filter) {
                    LibraryFilter.ALL, LibraryFilter.FAVORITES -> repository.songs
                    LibraryFilter.RECENT -> repository.recentlyPlayed
                    LibraryFilter.MOST_PLAYED -> repository.mostPlayed
                }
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

    val groups: StateFlow<List<GroupEntry>> =
        combine(repository.songs, _tab, query) { songs, tab, text ->
            buildGroups(songs, tab, text)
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
    }

    fun openGroup(entry: GroupEntry) {
        openGroup(_tab.value, entry.key, entry.title)
    }

    fun openGroup(tab: LibraryTab, key: String, title: String) {
        _tab.value = tab
        _selection.value = GroupSelection(tab, key, title)
        query.value = ""
    }

    fun clearGroup() {
        _selection.value = null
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

    private fun buildGroups(songs: List<Song>, tab: LibraryTab, text: String): List<GroupEntry> {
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
                    )
                }
            LibraryTab.FOLDERS -> songs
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
    LibraryTab.FOLDERS -> filePath?.substringBeforeLast('/') == selection.key
    LibraryTab.SONGS, LibraryTab.PLAYLISTS -> true
}
