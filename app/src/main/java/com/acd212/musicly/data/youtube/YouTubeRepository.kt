package com.acd212.musicly.data.youtube

import com.acd212.musicly.data.network.SafeUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeService
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeTrendingMusicLinkHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * Búsqueda en YouTube y resolución del stream de audio con NewPipe Extractor.
 * Todas las llamadas de red se hacen fuera del hilo principal.
 */
class YouTubeRepository(
    private val downloader: NewPipeDownloader = NewPipeDownloader(),
) {

    private val service: YoutubeService = ServiceList.YouTube

    init {
        NewPipe.init(downloader, Localization("es", "ES"))
    }

    suspend fun search(query: String): List<YouTubeVideo> = withContext(Dispatchers.IO) {
        val queryHandler = service.searchQHFactory.fromQuery(
            query,
            listOf(YoutubeSearchQueryHandlerFactory.VIDEOS),
            "",
        )
        val info = SearchInfo.getInfo(service, queryHandler)
        info.relatedItems.mapNotNull { item -> (item as? StreamInfoItem)?.toYouTubeVideo() }
    }

    /**
     * Resultados del buscador de YouTube Music para un filtro musical
     * (`music_songs`, `music_albums`, `music_artists`...). Se devuelven tal cual
     * para que el llamador los adapte a su modelo.
     */
    suspend fun searchMusicItems(query: String, filter: String): List<InfoItem> =
        searchMusicPage(query, filter).items

    /**
     * Primera página de una búsqueda musical, con la continuación opaca para
     * pedir la siguiente con [searchMusicPage] si el extractor la ofrece.
     */
    suspend fun searchMusicPage(query: String, filter: String): MusicSearchPage =
        withContext(Dispatchers.IO) {
            val queryHandler = service.searchQHFactory.fromQuery(query, listOf(filter), "")
            val info = downloader.withinSearchCall {
                SearchInfo.getInfo(service, queryHandler)
            }
            MusicSearchPage(
                items = info.relatedItems,
                continuation = info.nextPage?.let { page ->
                    MusicSearchContinuation(page = page, linkHandler = queryHandler)
                },
            )
        }

    /** Siguiente página de una búsqueda iniciada con [searchMusicPage]. */
    suspend fun searchMusicPage(continuation: MusicSearchContinuation): MusicSearchPage =
        withContext(Dispatchers.IO) {
            val page = downloader.withinSearchCall {
                SearchInfo.getMoreItems(service, continuation.linkHandler, continuation.page)
            }
            MusicSearchPage(
                items = page.items.orEmpty(),
                continuation = page.nextPage?.let { nextPage ->
                    MusicSearchContinuation(
                        page = nextPage,
                        linkHandler = continuation.linkHandler,
                    )
                },
            )
        }

    /**
     * Cancela la petición HTTP de búsqueda en curso, si la hay. Solo afecta a
     * las llamadas marcadas como de búsqueda en [NewPipeDownloader]; el
     * llamador debe descartar además la respuesta obsoleta con su propio token.
     */
    fun cancelCurrentSearch() = downloader.cancelCurrentSearchCalls()

    /** Tendencias musicales (charts de YouTube) usadas como respaldo de Inicio. */
    suspend fun trendingMusic(): List<YouTubeVideo> = withContext(Dispatchers.IO) {
        val kiosk = service.kioskList.getExtractorById(
            YoutubeTrendingMusicLinkHandlerFactory.KIOSK_ID,
            null,
        )
        kiosk.fetchPage()
        kiosk.initialPage.items.mapNotNull { (it as? StreamInfoItem)?.toYouTubeVideo() }
    }

    /**
     * Metadatos de un vídeo a partir de su ID de 11 caracteres o de un enlace de
     * YouTube (`watch`, `youtu.be`, `shorts`…), resueltos con [StreamInfo].
     * Lanza la excepción de NewPipe que corresponda si el vídeo no está disponible.
     */
    suspend fun resolveVideo(videoIdOrUrl: String): YouTubeVideo =
        withContext(Dispatchers.IO) {
            val videoId = videoIdFrom(videoIdOrUrl)
                ?: throw IllegalArgumentException("Identificador de vídeo no válido")
            val url = "https://www.youtube.com/watch?v=$videoId"
            val info = StreamInfo.getInfo(service, url)
            YouTubeVideo(
                videoId = info.id?.takeIf { it.isNotBlank() } ?: videoId,
                url = info.url?.takeIf { it.isNotBlank() } ?: url,
                title = info.name.orEmpty().ifBlank { videoId },
                uploader = info.uploaderName.orEmpty(),
                durationSeconds = info.duration.coerceAtLeast(0),
                thumbnailUrl = info.thumbnails.bestThumbnailUrl()
                    ?: "https://i.ytimg.com/vi/$videoId/mqdefault.jpg",
            )
        }

    /**
     * Metadatos de una lista a partir de su ID o de un enlace `playlist?list=…`
     * (se admite también el `browseId` de YouTube Music, `VL<id>`), resueltos
     * con [PlaylistInfo]. Lanza la excepción de NewPipe que corresponda si la
     * lista no está disponible.
     */
    suspend fun resolvePlaylist(playlistIdOrUrl: String): YouTubePlaylist =
        withContext(Dispatchers.IO) {
            val playlistId = playlistIdFrom(playlistIdOrUrl)
                ?: throw IllegalArgumentException("Identificador de lista no válido")
            val url = "https://www.youtube.com/playlist?list=$playlistId"
            val info = PlaylistInfo.getInfo(service, url)
            YouTubePlaylist(
                playlistId = playlistId,
                url = info.url?.takeIf { it.isNotBlank() } ?: url,
                title = info.name.orEmpty().ifBlank { playlistId },
                uploader = info.uploaderName.orEmpty(),
                thumbnailUrl = info.thumbnails.bestThumbnailUrl(),
            )
        }

    /** Extrae el ID de vídeo de un enlace, o lo acepta tal cual si ya es un ID válido. */
    private fun videoIdFrom(videoIdOrUrl: String): String? {
        val value = videoIdOrUrl.trim()
        (YouTubeUrl.parse(value) as? YouTubeQuery.Link)?.videoId?.let { return it }
        return value.takeIf { YouTubeUrl.isValidVideoId(it) }
    }

    /** Extrae el ID de lista de un enlace o de un `VL<id>`, o lo acepta tal cual si es válido. */
    private fun playlistIdFrom(playlistIdOrUrl: String): String? {
        val value = playlistIdOrUrl.trim()
        (YouTubeUrl.parse(value) as? YouTubeQuery.Link)?.playlistId?.let { return it }
        return value.removePrefix("VL").takeIf { YouTubeUrl.isValidPlaylistId(it) }
    }

    /**
     * Devuelve el mejor stream de audio disponible: pista original, preferencia por
     * M4A/AAC (decodificación por hardware habitual) y mayor bitrate.
     */
    suspend fun resolveAudio(video: YouTubeVideo): YouTubeAudio =
        resolve(video, m4aOnly = false)

    /** Solo un stream M4A/AAC, para reintentar una conversión que falló; null si no hay. */
    suspend fun resolveM4aAudio(video: YouTubeVideo): YouTubeAudio? =
        runCatching { resolve(video, m4aOnly = true) }.getOrNull()

    private suspend fun resolve(video: YouTubeVideo, m4aOnly: Boolean): YouTubeAudio =
        withContext(Dispatchers.IO) {
            val extractor = service.getStreamExtractor(video.url) as YoutubeStreamExtractor
            extractor.fetchPage()

            val candidates = extractor.audioStreams
                .asSequence()
                .filter { it.isUrl }
                .filter { !m4aOnly || it.format == MediaFormat.M4A }
            val stream = candidates
                .sortedWith(
                    compareBy<AudioStream> { audioTrackRank(it) }
                        .thenBy { formatRank(it.format) }
                        .thenByDescending { it.averageBitrate },
                )
                .firstOrNull()
                ?: throw IllegalStateException("No hay ningún stream de audio disponible")

            // Solo HTTPS público: nunca hosts locales ni HTTP en claro.
            val audioUrl = SafeUrls.requireSafe(stream.content).toString()
            YouTubeAudio(
                url = audioUrl,
                mimeType = stream.format?.mimeType ?: "audio/mp4",
                bitrateKbps = stream.averageBitrate / 1000,
            )
        }

    private fun audioTrackRank(stream: AudioStream): Int = when (stream.audioTrackType) {
        AudioTrackType.DUBBED, AudioTrackType.DESCRIPTIVE -> 1
        else -> 0
    }

    private fun formatRank(format: MediaFormat?): Int = when (format) {
        MediaFormat.M4A -> 0
        MediaFormat.WEBMA_OPUS, MediaFormat.OPUS -> 1
        else -> 2
    }

    internal fun StreamInfoItem.toYouTubeVideo(): YouTubeVideo? {
        val videoUrl = url ?: return null
        val videoId = runCatching { service.streamLHFactory.getId(videoUrl) }.getOrNull()
            ?: return null
        return YouTubeVideo(
            videoId = videoId,
            url = videoUrl,
            title = name.orEmpty().ifBlank { videoId },
            uploader = uploaderName.orEmpty(),
            durationSeconds = duration.coerceAtLeast(0),
            thumbnailUrl = thumbnails.bestThumbnailUrl()
                ?: "https://i.ytimg.com/vi/$videoId/mqdefault.jpg",
        )
    }

    private fun List<Image>.bestThumbnailUrl(): String? {
        if (isEmpty()) return null
        val preferred = when {
            any { it.estimatedResolutionLevel == Image.ResolutionLevel.MEDIUM } ->
                Image.ResolutionLevel.MEDIUM
            any { it.estimatedResolutionLevel == Image.ResolutionLevel.LOW } ->
                Image.ResolutionLevel.LOW
            else -> Image.ResolutionLevel.HIGH
        }
        return firstOrNull { it.estimatedResolutionLevel == preferred }?.url
            ?: first().url
    }
}

/**
 * Continuación opaca de una búsqueda paginada: encapsula la [Page] siguiente
 * del extractor y el [SearchQueryHandler] de la consulta original, que son los dos
 * datos que necesita `SearchInfo.getMoreItems`. Los llamadores solo la guardan
 * y la devuelven a [YouTubeRepository.searchMusicPage]; no la interpretan.
 */
class MusicSearchContinuation internal constructor(
    val page: Page,
    val linkHandler: SearchQueryHandler,
)

/** Una página de resultados de búsqueda y su continuación, si existe. */
data class MusicSearchPage(
    val items: List<InfoItem>,
    val continuation: MusicSearchContinuation?,
)
