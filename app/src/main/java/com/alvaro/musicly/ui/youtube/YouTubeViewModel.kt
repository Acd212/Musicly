package com.alvaro.musicly.ui.youtube

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.R
import com.alvaro.musicly.data.download.DownloadItem
import com.alvaro.musicly.data.download.DownloadStatus
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.ytmusic.YtMusicDownloaded
import com.alvaro.musicly.data.ytmusic.YtMusicSearchFilter
import com.alvaro.musicly.data.ytmusic.YtMusicSection
import com.alvaro.musicly.data.ytmusic.YtMusicSong
import com.alvaro.musicly.data.youtube.YouTubeQuery
import com.alvaro.musicly.data.youtube.YouTubeUrl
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

    private val _state = MutableStateFlow(YouTubeUiState())
    val state: StateFlow<YouTubeUiState> = _state.asStateFlow()

    private var searchJob: Job? = null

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
        _state.update { it.copy(searchFilter = filter) }
        val query = _state.value.searchQuery
        if (query.isNotBlank()) search(query)
    }

    fun search(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isEmpty()) return
        // Un enlace de YouTube determina el tipo de resultado: no se aplica el filtro de chips.
        val parsed = YouTubeUrl.parse(query)
        searchJob?.cancel()
        val filter = _state.value.searchFilter
        searchJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    search = YtMusicContent.Loading,
                    searchQuery = query,
                    searchFilter = filter,
                )
            }
            try {
                val rows: List<YtMusicRow> = when (parsed) {
                    is YouTubeQuery.Text -> if (filter == YtMusicSearchFilter.SONGS) {
                        repository.searchSongs(query).map { YtMusicRow.Song(it) }
                    } else {
                        repository.searchCards(query, filter).map { YtMusicRow.Card(it) }
                    }

                    is YouTubeQuery.InvalidLink -> {
                        val message = getApplication<Application>()
                            .getString(R.string.youtube_error_invalid_link)
                        _state.update { it.copy(search = YtMusicContent.Error(message)) }
                        return@launch
                    }

                    is YouTubeQuery.Link -> resolveLinkRows(parsed)
                }
                _state.update { it.copy(search = YtMusicContent.Ready(rows)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(search = YtMusicContent.Error(errorMessage(e))) }
            }
        }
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
        searchJob?.cancel()
        searchJob = null
        _state.update {
            it.copy(search = YtMusicContent.Idle, searchQuery = "")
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
