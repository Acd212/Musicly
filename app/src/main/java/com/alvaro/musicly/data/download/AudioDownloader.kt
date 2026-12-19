package com.alvaro.musicly.data.download

import com.alvaro.musicly.data.youtube.YouTubeHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Descarga el stream de audio a un archivo temporal con progreso y cancelación. */
class AudioDownloader(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build(),
) {

    suspend fun download(
        url: String,
        target: File,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        downloadOnce(url, target, onProgress, allowRestart = true)
        target
    }

    /**
     * Descarga con reanudación por `Range`. Si el parcial es inválido para el
     * servidor (416: p. ej. el stream cambió de tamaño entre resoluciones), se
     * borra y se empieza de cero una sola vez.
     */
    private suspend fun downloadOnce(
        url: String,
        target: File,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit,
        allowRestart: Boolean,
    ) {
        val existing = if (target.isFile) target.length() else 0L
        val request = okhttp3.Request.Builder()
            .url(url)
            .header("User-Agent", YouTubeHttp.USER_AGENT)
            .header("Referer", YouTubeHttp.REFERER)
            .apply { if (existing > 0) header("Range", "bytes=$existing-") }
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                if (response.code == 416 && allowRestart && existing > 0) {
                    target.delete()
                    downloadOnce(url, target, onProgress, allowRestart = false)
                    return
                }
                throw IOException("HTTP ${response.code}")
            }
            val body = response.body ?: throw IOException("Respuesta vacía")
            // 206 = el servidor acepta reanudar; con 200 se empieza de cero.
            val resuming = existing > 0 && response.code == 206
            if (existing > 0 && !resuming) target.delete()
            val already = if (resuming) existing else 0L
            val total = if (body.contentLength() > 0) already + body.contentLength() else 0L
            target.parentFile?.mkdirs()

            body.byteStream().use { input ->
                java.io.FileOutputStream(target, resuming).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = already
                    while (true) {
                        if (!currentCoroutineContext().isActive) throw CancellationException()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress(downloaded, total)
                    }
                }
            }
        }
    }
}
