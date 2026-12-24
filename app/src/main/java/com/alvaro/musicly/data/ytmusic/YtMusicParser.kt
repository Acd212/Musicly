package com.alvaro.musicly.data.ytmusic

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Interpreta las respuestas de YouTube Music de forma tolerante: si una
 * estantería o un elemento cambia de formato se ignora y el resto se conserva.
 */
internal object YtMusicParser {

    private val DURATION_REGEX = Regex("^\\d{1,3}:\\d{2}(:\\d{2})?$")
    private val VIEW_COUNT_REGEX = Regex(
        "reproducciones|visualizaciones|vistas|me gusta|likes",
        RegexOption.IGNORE_CASE,
    )
    private val SECTION_KEYS = setOf(
        "musicCarouselShelfRenderer",
        "musicShelfRenderer",
        "musicGridShelfRenderer",
    )
    private val HEADER_KEYS = listOf(
        "musicResponsiveHeaderRenderer",
        "musicImmersiveHeaderRenderer",
        "musicDetailHeaderRenderer",
    )
    private val MIX_HEADER_KEYS = listOf(
        "musicPlaylistHeaderRenderer",
        "musicResponsiveHeaderRenderer",
        "musicDetailHeaderRenderer",
    )

    // ---------------------------------------------------------------- secciones

    fun sections(root: JsonObject): List<YtMusicSection> {
        val out = mutableListOf<YtMusicSection>()
        collectSections(root, out, includeShelves = true)
        return out
    }

    private fun collectSections(
        element: JsonElement,
        out: MutableList<YtMusicSection>,
        includeShelves: Boolean,
    ) {
        when (element) {
            is JsonObject -> {
                (element["musicCarouselShelfRenderer"] as? JsonObject)?.let { shelf ->
                    parseCarousel(shelf)?.let(out::add)
                }
                (element["musicShelfRenderer"] as? JsonObject)?.let { shelf ->
                    if (includeShelves) parseShelf(shelf)?.let(out::add)
                }
                for ((key, value) in element) {
                    if (key in SECTION_KEYS) continue
                    if (value is JsonObject || value is JsonArray) {
                        collectSections(value, out, includeShelves)
                    }
                }
            }
            is JsonArray -> element.forEach { collectSections(it, out, includeShelves) }
            else -> Unit
        }
    }

    private fun parseCarousel(renderer: JsonObject): YtMusicSection? {
        val header = (renderer["header"] as? JsonObject)
            ?.get("musicCarouselShelfBasicHeaderRenderer") as? JsonObject
        val title = textOf(header?.get("title")).trim()
        val cards = mutableListOf<YtMusicCard>()
        val songs = mutableListOf<YtMusicSong>()
        (renderer["contents"] as? JsonArray)?.forEach { item ->
            val obj = item as? JsonObject ?: return@forEach
            (obj["musicTwoRowItemRenderer"] as? JsonObject)?.let { card ->
                parseCard(card)?.let(cards::add)
            }
            (obj["musicResponsiveListItemRenderer"] as? JsonObject)?.let { song ->
                parseSong(song)?.let(songs::add)
            }
        }
        if (title.isEmpty() || (cards.isEmpty() && songs.isEmpty())) return null
        return YtMusicSection(title = title, cards = cards, songs = songs)
    }

    private fun parseShelf(renderer: JsonObject): YtMusicSection? {
        val title = textOf(renderer["title"]).trim().ifEmpty {
            val header = (renderer["header"] as? JsonObject)
                ?.get("musicShelfBasicHeaderRenderer") as? JsonObject
            textOf(header?.get("title")).trim()
        }
        if (title.isEmpty()) return null
        val songs = mutableListOf<YtMusicSong>()
        (renderer["contents"] as? JsonArray)?.forEach { item ->
            val obj = item as? JsonObject ?: return@forEach
            (obj["musicResponsiveListItemRenderer"] as? JsonObject)?.let { song ->
                parseSong(song)?.let(songs::add)
            }
        }
        if (songs.isEmpty()) return null
        return YtMusicSection(title = title, songs = songs)
    }

    // ------------------------------------------------------------------- canciones

    private fun parseSong(renderer: JsonObject): YtMusicSong? {
        val videoId = findVideoId(renderer) ?: return null
        val columns = mutableListOf<String>()
        (renderer["flexColumns"] as? JsonArray)?.forEach { column ->
            val rendererColumn = (column as? JsonObject)
                ?.get("musicResponsiveListItemFlexColumnRenderer") as? JsonObject
            columns += textOf(rendererColumn?.get("text")).trim()
        }
        val title = columns.firstOrNull().orEmpty().ifEmpty {
            textOf(renderer["title"]).trim()
        }
        if (title.isEmpty()) return null

        val parts = columns.drop(1)
            .flatMap { it.split(" • ", " · ") }
            .map { it.trim() }
            .filter { it.isNotEmpty() && !VIEW_COUNT_REGEX.containsMatchIn(it) }
        val durationPart = parts.lastOrNull { DURATION_REGEX.matches(it) }
        val duration = durationPart?.let(::parseDurationSeconds) ?: 0L
        val meta = parts.filter { it != durationPart }
        val artists = meta.firstOrNull().orEmpty()
        val album = meta.drop(1).firstOrNull { it.toIntOrNull() == null }

        return YtMusicSong(
            videoId = videoId,
            title = title,
            artists = artists,
            album = album,
            durationSeconds = duration,
            thumbnailUrl = thumbnailUrl(renderer),
        )
    }

    // ---------------------------------------------------------------------- mixes

    /**
     * Detalle de una lista Mix/Radio (`RD...`) desde la respuesta de `next`.
     *
     * Recorre de forma tolerante el JSON buscando `playlistPanelRenderer` y
     * convierte cada `playlistPanelVideoRenderer` en una canción. Si no hay
     * título de cabecera, se devuelve vacío para que el repositorio decida.
     */
    fun mixDetail(root: JsonObject): YtMusicDetail {
        val header = findFirstRenderer(root, MIX_HEADER_KEYS)
        val title = mixTitle(root, header)
        val subtitle = textOf(header?.get("subtitle")).trim()

        val songs = mutableListOf<YtMusicSong>()
        collectPlaylistPanelSongs(root, songs)

        val uniqueSongs = songs.distinctBy { it.videoId }
        return YtMusicDetail(
            title = title,
            subtitle = subtitle,
            thumbnailUrl = header?.let(::thumbnailUrl) ?: uniqueSongs.firstOrNull()?.thumbnailUrl,
            songs = uniqueSongs,
        )
    }

    /** Título del mix: cabecera de cola/lista y, si falta, `title` del panel. */
    private fun mixTitle(root: JsonObject, header: JsonObject?): String {
        textOf(header?.get("title")).trim().takeIf { it.isNotEmpty() }?.let { return it }
        val panel = findFirstRenderer(root, listOf("playlistPanelRenderer"))
        val panelTitle = panel?.get("title")
        // El título del panel puede venir como objeto ({runs/simpleText}) o como texto plano.
        (panelTitle as? JsonPrimitive)?.contentOrNull?.let { return it.trim() }
        return textOf(panelTitle).trim()
    }

    private fun collectPlaylistPanelSongs(element: JsonElement, out: MutableList<YtMusicSong>) {
        when (element) {
            is JsonObject -> {
                (element["playlistPanelRenderer"] as? JsonObject)?.let { panel ->
                    (panel["contents"] as? JsonArray)?.forEach { item ->
                        val renderer = (item as? JsonObject)
                            ?.get("playlistPanelVideoRenderer") as? JsonObject
                            ?: return@forEach
                        parsePanelVideo(renderer)?.let(out::add)
                    }
                }
                for ((key, value) in element) {
                    if (key == "playlistPanelRenderer") continue
                    if (value is JsonObject || value is JsonArray) {
                        collectPlaylistPanelSongs(value, out)
                    }
                }
            }
            is JsonArray -> element.forEach { collectPlaylistPanelSongs(it, out) }
            else -> Unit
        }
    }

    private fun parsePanelVideo(renderer: JsonObject): YtMusicSong? {
        val videoId = (renderer["videoId"] as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: findVideoId(renderer)
            ?: return null
        val title = textOf(renderer["title"]).trim()
        if (title.isEmpty()) return null

        val artists = textOf(renderer["longBylineText"]).trim().ifEmpty {
            textOf(renderer["shortBylineText"]).trim()
        }
        val durationText = textOf(renderer["lengthText"]).trim()
        val duration = if (DURATION_REGEX.matches(durationText)) {
            parseDurationSeconds(durationText)
        } else {
            0L
        }

        return YtMusicSong(
            videoId = videoId,
            title = title,
            artists = artists,
            album = null,
            durationSeconds = duration,
            thumbnailUrl = thumbnailUrl(renderer),
        )
    }

    // ------------------------------------------------------------------- tarjetas

    private fun parseCard(renderer: JsonObject): YtMusicCard? {
        val title = textOf(renderer["title"]).trim()
        if (title.isEmpty()) return null

        val navigation = renderer["navigationEndpoint"] as? JsonObject
        val endpoint = navigation?.get("browseEndpoint") as? JsonObject
            ?: (renderer["title"] as? JsonObject)
                ?.let { t -> (t["runs"] as? JsonArray)?.firstOrNull() as? JsonObject }
                ?.let { run -> (run["navigationEndpoint"] as? JsonObject)?.get("browseEndpoint") as? JsonObject }
            ?: return null
        val browseId = (endpoint["browseId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return null
        val params = (endpoint["params"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val pageType = (endpoint["browseEndpointContextSupportedConfigs"] as? JsonObject)
            ?.get("browseEndpointContextMusicConfig")?.let { it as? JsonObject }
            ?.let { (it["pageType"] as? JsonPrimitive)?.contentOrNull }

        val type = when {
            pageType?.contains("ARTIST") == true || browseId.startsWith("UC") ->
                YtMusicCardType.ARTIST
            pageType?.contains("ALBUM") == true || browseId.startsWith("MPRE") ->
                YtMusicCardType.ALBUM
            else -> YtMusicCardType.PLAYLIST
        }

        return YtMusicCard(
            browseId = browseId,
            params = params,
            title = title,
            subtitle = textOf(renderer["subtitle"]).trim(),
            thumbnailUrl = thumbnailUrl(renderer),
            type = type,
        )
    }

    // --------------------------------------------------------------------- detalle

    fun detail(root: JsonObject): YtMusicDetail {
        val header = findFirstRenderer(root, HEADER_KEYS)
        val title = textOf(header?.get("title")).trim()
        val strapline = textOf(header?.get("straplineTextOne")).trim()
        val subtitle = listOf(
            strapline,
            textOf(header?.get("subtitle")).trim(),
        ).filter { it.isNotEmpty() }.distinct().joinToString(" • ")

        val songs = mutableListOf<YtMusicSong>()
        collectShelfSongs(root, songs)

        val sections = mutableListOf<YtMusicSection>()
        collectSections(root, sections, includeShelves = false)
        val filteredSections = sections.filter { it.cards.isNotEmpty() }

        return YtMusicDetail(
            title = title,
            subtitle = subtitle,
            thumbnailUrl = header?.let(::thumbnailUrl),
            songs = songs.distinctBy { it.videoId },
            sections = filteredSections,
            artist = strapline.takeIf { it.isNotEmpty() },
        )
    }

    private fun collectShelfSongs(element: JsonElement, out: MutableList<YtMusicSong>) {
        when (element) {
            is JsonObject -> {
                for (key in listOf("musicShelfRenderer", "musicPlaylistShelfRenderer")) {
                    val shelf = element[key] as? JsonObject ?: continue
                    (shelf["contents"] as? JsonArray)?.forEach { item ->
                        val renderer = (item as? JsonObject)
                            ?.get("musicResponsiveListItemRenderer") as? JsonObject
                        ?: return@forEach
                        parseSong(renderer)?.let(out::add)
                    }
                }
                for ((key, value) in element) {
                    if (key == "musicShelfRenderer" || key == "musicPlaylistShelfRenderer") continue
                    if (value is JsonObject || value is JsonArray) collectShelfSongs(value, out)
                }
            }
            is JsonArray -> element.forEach { collectShelfSongs(it, out) }
            else -> Unit
        }
    }

    private fun findFirstRenderer(element: JsonElement, keys: List<String>): JsonObject? {
        when (element) {
            is JsonObject -> {
                for (key in keys) {
                    (element[key] as? JsonObject)?.let { return it }
                }
                for (value in element.values) {
                    findFirstRenderer(value, keys)?.let { return it }
                }
            }
            is JsonArray -> {
                for (value in element) {
                    findFirstRenderer(value, keys)?.let { return it }
                }
            }
            else -> Unit
        }
        return null
    }

    // -------------------------------------------------------------------- utilidades

    private fun textOf(element: JsonElement?): String {
        val obj = element as? JsonObject ?: return ""
        (obj["simpleText"] as? JsonPrimitive)?.contentOrNull?.let { return it }
        val runs = obj["runs"] as? JsonArray ?: return ""
        return runs.joinToString("") { run ->
            val runObj = run as? JsonObject
            (runObj?.get("text") as? JsonPrimitive)?.contentOrNull.orEmpty()
        }
    }

    private fun findVideoId(element: JsonElement?): String? {
        when (element) {
            is JsonObject -> {
                (element["watchEndpoint"] as? JsonObject)?.let { endpoint ->
                    (endpoint["videoId"] as? JsonPrimitive)?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                        ?.let { return it }
                }
                for (value in element.values) {
                    findVideoId(value)?.let { return it }
                }
            }
            is JsonArray -> element.forEach { item ->
                findVideoId(item)?.let { return it }
            }
            else -> Unit
        }
        return null
    }

    private fun thumbnailUrl(container: JsonObject): String? {
        val found = mutableListOf<String>()
        findThumbnailLists(container, found)
        return found.firstOrNull()
    }

    private fun findThumbnailLists(element: JsonElement?, out: MutableList<String>) {
        if (out.isNotEmpty()) return
        when (element) {
            is JsonObject -> {
                val thumbnails = element["thumbnails"] as? JsonArray
                if (thumbnails != null) {
                    val best = thumbnails.mapNotNull { it as? JsonObject }
                        .mapNotNull { thumb ->
                            val url = (thumb["url"] as? JsonPrimitive)?.contentOrNull
                                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                            val width = (thumb["width"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                            val height = (thumb["height"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                            Triple(url, width, height)
                        }
                        .maxByOrNull { (_, width, height) -> width * height }
                    if (best != null) {
                        out += best.first
                        return
                    }
                }
                for (value in element.values) {
                    findThumbnailLists(value, out)
                    if (out.isNotEmpty()) return
                }
            }
            is JsonArray -> {
                for (value in element) {
                    findThumbnailLists(value, out)
                    if (out.isNotEmpty()) return
                }
            }
            else -> Unit
        }
    }

    private fun parseDurationSeconds(text: String): Long {
        val parts = text.split(":").mapNotNull { it.toLongOrNull() }
        if (parts.isEmpty()) return 0L
        var seconds = 0L
        for (part in parts) seconds = seconds * 60 + part
        return seconds
    }
}
