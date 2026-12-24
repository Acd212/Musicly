package com.alvaro.musicly.data.ytmusic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Cliente anónimo de la API interna de YouTube Music (`youtubei/v1/browse`,
 * cliente WEB_REMIX). No usa cuenta ni cookies: la sesión de invitado se
 * obtiene de la propia web de YouTube Music (versión de cliente y visitorData).
 */
class YtMusicClient(
    private val http: OkHttpClient = defaultClient(),
) {

    private data class Session(
        val clientVersion: String,
        val visitorData: String,
    )

    @Volatile
    private var session: Session? = null
    private val sessionMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    /** Ejecuta una petición `browse` y devuelve la respuesta JSON ya parseada. */
    suspend fun browse(browseId: String, params: String? = null): JsonObject =
        postWithRetry { session ->
            buildJsonObject {
                putContext(session)
                put("browseId", browseId)
                if (!params.isNullOrBlank()) put("params", params)
            }
        }

    /**
     * Ejecuta una petición `next` (cola/mezcla) y devuelve la respuesta JSON.
     * Se usa para listas Mix/Radio (`RD...`), que `browse` no resuelve.
     * [videoId] solo se envía si no está vacío; con `playlistId` basta para
     * obtener las pistas de la mezcla.
     */
    suspend fun next(playlistId: String, videoId: String? = null): JsonObject =
        postWithRetry(NEXT_URL) { session ->
            buildJsonObject {
                putContext(session)
                put("playlistId", playlistId)
                if (!videoId.isNullOrBlank()) put("videoId", videoId)
            }
        }

    /** Reintenta una vez renovando la sesión de invitado si la primera petición falla. */
    private suspend fun postWithRetry(
        url: String = BROWSE_URL,
        buildBody: (Session) -> JsonObject,
    ): JsonObject = withContext(Dispatchers.IO) {
        val current = ensureSession()
        val first = runCatching { post(current, url, buildBody(current)) }
        if (first.isSuccess) return@withContext first.getOrThrow()

        // La sesión de invitado puede caducar o quedarse con una versión
        // antigua: se renueva una sola vez y se reintenta.
        sessionMutex.withLock { session = null }
        val renewed = ensureSession()
        post(renewed, url, buildBody(renewed))
    }

    private suspend fun ensureSession(): Session {
        session?.let { return it }
        return sessionMutex.withLock {
            session ?: fetchSession().also { session = it }
        }
    }

    private suspend fun fetchSession(): Session = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(HOME_URL)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "es-ES,es;q=0.9")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("YouTube Music respondió ${response.code}")
            }
            val html = response.body?.string().orEmpty()
            val clientVersion = CLIENT_VERSION_REGEX.find(html)?.groupValues?.getOrNull(1)
                ?: throw IllegalStateException("No se pudo obtener la versión de YouTube Music")
            val visitorData = VISITOR_DATA_REGEX.find(html)?.groupValues?.getOrNull(1)
                ?: throw IllegalStateException("No se pudo obtener la sesión de invitado")
            Session(clientVersion = clientVersion, visitorData = visitorData)
        }
    }

    private fun JsonObjectBuilder.putContext(session: Session) {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "WEB_REMIX")
                put("clientVersion", session.clientVersion)
                put("hl", "es")
                put("gl", "ES")
                put("visitorData", session.visitorData)
            }
        }
    }

    private fun post(session: Session, url: String, body: JsonObject): JsonObject {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Content-Type", "application/json")
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-Youtube-Client-Name", "67")
            .header("X-Youtube-Client-Version", session.clientVersion)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("YouTube Music respondió ${response.code}")
            }
            val element = runCatching { json.parseToJsonElement(text) }.getOrNull()
                ?: throw IOException("Respuesta no válida de YouTube Music")
            return element as? JsonObject
                ?: throw IOException("Respuesta no válida de YouTube Music")
        }
    }

    companion object {
        private const val HOME_URL = "https://music.youtube.com/"
        private const val BROWSE_URL =
            "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
        private const val NEXT_URL =
            "https://music.youtube.com/youtubei/v1/next?prettyPrint=false"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val CLIENT_VERSION_REGEX =
            Regex("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"([^\"]+)\"")
        private val VISITOR_DATA_REGEX =
            Regex("\"VISITOR_DATA\"\\s*:\\s*\"([^\"]+)\"")

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build()
    }
}
