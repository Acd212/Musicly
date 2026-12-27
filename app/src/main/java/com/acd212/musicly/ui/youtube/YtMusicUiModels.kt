package com.acd212.musicly.ui.youtube

import com.acd212.musicly.data.youtube.MusicSearchContinuation
import com.acd212.musicly.data.ytmusic.YtMusicCard
import com.acd212.musicly.data.ytmusic.YtMusicDownloaded
import com.acd212.musicly.data.ytmusic.YtMusicSearchFilter
import com.acd212.musicly.data.ytmusic.YtMusicSong

/** Filas que entiende la lista de YouTube Music (Inicio, Explorar y Biblioteca; la búsqueda se integra en Inicio). */
sealed interface YtMusicRow {

    /**
     * Clave estable de la fila para DiffUtil y para deduplicar resultados
     * paginados. Es una propiedad calculada, no un parámetro del constructor:
     * no cambia las firmas existentes de las subclases. En [Header] y
     * [Carousel] es la `key` que ya traían; en el resto se deriva del ID del
     * elemento (vídeo, `browseId`, ruta del archivo descargado).
     */
    val stableKey: String

    data class Header(val key: String, val title: String) : YtMusicRow {
        override val stableKey: String get() = key
    }

    data class Carousel(val key: String, val cards: List<YtMusicCard>) : YtMusicRow {
        override val stableKey: String get() = key
    }

    data class Song(val song: YtMusicSong) : YtMusicRow {
        override val stableKey: String
            get() = "song:" + song.videoId.ifBlank { "${song.title}|${song.artists}" }
    }

    data class Card(val card: YtMusicCard) : YtMusicRow {
        override val stableKey: String
            get() = "card:${card.type}:" +
                card.browseId.ifBlank { "${card.title}|${card.subtitle}" }
    }

    data class Downloaded(val item: YtMusicDownloaded) : YtMusicRow {
        override val stableKey: String
            get() = "downloaded:" + item.filePath.ifBlank { item.videoId }
    }

    data class DetailHeader(
        val title: String,
        val subtitle: String,
        val thumbnailUrl: String?,
        val playable: Boolean,
    ) : YtMusicRow {
        override val stableKey: String
            get() = "detail:$title|${thumbnailUrl.orEmpty()}"
    }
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
    /**
     * Página siguiente de la búsqueda vigente, tal cual la devuelve el
     * extractor (opaca: solo se guarda en el estado y se devuelve al
     * repositorio). `null` si no hay más páginas o si los resultados no son
     * paginables (enlace pegado). Junto a [loadingMore] y [endOfResults]
     * gobierna la carga al hacer scroll.
     */
    val searchNextPage: MusicSearchContinuation? = null,
    val loadingMore: Boolean = false,
    val endOfResults: Boolean = false,
)
