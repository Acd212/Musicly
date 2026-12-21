package com.alvaro.musicly.data.youtube

import com.alvaro.musicly.data.network.SafeUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeService
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeTrendingMusicLinkHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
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
        withContext(Dispatchers.IO) {
            val queryHandler = service.searchQHFactory.fromQuery(query, listOf(filter), "")
            SearchInfo.getInfo(service, queryHandler).relatedItems
        }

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
