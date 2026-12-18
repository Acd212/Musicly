package com.alvaro.musicly.data.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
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
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Devuelve la información de la última release si es más nueva que
     * [currentVersion]; null si ya está al día (o no hay APK publicado).
     */
    suspend fun latest(currentVersion: String): UpdateInfo? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(RELEASES_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Musicly")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("GitHub respondió ${response.code}")
            val body = response.body?.string() ?: error("Respuesta vacía")
            val release = json.decodeFromString<Release>(body)
            val apk = release.assets.firstOrNull { it.name.endsWith(".apk") }
                ?: return@withContext null
            val version = release.tag_name.removePrefix("v")
            if (compareVersions(version, currentVersion) <= 0) return@withContext null
            UpdateInfo(
                version = version,
                notes = release.body.orEmpty().trim(),
                apkUrl = apk.browser_download_url,
            )
        }
    }

    /** Descarga el APK a [target] con progreso 0..100. */
    suspend fun download(
        apkUrl: String,
        target: File,
        onProgress: (Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(apkUrl)
            .header("User-Agent", "Musicly")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body ?: error("Respuesta vacía")
            val total = body.contentLength()
            target.parentFile?.mkdirs()
            body.byteStream().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = 0L
                    var lastPercent = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (total > 0) {
                            val percent = (downloaded * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
        }
        target
    }

    private fun compareVersions(candidate: String, current: String): Int {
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
    }
}

data class UpdateInfo(
    val version: String,
    val notes: String,
    val apkUrl: String,
)
