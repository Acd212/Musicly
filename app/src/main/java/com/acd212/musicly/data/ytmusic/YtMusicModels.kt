package com.acd212.musicly.data.ytmusic

import com.acd212.musicly.data.youtube.MusicSearchContinuation
import com.acd212.musicly.data.youtube.YouTubeVideo

/**
 * Una página de resultados del buscador y su continuación opaca, si el
 * extractor ofrece más páginas. La continuación solo se guarda y se devuelve
 * al repositorio para pedir la página siguiente; no se interpreta.
 */
data class YtMusicSearchPage<T>(
    val items: List<T>,
    val continuation: MusicSearchContinuation?,
)

/** Filtros del buscador de YouTube Music (se corresponden con los de NewPipe). */
enum class YtMusicSearchFilter(val newPipeFilter: String) {
    SONGS("music_songs"),
    ALBUMS("music_albums"),
    PLAYLISTS("music_playlists"),
    ARTISTS("music_artists"),
}

/** Tipo de tarjeta navegable de YouTube Music. */
enum class YtMusicCardType { ALBUM, PLAYLIST, ARTIST }

/** Canción de YouTube Music lista para reproducir, encolar o descargar. */
data class YtMusicSong(
    val videoId: String,
    val title: String,
    val artists: String,
    val album: String?,
    val durationSeconds: Long,
    val thumbnailUrl: String?,
) {
    fun toYouTubeVideo(): YouTubeVideo = YouTubeVideo(
        videoId = videoId,
        url = "https://www.youtube.com/watch?v=$videoId",
        title = title,
        uploader = artists,
        durationSeconds = durationSeconds,
        thumbnailUrl = thumbnailUrl,
    )
}

/** Tarjeta de álbum, lista o artista; [browseId] y [params] abren su detalle. */
data class YtMusicCard(
    val browseId: String,
    val params: String? = null,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val type: YtMusicCardType,
)

/** Estantería de Inicio/Explorar: carrusel de tarjetas y/o fila de canciones. */
data class YtMusicSection(
    val title: String,
    val cards: List<YtMusicCard> = emptyList(),
    val songs: List<YtMusicSong> = emptyList(),
)

/** Página de detalle (álbum, lista o artista). */
data class YtMusicDetail(
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val songs: List<YtMusicSong>,
    val sections: List<YtMusicSection> = emptyList(),
    /** Artista principal de la ficha (strapline), usado si una pista no lo trae. */
    val artist: String? = null,
)

/** Canción descargada desde YouTube Music y disponible en disco. */
data class YtMusicDownloaded(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationSeconds: Long,
    val thumbnailUrl: String?,
    val filePath: String,
    val contentUri: String? = null,
    val mediaId: Long? = null,
)
