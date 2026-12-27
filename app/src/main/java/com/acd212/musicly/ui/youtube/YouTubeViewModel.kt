package com.acd212.musicly.ui.youtube

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.acd212.musicly.MusiclyApp
import com.acd212.musicly.R
import com.acd212.musicly.data.download.DownloadItem
import com.acd212.musicly.data.download.DownloadStatus
import com.acd212.musicly.data.local.Song
import com.acd212.musicly.data.ytmusic.YtMusicDownloaded
import com.acd212.musicly.data.ytmusic.YtMusicSearchFilter
import com.acd212.musicly.data.ytmusic.SearchHistoryStore
import com.acd212.musicly.data.ytmusic.YtMusicSection
import com.acd212.musicly.data.ytmusic.YtMusicSong
import com.acd212.musicly.data.youtube.MusicSearchContinuation
import com.acd212.musicly.data.youtube.YouTubeQuery
import com.acd212.musicly.data.youtube.YouTubeUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.File
import java.io.IOException

class YouTubeViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = (application as MusiclyApp).ytMusicRepository
    private val youTubeRepository = (application as MusiclyApp).youTubeRepository
    private val downloadRepository = (application as MusiclyApp).downloadRepository
    private val searchHistoryStore = SearchHistoryStore(application)

    private val _state = MutableStateFlow(YouTubeUiState())
    val state: StateFlow<YouTubeUiState> = _state.asStateFlow()

    private val _recentSearches = MutableStateFlow(searchHistoryStore.recent())

    /** Búsquedas de texto recientes, de la más reciente a la más antigua. */
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    private var searchJob: Job? = null

    /**
     * Token de la búsqueda vigente. Solo se toca en el hilo principal (las
     * llamadas públicas vienen de la UI y las corrutinas son de `viewModelScope`):
     * cada búsqueda, cambio de filtro o cancelación lo incrementa y, al llegar
     * una respuesta, se descarta si ya no coincide con el capturado al lanzarla.
     * Esto cubre también el caso en que la llamada HTTP cancelada devuelva un
     * error (p. ej. `IOException` de OkHttp) en vez de una cancelación.
     */
    private var searchRequestId: Long = 0L

    init {
        loadHome()
        observeDownloads()
    }

    fun selectTab(tab: YtMusicTab) {
        _state.update { it.copy(tab = tab) }
        when (tab) {
            YtMusicTab.HOME -> if (_state.value.home is YtMusicContent.Idle) loadHome()
            YtMusicTab.EXPLORE -> if (_state.value.explore is YtMusicContent.Idle) loadExplore()
            YtMusicTab.LIBRARY -> Unit
        }
    }

    fun retry() {
        when (_state.value.tab) {
            YtMusicTab.HOME -> if (_state.value.searchQuery.isNotBlank()) search(_state.value.searchQuery) else loadHome()
            YtMusicTab.EXPLORE -> loadExplore()
            YtMusicTab.LIBRARY -> Unit
        }
    }

    fun loadHome() {
        if (_state.value.home is YtMusicContent.Loading) return
        _state.update { it.copy(home = YtMusicContent.Loading) }
        viewModelScope.launch {
            val content = try {
                val sections = repository.home()
                if (sections.isEmpty()) {
                    fallbackHome()
                } else {
                    YtMusicContent.Ready(buildRows(sections))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fallbackHome(e)
            }
            _state.update { it.copy(home = content) }
        }
    }

    /** Respaldo de Inicio: tendencias musicales de NewPipe si la API anónima falla. */
    private suspend fun fallbackHome(error: Exception? = null): YtMusicContent {
        val songs = try {
            youTubeRepository.trendingMusic().map { video ->
                YtMusicSong(
                    videoId = video.videoId,
                    title = video.title,
                    artists = video.uploader,
                    album = null,
                    durationSeconds = video.durationSeconds,
                    thumbnailUrl = video.thumbnailUrl,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        if (songs.isEmpty()) {
            return if (error != null) {
                YtMusicContent.Error(errorMessage(error))
            } else {
                YtMusicContent.Ready(emptyList())
            }
        }
        val rows = mutableListOf<YtMusicRow>()
        rows += YtMusicRow.Header(
            "fallback",
            getApplication<Application>().getString(R.string.ytmusic_trending_title),
        )
        songs.forEach { rows += YtMusicRow.Song(it) }
        return YtMusicContent.Ready(rows)
    }

    fun loadExplore() {
        if (_state.value.explore is YtMusicContent.Loading) return
        _state.update { it.copy(explore = YtMusicContent.Loading) }
        viewModelScope.launch {
            val content = try {
                YtMusicContent.Ready(buildRows(repository.explore()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                YtMusicContent.Error(errorMessage(e))
            }
            _state.update { it.copy(explore = content) }
        }
    }

    fun setFilter(filter: YtMusicSearchFilter) {
        if (filter == _state.value.searchFilter) return
        val query = _state.value.searchQuery
        // Se limpia la paginación de inmediato; si hay búsqueda vigente,
        // search() la reinicia con un token nuevo (y cancela la anterior).
        _state.update {
            it.copy(
                searchFilter = filter,
                searchNextPage = null,
                loadingMore = false,
                endOfResults = false,
            )
        }
        if (query.isNotBlank()) {
            search(query)
        } else {
            searchRequestId++
            searchJob?.cancel()
            searchJob = null
            repository.cancelSearchCalls()
        }
    }

    fun search(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isEmpty()) {
            cancelSearch()
            return
        }
        // Un enlace de YouTube determina el tipo de resultado: no se aplica el filtro de chips.
        val parsed = YouTubeUrl.parse(query)
        val requestId = ++searchRequestId
        val filter = _state.value.searchFilter
        // Antes de lanzar la corrutina: token nuevo, job y llamadas HTTP de la
        // búsqueda anterior cancelados, y estado ya en Loading sin resultados
        // ni paginación de la consulta previa.
        searchJob?.cancel()
        repository.cancelSearchCalls()
        _state.update {
            it.copy(
                search = YtMusicContent.Loading,
                searchQuery = query,
                searchFilter = filter,
                searchNextPage = null,
                loadingMore = false,
                endOfResults = false,
            )
        }
        // Solo se guarda en el historial el texto buscado, nunca un enlace pegado.
        if (parsed is YouTubeQuery.Text) {
            searchHistoryStore.add(parsed.query)
            _recentSearches.value = searchHistoryStore.recent()
        }
        searchJob = viewModelScope.launch {
            try {
                val rows: List<YtMusicRow>
                val nextPage: MusicSearchContinuation?
                when (parsed) {
                    is YouTubeQuery.Text -> if (filter == YtMusicSearchFilter.SONGS) {
                        val page = repository.searchSongsPage(parsed.query)
                        rows = page.items.map { YtMusicRow.Song(it) }
                        nextPage = page.continuation
                    } else {
                        val page = repository.searchCardsPage(parsed.query, filter)
                        rows = page.items.map { YtMusicRow.Card(it) }
                        nextPage = page.continuation
                    }

                    is YouTubeQuery.InvalidLink -> {
                        if (requestId == searchRequestId) {
                            val message = getApplication<Application>()
                                .getString(R.string.youtube_error_invalid_link)
                            _state.update {
                                it.copy(
                                    search = YtMusicContent.Error(message),
                                    searchNextPage = null,
                                    loadingMore = false,
                                    endOfResults = true,
                                )
                            }
                        }
                        return@launch
                    }

                    is YouTubeQuery.Link -> {
                        rows = resolveLinkRows(parsed)
                        nextPage = null
                    }
                }
                // Respuesta de una búsqueda ya superada (otra consulta, otro
                // filtro o una cancelación): se descarta sin tocar el estado.
                if (requestId != searchRequestId) return@launch
                _state.update {
                    it.copy(
                        search = YtMusicContent.Ready(rows),
                        searchNextPage = nextPage,
                        loadingMore = false,
                        endOfResults = nextPage == null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestId == searchRequestId) {
                    _state.update {
                        it.copy(
                            search = YtMusicContent.Error(errorMessage(e)),
                            searchNextPage = null,
                            loadingMore = false,
                            endOfResults = true,
                        )
                    }
                }
            }
        }
    }

    /**
     * Pide la página siguiente de la búsqueda vigente y la añade a los
     * resultados sin repetir claves ([YtMusicRow.stableKey]). Captura el
     * token actual sin incrementarlo: si mientras carga llega una búsqueda
     * nueva, un cambio de filtro o una cancelación, la respuesta se descarta.
     */
    fun loadMore() {
        val current = _state.value
        val continuation = current.searchNextPage ?: return
        if (current.loadingMore || current.endOfResults) return
        if (current.searchQuery.isBlank()) return
        if (current.search !is YtMusicContent.Ready) return
        val requestId = searchRequestId
        val filter = current.searchFilter
        // Loading de la siguiente página, fijado de forma síncrona: una
        // segunda llamada (p. ej. otro evento de scroll) ya no entra.
        _state.update { it.copy(loadingMore = true) }
        searchJob = viewModelScope.launch {
            try {
                val newRows: List<YtMusicRow>
                val nextPage: MusicSearchContinuation?
                if (filter == YtMusicSearchFilter.SONGS) {
                    val page = repository.searchSongsPage(continuation)
                    newRows = page.items.map { YtMusicRow.Song(it) }
                    nextPage = page.continuation
                } else {
                    val page = repository.searchCardsPage(continuation, filter)
                    newRows = page.items.map { YtMusicRow.Card(it) }
                    nextPage = page.continuation
                }
                if (requestId != searchRequestId) return@launch
                _state.update { state ->
                    val existing = (state.search as? YtMusicContent.Ready)?.rows.orEmpty()
                    val knownKeys = existing.map { it.stableKey }.toSet()
                    val fresh = newRows
                        .filter { it.stableKey !in knownKeys }
                        .distinctBy { it.stableKey }
                    state.copy(
                        search = YtMusicContent.Ready(existing + fresh),
                        searchNextPage = nextPage,
                        loadingMore = false,
                        endOfResults = nextPage == null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // No se sustituye la primera página por un error: solo se
                // detiene la paginación y se oculta el indicador de carga.
                if (requestId == searchRequestId) {
                    _state.update {
                        it.copy(
                            searchNextPage = null,
                            loadingMore = false,
                            endOfResults = true,
                        )
                    }
                }
            }
        }
    }

    /** Sugerencias del historial para [input]; con el campo vacío, todas. */
    fun searchSuggestions(input: String): List<String> =
        searchHistoryStore.suggestionsFor(input)

    /** Elimina una búsqueda reciente y refleja el cambio en [recentSearches]. */
    fun removeRecentSearch(query: String) {
        searchHistoryStore.remove(query)
        _recentSearches.value = searchHistoryStore.recent()
    }

    /** Borra todo el historial de búsqueda y lo refleja en [recentSearches]. */
    fun clearSearchHistory() {
        searchHistoryStore.clear()
        _recentSearches.value = emptyList()
    }

    /**
     * Resuelve un enlace pegado en el buscador: primero la canción y después la
     * tarjeta de la lista. Si un elemento falla pero el otro se resuelve, se
     * muestra solo el resuelto; si fallan todos, se relanza el primer error
     * para mapearlo como el resto de búsquedas.
     */
    private suspend fun resolveLinkRows(link: YouTubeQuery.Link): List<YtMusicRow> {
        val rows = mutableListOf<YtMusicRow>()
        var failure: Exception? = null
        link.videoId?.let { videoId ->
            try {
                rows += YtMusicRow.Song(repository.songByVideoId(videoId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }
        link.playlistId?.let { playlistId ->
            try {
                rows += YtMusicRow.Card(repository.playlistCardById(playlistId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }
        if (rows.isEmpty()) {
            throw failure ?: IllegalStateException("El enlace de YouTube no es válido")
        }
        return rows
    }

    fun cancelSearch() {
        // Token nuevo primero: cualquier respuesta en vuelo queda obsoleta.
        searchRequestId++
        searchJob?.cancel()
        searchJob = null
        repository.cancelSearchCalls()
        _state.update {
            it.copy(
                search = YtMusicContent.Idle,
                searchQuery = "",
                searchNextPage = null,
                loadingMore = false,
                endOfResults = false,
            )
        }
    }

    private fun observeDownloads() {
        val songDao = (getApplication() as MusiclyApp).database.songDao()
        val app = getApplication<Application>()
        viewModelScope.launch {
            combine(downloadRepository.downloads, songDao.observeAll()) { downloads, songs ->
                try {
                    buildLibraryRows(app, downloads, songs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList<YtMusicRow>()
                }
            }
                .flowOn(Dispatchers.IO)
                .collect { rows ->
                    _state.update { it.copy(library = YtMusicContent.Ready(rows)) }
                }
        }
    }

    /**
     * Combina las descargas de YouTube Music con la biblioteca local: una canción ya
     * descargada sigue visible aunque su fila de `downloads` desaparezca.
     */
    private fun buildLibraryRows(
        app: Application,
        downloads: List<DownloadItem>,
        songs: List<Song>,
    ): List<YtMusicRow> {
        val completed = downloads.filter {
            it.status == DownloadStatus.COMPLETED && !it.savedPath.isNullOrBlank()
        }
        val available = completed.filter { YouTubePlayback.savedExists(app, it.savedPath!!) }
        val localSongs = songs.filter { song ->
            val inMusiclyFolder = song.filePath?.let { path ->
                path.contains("/Musicly/") || File(path).parentFile?.name == "Musicly"
            } == true
            val isCloudUri = song.contentUri.startsWith(Song.CLOUD_URI_PREFIX) ||
                song.filePath?.startsWith(Song.CLOUD_URI_PREFIX) == true
            inMusiclyFolder && !song.isCloudOrigin && !isCloudUri
        }

        val songPaths = localSongs
            .flatMap { listOfNotNull(it.filePath, it.contentUri) }
            .toSet()

        val rows = mutableListOf<YtMusicDownloaded>()
        localSongs.forEach { song ->
            val item = completed.firstOrNull {
                it.savedPath == song.filePath || it.savedPath == song.contentUri
            }
            if (item != null) {
                val savedPath = item.savedPath!!
                rows += YtMusicDownloaded(
                    videoId = item.videoId,
                    title = item.title.ifBlank { song.title },
                    artist = item.uploader.ifBlank { song.artist },
                    durationSeconds = if (item.durationSeconds > 0) {
                        item.durationSeconds
                    } else {
                        song.durationMs / 1000
                    },
                    thumbnailUrl = item.thumbnailUrl,
                    filePath = if (YouTubePlayback.savedExists(app, savedPath)) {
                        savedPath
                    } else {
                        song.contentUri
                    },
                    contentUri = song.contentUri,
                    mediaId = song.mediaId,
                )
            } else {
                rows += YtMusicDownloaded(
                    videoId = "local-${song.mediaId}",
                    title = song.title,
                    artist = song.artist,
                    durationSeconds = song.durationMs / 1000,
                    thumbnailUrl = song.thumbnailUrl,
                    filePath = song.contentUri,
                    contentUri = song.contentUri,
                    mediaId = song.mediaId,
                )
            }
        }
        available.forEach { item ->
            val path = item.savedPath!!
            if (path in songPaths) return@forEach
            rows += YtMusicDownloaded(
                videoId = item.videoId,
                title = item.title,
                artist = item.uploader,
                durationSeconds = item.durationSeconds,
                thumbnailUrl = item.thumbnailUrl,
                filePath = path,
                contentUri = YouTubePlayback.savedUri(path).toString(),
            )
        }
        return rows
            .distinctBy { it.filePath }
            .sortedBy { it.title.lowercase() }
            .map { YtMusicRow.Downloaded(it) }
    }

    private fun buildRows(sections: List<YtMusicSection>): List<YtMusicRow> {
        val rows = mutableListOf<YtMusicRow>()
        sections.forEachIndexed { index, section ->
            rows += YtMusicRow.Header("h:$index:${section.title}", section.title)
            if (section.cards.isNotEmpty()) {
                rows += YtMusicRow.Carousel("c:$index", section.cards)
            }
            section.songs.forEach { rows += YtMusicRow.Song(it) }
        }
        return rows
    }

    private fun errorMessage(e: Exception): String {
        val app = getApplication<Application>()
        return when (e) {
            is ReCaptchaException -> app.getString(R.string.youtube_error_captcha)
            is ContentNotAvailableException -> app.getString(R.string.youtube_error_unavailable)
            is ExtractionException -> app.getString(
                R.string.youtube_error_extraction,
                e.message ?: e.javaClass.simpleName,
            )
            is IOException -> app.getString(R.string.ytmusic_error_network)
            else -> app.getString(
                R.string.ytmusic_error_load,
                e.message ?: e.javaClass.simpleName,
            )
        }
    }
}
