package com.alvaro.musicly.data.ytmusic

import com.alvaro.musicly.data.youtube.YouTubeRepository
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

    suspend fun searchSongs(query: String, videos: Boolean): List<YtMusicSong> {
        val filter = if (videos) YtMusicSearchFilter.VIDEOS else YtMusicSearchFilter.SONGS
        return youTube.searchMusicItems(query, filter.newPipeFilter)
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
