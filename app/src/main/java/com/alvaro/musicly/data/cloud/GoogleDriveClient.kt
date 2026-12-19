package com.alvaro.musicly.data.cloud

import com.alvaro.musicly.data.network.SafeUrls
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Cliente mínimo de la API REST de Google Drive (v3) con clave de API:
 * recorrido de carpetas públicas y descarga de audio. Solo usa HTTPS.
 */
class GoogleDriveClient(
    private val client: OkHttpClient = defaultClient(),
) {

    data class DriveFile(
        val id: String,
        val name: String,
        val mimeType: String,
        val sizeBytes: Long,
        val md5Checksum: String?,
        val thumbnailLink: String?,
        val modifiedTime: String?,
    ) {
        val isFolder: Boolean get() = mimeType == FOLDER_MIME
        val extension: String get() = name.substringAfterLast('.', "").lowercase()

        val isAudio: Boolean
            get() = !isFolder && (mimeType.startsWith("audio/") || extension in AUDIO_EXTENSIONS)
    }

    fun folderName(folderId: String, apiKey: String): String {
        val url = HttpUrl.Builder()
            .scheme("https")
            .host(API_HOST)
            .addPathSegments("drive/v3/files")
            .addPathSegment(folderId)
            .addQueryParameter("fields", "id,name,mimeType")
            .addQueryParameter("supportsAllDrives", "true")
            .addQueryParameter("key", apiKey)
            .build()
        val json = getJson(url)
        val mime = json.optString("mimeType")
        if (mime.isNotBlank() && mime != FOLDER_MIME) {
            throw DriveException(DriveErrorKind.NOT_FOUND, "El enlace no apunta a una carpeta")
        }
        return json.optString("name").ifBlank { "Google Drive" }
    }

    /** Lista todos los hijos directos (paginando) de una carpeta pública. */
    fun listChildren(folderId: String, apiKey: String): List<DriveFile> {
        val result = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val builder = HttpUrl.Builder()
                .scheme("https")
                .host(API_HOST)
                .addPathSegments("drive/v3/files")
                .addQueryParameter("q", "'$folderId' in parents and trashed = false")
                .addQueryParameter(
                    "fields",
                    "nextPageToken,files(id,name,mimeType,size,md5Checksum,thumbnailLink,modifiedTime)",
                )
                .addQueryParameter("pageSize", "1000")
                .addQueryParameter("supportsAllDrives", "true")
                .addQueryParameter("includeItemsFromAllDrives", "true")
                .addQueryParameter("key", apiKey)
            if (!pageToken.isNullOrBlank()) builder.addQueryParameter("pageToken", pageToken)
            val json = getJson(builder.build())
            val files = json.optJSONArray("files")
            if (files != null) {
                for (i in 0 until files.length()) {
                    val item = files.optJSONObject(i) ?: continue
                    val id = item.optString("id")
                    val name = item.optString("name")
                    if (id.isBlank() || name.isBlank()) continue
                    result += DriveFile(
                        id = id,
                        name = name,
                        mimeType = item.optString("mimeType"),
                        sizeBytes = item.optString("size").toLongOrNull() ?: 0L,
                        md5Checksum = item.optString("md5Checksum").takeIf { it.isNotBlank() },
                        thumbnailLink = item.optString("thumbnailLink").takeIf { it.isNotBlank() },
                        modifiedTime = item.optString("modifiedTime").takeIf { it.isNotBlank() },
                    )
                }
            }
            pageToken = json.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)
        return result
    }

    fun mediaUrl(remoteId: String, apiKey: String): HttpUrl =
        HttpUrl.Builder()
            .scheme("https")
            .host(API_HOST)
            .addPathSegments("drive/v3/files")
            .addPathSegment(remoteId)
            .addQueryParameter("alt", "media")
            .addQueryParameter("supportsAllDrives", "true")
            .addQueryParameter("key", apiKey)
            .build()

    fun mediaRequest(remoteId: String, apiKey: String): Request =
        Request.Builder().url(mediaUrl(remoteId, apiKey)).build()

    /** URL de streaming para ExoPlayer; lanza [DriveException] si falta configuración. */
    fun streamUrl(remoteId: String, apiKey: String): String = mediaUrl(remoteId, apiKey).toString()

    /** Descarga el contenido de un archivo a [target] con progreso opcional (0..100). */
    fun downloadMedia(
        remoteId: String,
        apiKey: String,
        target: java.io.File,
        onProgress: (Int) -> Unit = {},
    ) {
        val request = mediaRequest(remoteId, apiKey)
        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw DriveException(DriveErrorKind.NETWORK, e.message ?: "Sin conexión", e)
        }
        response.use { res ->
            if (!res.isSuccessful) throw mapError(res)
            val body = res.body ?: throw DriveException(DriveErrorKind.OTHER, "Respuesta vacía")
            val total = body.contentLength()
            target.parentFile?.mkdirs()
            var copied = 0L
            var lastPercent = -1
            try {
                target.outputStream().use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            copied += read
                            if (total > 0) {
                                val percent = ((copied * 100) / total).toInt().coerceIn(0, 100)
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    onProgress(percent)
                                }
                            }
                        }
                    }
                }
            } catch (e: IOException) {
                target.delete()
                throw DriveException(DriveErrorKind.NETWORK, e.message ?: "Descarga interrumpida", e)
            }
            if (lastPercent < 100) onProgress(100)
        }
    }

    private fun getJson(url: HttpUrl): JSONObject {
        val response = try {
            client.newCall(Request.Builder().url(url).build()).execute()
        } catch (e: IOException) {
            throw DriveException(DriveErrorKind.NETWORK, e.message ?: "Sin conexión", e)
        }
        response.use { res ->
            if (!res.isSuccessful) throw mapError(res)
            val body = res.body?.string().orEmpty()
            return runCatching { JSONObject(body) }.getOrElse {
                throw DriveException(DriveErrorKind.OTHER, "Respuesta no válida de Drive", it)
            }
        }
    }

    private fun mapError(response: Response): DriveException {
        val rawBody = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
        // Nunca se propaga la clave de API en mensajes de error.
        val body = rawBody.replace(Regex("key=[^&\\s\"']+"), "key=[oculta]")
            .take(400)
        val lower = body.lowercase()
        val code = response.code
        val kind = when {
            code == 401 -> DriveErrorKind.AUTH
            code == 400 -> DriveErrorKind.AUTH
            code == 404 -> DriveErrorKind.NOT_FOUND
            code == 429 -> DriveErrorKind.QUOTA
            code == 403 -> when {
                "ratelimitexceeded" in lower ||
                    "userratelimitexceeded" in lower ||
                    "quotaexceeded" in lower ||
                    "dailylimitexceeded" in lower -> DriveErrorKind.QUOTA
                "keyinvalid" in lower || "api key" in lower || "keynotvalid" in lower ->
                    DriveErrorKind.AUTH
                else -> DriveErrorKind.NOT_FOUND
            }
            code in 500..599 -> DriveErrorKind.NETWORK
            else -> DriveErrorKind.OTHER
        }
        return DriveException(kind, "Drive HTTP $code: $body")
    }

    companion object {
        const val API_HOST = "www.googleapis.com"
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        val AUDIO_EXTENSIONS = setOf(
            "mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "mp4",
        )

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addNetworkInterceptor(SafeUrls.validatingInterceptor(SafeUrls.DRIVE_HOSTS))
            .build()
    }
}
