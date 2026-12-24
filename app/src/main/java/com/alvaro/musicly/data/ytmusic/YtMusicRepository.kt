package com.alvaro.musicly.data.ytmusic

import com.alvaro.musicly.data.youtube.YouTubeRepository
import com.alvaro.musicly.data.youtube.YouTubeUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Image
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
            YtMusicParser.detail(client.browse(browseId, params))
        }

    suspend fun searchSongs(query: String): List<YtMusicSong> {
        return youTube.searchMusicItems(query, YtMusicSearchFilter.SONGS.newPipeFilter)
            .mapNotNull { item ->
                val stream = item as? StreamInfoItem ?: return@mapNotNull null
                youTube.run { stream.toYouTubeVideo() }?.let { video ->
                    YtMusicSong(
                        videoId = video.videoId,
                        title = video.title,
                        artists = video.uploader,
                        album = null,
                        durationSeconds = video.durationSeconds,
                        thumbnailUrl = video.thumbnailUrl,
                    )
                }
            }
    }

    suspend fun searchCards(
        query: String,
        filter: YtMusicSearchFilter,
    ): List<YtMusicCard> = when (filter) {
        YtMusicSearchFilter.ALBUMS,
        YtMusicSearchFilter.PLAYLISTS,
        -> youTube.searchMusicItems(query, filter.newPipeFilter).mapNotNull { item ->
            val playlist = item as? PlaylistInfoItem ?: return@mapNotNull null
            val playlistId = playlist.url
                ?.substringAfter("list=", "")
                ?.substringBefore("&")
                ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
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

        YtMusicSearchFilter.ARTISTS -> youTube.searchMusicItems(
            query,
            filter.newPipeFilter,
        ).mapNotNull { item ->
            val channel = item as? ChannelInfoItem ?: return@mapNotNull null
            val channelId = CHANNEL_ID_REGEX.find(channel.url.orEmpty())
                ?.groupValues?.getOrNull(1)
                ?: return@mapNotNull null
            YtMusicCard(
                browseId = channelId,
                title = channel.name.orEmpty().ifBlank { channelId },
                subtitle = channel.description?.trim().orEmpty(),
                thumbnailUrl = channel.thumbnails.bestUrl(),
                type = YtMusicCardType.ARTIST,
            )
        }

        else -> emptyList()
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
     * Tarjeta de lista de un enlace `playlist?list=…`: el [YtMusicCard.browseId]
     * es `VL<id>`, igual que en el resto de tarjetas de listas. Los metadatos se
     * resuelven con NewPipe y, si eso falla, con el detalle de InnerTube.
     */
    suspend fun playlistCardById(playlistId: String): YtMusicCard {
        val normalizedId = playlistId.trim().removePrefix("VL")
        require(YouTubeUrl.isValidPlaylistId(normalizedId)) {
            "Identificador de lista no válido"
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
        val CHANNEL_ID_REGEX = Regex("/channel/([A-Za-z0-9_-]+)")
    }
}
