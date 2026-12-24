package com.alvaro.musicly.data.youtube

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Resultado de interpretar el texto del buscador de YouTube Music.
 *
 * - [Text]: no es un enlace de YouTube; se busca por texto, como siempre.
 * - [Link]: enlace válido, con ID de vídeo y/o de lista ya validados.
 * - [InvalidLink]: parece un enlace de YouTube pero no trae ningún ID válido;
 *   sirve para mostrar un error específico en vez de «sin resultados».
 */
sealed interface YouTubeQuery {

    /** Texto normal que se busca tal cual (ya recortado). */
    data class Text(val query: String) : YouTubeQuery

    /** Enlace válido: al menos uno de los dos IDs no es nulo. */
    data class Link(
        val videoId: String?,
        val playlistId: String?,
    ) : YouTubeQuery {
        val hasVideo: Boolean get() = videoId != null
        val hasPlaylist: Boolean get() = playlistId != null
    }

    /** Host de YouTube (youtube.com, youtu.be o subdominios) sin ningún ID válido. */
    data object InvalidLink : YouTubeQuery
}

/**
 * Parser puro (solo JVM, sin clases de Android) de enlaces de YouTube pegados
 * en el buscador. Acepta, con o sin esquema `http://`/`https://`:
 *
 * - `youtube.com/watch?v=ID` (también `www.`, `m.` y `music.`),
 * - `youtu.be/ID`,
 * - `youtube.com/shorts/ID`, `/live/ID` y `/embed/ID`,
 * - `youtube.com/playlist?list=ID`,
 * - `watch?v=ID&list=ID` (vídeo dentro de una lista: se devuelven ambos).
 *
 * El host se compara sin distinción de mayúsculas/minúsculas y se toleran
 * espacios alrededor y parámetros extra. Los IDs se validan por separado:
 * el de vídeo debe tener exactamente 11 caracteres `[A-Za-z0-9_-]` y el de
 * lista al menos uno de `[A-Za-z0-9_-]`.
 */
object YouTubeUrl {

    private val VIDEO_ID_REGEX = Regex("[A-Za-z0-9_-]{11}")
    private val PLAYLIST_ID_REGEX = Regex("[A-Za-z0-9_-]+")

    private const val VIDEO_ID_LENGTH = 11
    private const val MIX_MIN_LENGTH = 13

    /** Interpreta [rawQuery] y decide si es texto, un enlace o un enlace inválido. */
    fun parse(rawQuery: String): YouTubeQuery {
        val query = rawQuery.trim()
        // Un texto con espacios internos es una búsqueda normal, aunque mencione un enlace.
        if (query.isEmpty() || query.any { it.isWhitespace() }) {
            return YouTubeQuery.Text(query)
        }

        val withoutScheme = when {
            query.startsWith("https://", ignoreCase = true) -> query.substring("https://".length)
            query.startsWith("http://", ignoreCase = true) -> query.substring("http://".length)
            query.startsWith("//") -> query.substring(2)
            else -> query
        }

        // El host llega hasta la primera '/', '?' o '#'.
        val hostEnd = withoutScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) withoutScheme.length else it }
        if (hostEnd == 0) return YouTubeQuery.Text(query)

        val host = withoutScheme.substring(0, hostEnd)
            .substringBefore(':')
            .lowercase()
            .trimEnd('.')
        if (!isYouTubeHost(host)) return YouTubeQuery.Text(query)

        // El resto ya es un enlace de YouTube: se extraen los candidatos y se
        // validan por separado; si ninguno sirve, es un enlace inválido.
        val rest = withoutScheme.substring(hostEnd).substringBefore('#')
        val path = rest.substringBefore('?')
        val params = parseQueryParams(rest.substringAfter('?', ""))
        val segments = path.split('/')
            .filter { it.isNotEmpty() }
            .map { decode(it) }

        val playlistId = params["list"]?.takeIf { isValidPlaylistId(it) }
        val videoCandidate = when {
            isShortHost(host) -> segments.getOrNull(0) ?: params["v"]
            segments.firstOrNull() in SEGMENTS_WITH_VIDEO_ID -> segments.getOrNull(1) ?: params["v"]
            else -> params["v"]
        }
        val videoId = videoCandidate?.takeIf { isValidVideoId(it) }

        return if (videoId == null && playlistId == null) {
            YouTubeQuery.InvalidLink
        } else {
            YouTubeQuery.Link(videoId = videoId, playlistId = playlistId)
        }
    }

    /** true si [videoId] tiene justo 11 caracteres válidos de ID de YouTube. */
    fun isValidVideoId(videoId: String): Boolean = VIDEO_ID_REGEX.matches(videoId)

    /** true si [playlistId] no está vacío y solo contiene caracteres de ID de lista. */
    fun isValidPlaylistId(playlistId: String): Boolean = PLAYLIST_ID_REGEX.matches(playlistId)

    /**
     * true si [playlistId] es un Mix/Radio de YouTube (`RD...`): las listas
     * generadas automáticamente que no se pueden abrir con `browse` y que
     * requieren el endpoint `next`. Se exige el prefijo `RD` y una longitud
     * mínima razonable para no confundir IDs corrientes que empiecen igual.
     */
    fun isMixPlaylistId(playlistId: String): Boolean =
        playlistId.length >= MIX_MIN_LENGTH && playlistId.startsWith("RD") &&
            isValidPlaylistId(playlistId)

    /**
     * Si [browseId] es un Mix/Radio (con o sin prefijo `VL`), devuelve el ID
     * del mix sin prefijo; si no, `null`. Evita duplicar el prefijo.
     */
    fun mixIdFromBrowseId(browseId: String): String? {
        val normalized = browseId.trim().removePrefix("VL")
        return normalized.takeIf { isMixPlaylistId(it) }
    }

    /**
     * Extrae el vídeo «semilla» de un ID de mix, siguiendo las mismas reglas
     * que NewPipe v0.27.1:
     *
     * - `RDMM` + 11 caracteres → `substring(4)`,
     * - `RDAMVM`/`RDCLAK` + 11 caracteres → `substring(6)`,
     * - `RD` + 11 caracteres (longitud 13) → `substring(2)`,
     * - `RDGMEM...` y similares no tienen semilla derivable (`null`).
     *
     * Solo devuelve el resultado si tiene formato válido de ID de vídeo.
     */
    fun seedVideoIdFromMixId(playlistId: String): String? {
        if (!isMixPlaylistId(playlistId)) return null
        if (playlistId.startsWith("RDGMEM")) return null
        val candidate = when {
            playlistId.startsWith("RDMM") && playlistId.length == 4 + VIDEO_ID_LENGTH ->
                playlistId.substring(4)
            (playlistId.startsWith("RDAMVM") || playlistId.startsWith("RDCLAK")) &&
                playlistId.length == 6 + VIDEO_ID_LENGTH -> playlistId.substring(6)
            playlistId.length == 2 + VIDEO_ID_LENGTH -> playlistId.substring(2)
            else -> null
        }
        return candidate?.takeIf { isValidVideoId(it) }
    }

    private fun isYouTubeHost(host: String): Boolean =
        host == "youtube.com" || host.endsWith(".youtube.com") || isShortHost(host)

    private fun isShortHost(host: String): Boolean =
        host == "youtu.be" || host.endsWith(".youtu.be")

    /** Parámetros `clave=valor` de la query, decodificados y sin repetir claves. */
    private fun parseQueryParams(queryString: String): Map<String, String> {
        if (queryString.isEmpty()) return emptyMap()
        val params = mutableMapOf<String, String>()
        queryString.split('&').forEach { part ->
            if (part.isEmpty()) return@forEach
            val key = decode(part.substringBefore('='))
            if (key.isEmpty() || params.containsKey(key)) return@forEach
            params[key] = decode(part.substringAfter('=', ""))
        }
        return params
    }

    /** Decodifica `%XX`/`+` sin depender de `android.net.Uri`; si falla, deja el texto tal cual. */
    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }
            .getOrDefault(value)

    /** Primer segmento de ruta que lleva el ID de vídeo en el segmento siguiente. */
    private val SEGMENTS_WITH_VIDEO_ID = setOf("shorts", "live", "embed")
}

/** Atajo para [YouTubeUrl.parse]. */
fun parseYouTubeQuery(rawQuery: String): YouTubeQuery = YouTubeUrl.parse(rawQuery)
