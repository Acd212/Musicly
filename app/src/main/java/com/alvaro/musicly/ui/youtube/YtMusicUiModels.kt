package com.alvaro.musicly.ui.youtube

import com.alvaro.musicly.data.ytmusic.YtMusicCard
import com.alvaro.musicly.data.ytmusic.YtMusicDownloaded
import com.alvaro.musicly.data.ytmusic.YtMusicSearchFilter
import com.alvaro.musicly.data.ytmusic.YtMusicSong

/** Filas que entiende la lista de YouTube Music (Inicio, Explorar y Biblioteca; la búsqueda se integra en Inicio). */
sealed interface YtMusicRow {
    data class Header(val key: String, val title: String) : YtMusicRow
    data class Carousel(val key: String, val cards: List<YtMusicCard>) : YtMusicRow
    data class Song(val song: YtMusicSong) : YtMusicRow
    data class Card(val card: YtMusicCard) : YtMusicRow
    data class Downloaded(val item: YtMusicDownloaded) : YtMusicRow
    data class DetailHeader(
        val title: String,
        val subtitle: String,
        val thumbnailUrl: String?,
        val playable: Boolean,
    ) : YtMusicRow
}

enum class YtMusicTab { HOME, EXPLORE, LIBRARY }

sealed interface YtMusicContent {
    data object Idle : YtMusicContent
    data object Loading : YtMusicContent
    data class Ready(val rows: List<YtMusicRow>) : YtMusicContent
    data class Error(val message: String) : YtMusicContent

    val isLoading: Boolean get() = this is Loading
}

data class YouTubeUiState(
    val tab: YtMusicTab = YtMusicTab.HOME,
    val home: YtMusicContent = YtMusicContent.Idle,
    val explore: YtMusicContent = YtMusicContent.Idle,
    val library: YtMusicContent = YtMusicContent.Loading,
    val search: YtMusicContent = YtMusicContent.Idle,
    val searchQuery: String = "",
    val searchFilter: YtMusicSearchFilter = YtMusicSearchFilter.SONGS,
)
