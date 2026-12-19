package com.alvaro.musicly.data.update

import com.alvaro.musicly.data.network.SafeUrls
import com.alvaro.musicly.util.MB
import com.alvaro.musicly.util.readLimited
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Comprueba y descarga nuevas versiones desde las releases de GitHub. */
class UpdateChecker {

    @Serializable
    private data class Release(
        val tag_name: String,
        val body: String? = null,
        val assets: List<Asset> = emptyList(),
    )

    @Serializable
    private data class Asset(
        val name: String,
        val browser_download_url: String,
        val size: Long? = null,
        val digest: String? = null,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addNetworkInterceptor(SafeUrls.validatingInterceptor(SafeUrls.GITHUB_HOSTS))
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Devuelve la información de la última release si es más nueva que
     * [currentVersion]; null si ya está al día (o no hay APK publicado).
     */
    suspend fun latest(currentVersion: String): UpdateInfo? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(SafeUrls.requireSafe(RELEASES_URL, SafeUrls.GITHUB_HOSTS))
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Musicly")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("GitHub respondió ${response.code}")
            val body = response.body?.byteStream()?.readLimited(MAX_JSON_BYTES)
                ?.toString(Charsets.UTF_8)
                ?: error("Respuesta vacía")
            val release = json.decodeFromString<Release>(body)
            // Preferir el APK con el nombre oficial; aceptar el primero solo por compatibilidad.
            val apk = release.assets.firstOrNull {
                it.name.startsWith("Musicly-") && it.name.endsWith(".apk")
            } ?: release.assets.firstOrNull { it.name.endsWith(".apk") }
                ?: return@withContext null
            val version = release.tag_name.removePrefix("v")
            if (compareVersions(version, currentVersion) <= 0) return@withContext null
            UpdateInfo(
                version = version,
                notes = release.body.orEmpty().trim(),
                apkUrl = apk.browser_download_url,
                sha256 = apk.digest?.removePrefix("sha256:")?.takeIf { it.isNotBlank() },
                size = apk.size,
            )
        }
    }

    /**
     * Descarga el APK a [target] con progreso 0..100.
     * Escribe primero en `target.part`, comprueba tamaño y SHA-256 y solo
     * renombra al terminar correctamente. En cualquier error borra el parcial.
     */
    suspend fun download(
        info: UpdateInfo,
        target: File,
        onProgress: (Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val url = SafeUrls.requireSafe(info.apkUrl, SafeUrls.GITHUB_HOSTS)
        val part = File(target.path + ".part")
        target.parentFile?.mkdirs()
        part.delete()
        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Musicly")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val body = response.body ?: error("Respuesta vacía")
                val declared = body.contentLength()
                if (declared > MAX_APK_BYTES) error("El APK supera el tamaño máximo")
                if (info.size != null && declared > 0 && declared != info.size) {
                    error("Tamaño del APK distinto al publicado")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                var downloaded = 0L
                var lastPercent = -1
                body.byteStream().use { input ->
                    part.outputStream().use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            downloaded += read
                            if (downloaded > MAX_APK_BYTES) error("El APK supera el tamaño máximo")
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            if (declared > 0) {
                                val percent = (downloaded * 100 / declared).toInt()
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    onProgress(percent)
                                }
                            }
                        }
                        output.flush()
                        (output as? java.io.FileOutputStream)?.fd?.sync()
                    }
                }
                if (downloaded == 0L) error("El APK descargado está vacío")
                if (info.size != null && downloaded != info.size) {
                    error("Tamaño del APK distinto al publicado")
                }
                val expected = info.sha256?.lowercase()
                if (expected != null) {
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (actual != expected) error("La firma del APK no coincide")
                }
            }
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            target
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
    }

    internal fun compareVersions(candidate: String, current: String): Int {
        val a = candidate.split('.')
        val b = current.split('.')
        for (index in 0 until maxOf(a.size, b.size)) {
            val left = a.getOrNull(index)?.toIntOrNull() ?: 0
            val right = b.getOrNull(index)?.toIntOrNull() ?: 0
            if (left != right) return left.compareTo(right)
        }
        return 0
    }

    private companion object {
        const val RELEASES_URL = "https://api.github.com/repos/Acd212/Musicly/releases/latest"
        const val MAX_APK_BYTES = 150 * MB
        const val MAX_JSON_BYTES = 2 * MB
    }
}

data class UpdateInfo(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val sha256: String? = null,
    val size: Long? = null,
)
