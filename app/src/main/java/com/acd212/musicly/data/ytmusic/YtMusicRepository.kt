package com.acd212.musicly.data.ytmusic

import com.acd212.musicly.data.youtube.MusicSearchContinuation
import com.acd212.musicly.data.youtube.YouTubeRepository
import com.acd212.musicly.data.youtube.YouTubeUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * Acceso a YouTube Music: Inicio, Explorar y fichas de álbum/lista/artista por
 * la API anónima de YouTube Music, y búsqueda con el extractor de NewPipe.
 * La reproducción y las descargas siguen en [YouTubeRepository].
 */
class YtMusicRepository(
    private val client: YtMusicClient = YtMusicClient(),
    private val youTube: YouTubeRepository = YouTubeRepository(),
) {

    suspend fun home(): List<YtMusicSection> =
        withContext(Dispatchers.Default) {
            YtMusicParser.sections(client.browse(HOME_BROWSE_ID))
        }

    suspend fun explore(): List<YtMusicSection> =
        withContext(Dispatchers.Default) {
            YtMusicParser.sections(client.browse(EXPLORE_BROWSE_ID))
        }

    suspend fun detail(browseId: String, params: String? = null): YtMusicDetail =
        withContext(Dispatchers.Default) {
            val mixId = YouTubeUrl.mixIdFromBrowseId(browseId)
            if (mixId != null) {
                mixDetail(mixId)
            } else {
                YtMusicParser.detail(client.browse(browseId, params))
            }
        }

    /** Detalle de un Mix/Radio (`RD...`) por InnerTube `next`. */
    private suspend fun mixDetail(mixId: String): YtMusicDetail =
        YtMusicParser.mixDetail(
            client.next(mixId, YouTubeUrl.seedVideoIdFromMixId(mixId)),
        )

    suspend fun searchSongs(query: String): List<YtMusicSong> =
        searchSongsPage(query).items

    /** Primera página de canciones de [query], con su continuación si la hay. */
    suspend fun searchSongsPage(query: String): YtMusicSearchPage<YtMusicSong> {
        val page = youTube.searchMusicPage(query, YtMusicSearchFilter.SONGS.newPipeFilter)
        return YtMusicSearchPage(
            items = page.items.mapNotNull { item -> item.toYtMusicSongOrNull() },
            continuation = page.continuation,
        )
    }

    /** Siguiente página de una búsqueda de canciones iniciada con [searchSongsPage]. */
    suspend fun searchSongsPage(
        continuation: MusicSearchContinuation,
    ): YtMusicSearchPage<YtMusicSong> {
        val page = youTube.searchMusicPage(continuation)
        return YtMusicSearchPage(
            items = page.items.mapNotNull { item -> item.toYtMusicSongOrNull() },
            continuation = page.continuation,
        )
    }

    suspend fun searchCards(
        query: String,
        filter: YtMusicSearchFilter,
    ): List<YtMusicCard> = searchCardsPage(query, filter).items

    /**
     * Primera página de tarjetas (álbumes, listas o artistas) de [query] para
     * [filter], con su continuación si la hay. El filtro `SONGS` no produce
     * tarjetas: devuelve una página vacía sin tocar la red, como antes.
     */
    suspend fun searchCardsPage(
        query: String,
        filter: YtMusicSearchFilter,
    ): YtMusicSearchPage<YtMusicCard> {
        if (filter == YtMusicSearchFilter.SONGS) {
            return YtMusicSearchPage(items = emptyList(), continuation = null)
        }
        val page = youTube.searchMusicPage(query, filter.newPipeFilter)
        return YtMusicSearchPage(
            items = page.items.mapNotNull { item -> item.toYtMusicCardOrNull(filter) },
            continuation = page.continuation,
        )
    }

    /**
     * Siguiente página de una búsqueda de tarjetas. [filter] indica cómo se
     * mapea cada elemento crudo (lista o canal), igual que en [searchCardsPage].
     */
    suspend fun searchCardsPage(
        continuation: MusicSearchContinuation,
        filter: YtMusicSearchFilter,
    ): YtMusicSearchPage<YtMusicCard> {
        if (filter == YtMusicSearchFilter.SONGS) {
            return YtMusicSearchPage(items = emptyList(), continuation = null)
        }
        val page = youTube.searchMusicPage(continuation)
        return YtMusicSearchPage(
            items = page.items.mapNotNull { item -> item.toYtMusicCardOrNull(filter) },
            continuation = page.continuation,
        )
    }

    /** Cancela la petición HTTP de búsqueda en curso, si la hay. */
    fun cancelSearchCalls() = youTube.cancelCurrentSearch()

    private fun InfoItem.toYtMusicSongOrNull(): YtMusicSong? {
        val stream = this as? StreamInfoItem ?: return null
        val video = youTube.run { stream.toYouTubeVideo() } ?: return null
        return YtMusicSong(
            videoId = video.videoId,
            title = video.title,
            artists = video.uploader,
            album = null,
            durationSeconds = video.durationSeconds,
            thumbnailUrl = video.thumbnailUrl,
        )
    }

    private fun InfoItem.toYtMusicCardOrNull(filter: YtMusicSearchFilter): YtMusicCard? =
        when (filter) {
            YtMusicSearchFilter.ALBUMS,
            YtMusicSearchFilter.PLAYLISTS,
            -> {
                val playlist = this as? PlaylistInfoItem ?: return null
                val playlistId = playlist.url
                    ?.substringAfter("list=", "")
                    ?.substringBefore("&")
                    ?.takeIf { it.isNotBlank() }
                    ?: return null
                YtMusicCard(
                    browseId = "VL$playlistId",
                    title = playlist.name.orEmpty().ifBlank { playlistId },
                    subtitle = playlist.uploaderName.orEmpty(),
                    thumbnailUrl = playlist.thumbnails.bestUrl(),
                    type = if (filter == YtMusicSearchFilter.ALBUMS) {
                        YtMusicCardType.ALBUM
                    } else {
                        YtMusicCardType.PLAYLIST
                    },
                )
            }

            YtMusicSearchFilter.ARTISTS -> {
                val channel = this as? ChannelInfoItem ?: return null
                val channelId = CHANNEL_ID_REGEX.find(channel.url.orEmpty())
                    ?.groupValues?.getOrNull(1)
                    ?: return null
                YtMusicCard(
                    browseId = channelId,
                    title = channel.name.orEmpty().ifBlank { channelId },
                    subtitle = channel.description?.trim().orEmpty(),
                    thumbnailUrl = channel.thumbnails.bestUrl(),
                    type = YtMusicCardType.ARTIST,
                )
            }

            else -> null
        }

    /** Canción de un vídeo resuelto desde su ID (o un enlace `watch`/`youtu.be`…). */
    suspend fun songByVideoId(videoId: String): YtMusicSong {
        val video = youTube.resolveVideo(videoId)
        return YtMusicSong(
            videoId = video.videoId,
            title = video.title,
            artists = video.uploader,
            album = null,
            durationSeconds = video.durationSeconds,
            thumbnailUrl = video.thumbnailUrl,
        )
    }

    /**
     * Tarjeta de lista/Mix de un enlace `list=…`: el [YtMusicCard.browseId]
     * es `VL<id>`, igual que en el resto de tarjetas de listas.
     *
     * Los Mix/Radio (`RD...`) no funcionan con NewPipe: se resuelven con el
     * detalle por InnerTube `next` y, si no trae título, se usa «Mix». El
     * resto de listas conserva la resolución con NewPipe y el respaldo
     * `browse`.
     */
    suspend fun playlistCardById(playlistId: String): YtMusicCard {
        val normalizedId = playlistId.trim().removePrefix("VL")
        require(YouTubeUrl.isValidPlaylistId(normalizedId)) {
            "Identificador de lista no válido"
        }
        if (YouTubeUrl.isMixPlaylistId(normalizedId)) {
            val detalle = withContext(Dispatchers.Default) { mixDetail(normalizedId) }
            val subtitle = detalle.subtitle.ifBlank {
                detalle.songs.firstOrNull()?.artists
                    ?.substringBefore(" • ")
                    ?.takeIf { it.isNotBlank() }
                    ?: MIX_DEFAULT_SUBTITLE
            }
            return YtMusicCard(
                browseId = "VL$normalizedId",
                title = detalle.title.ifBlank { MIX_DEFAULT_TITLE },
                subtitle = subtitle,
                thumbnailUrl = detalle.thumbnailUrl,
                type = YtMusicCardType.PLAYLIST,
            )
        }
        try {
            val playlist = youTube.resolvePlaylist(normalizedId)
            return YtMusicCard(
                browseId = "VL${playlist.playlistId}",
                title = playlist.title.ifBlank { normalizedId },
                subtitle = playlist.uploader,
                thumbnailUrl = playlist.thumbnailUrl,
                type = YtMusicCardType.PLAYLIST,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Respaldo: ficha de la lista por InnerTube (`VL<id>`); si tampoco
            // trae título, se relanza el error original de NewPipe.
            val detalle = detail("VL$normalizedId")
            if (detalle.title.isBlank()) throw e
            return YtMusicCard(
                browseId = "VL$normalizedId",
                title = detalle.title,
                subtitle = detalle.subtitle,
                thumbnailUrl = detalle.thumbnailUrl,
                type = YtMusicCardType.PLAYLIST,
            )
        }
    }

    private fun List<Image>?.bestUrl(): String? {
        if (this.isNullOrEmpty()) return null
        val preferred = when {
            any { it.estimatedResolutionLevel == Image.ResolutionLevel.HIGH } ->
                Image.ResolutionLevel.HIGH
            any { it.estimatedResolutionLevel == Image.ResolutionLevel.MEDIUM } ->
                Image.ResolutionLevel.MEDIUM
            any { it.estimatedResolutionLevel == Image.ResolutionLevel.LOW } ->
                Image.ResolutionLevel.LOW
            else -> null
        }
        return firstOrNull { it.estimatedResolutionLevel == preferred }?.url
            ?: lastOrNull()?.url
    }

    private companion object {
        const val HOME_BROWSE_ID = "FEmusic_home"
        const val EXPLORE_BROWSE_ID = "FEmusic_explore"
        const val MIX_DEFAULT_TITLE = "Mix"
        const val MIX_DEFAULT_SUBTITLE = "Mix de YouTube"
        val CHANNEL_ID_REGEX = Regex("/channel/([A-Za-z0-9_-]+)")
    }
}
