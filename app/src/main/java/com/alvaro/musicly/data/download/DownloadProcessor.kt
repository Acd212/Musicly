package com.alvaro.musicly.data.download

import android.content.Context
import android.util.Log
import com.alvaro.musicly.R
import com.alvaro.musicly.data.metadata.CoverProcessor
import com.alvaro.musicly.data.network.SafeUrls
import com.alvaro.musicly.data.youtube.YouTubeAudio
import com.alvaro.musicly.data.youtube.YouTubeHttp
import com.alvaro.musicly.data.youtube.YouTubeRepository
import com.alvaro.musicly.data.youtube.YouTubeVideo
import com.alvaro.musicly.util.MB
import com.alvaro.musicly.util.readLimited
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Ejecuta una descarga completa: resolver stream → descargar → convertir a MP3
 * (o conservar el original) → etiquetar → guardar en la carpeta de música.
 * Si la conversión a MP3 falla (p. ej. Opus sin decodificador), se intenta un
 * stream M4A alternativo y, como último recurso, se guarda el original con
 * aviso sin bloquear la app.
 */
class DownloadProcessor(
    private val context: Context,
    private val dao: DownloadDao,
    private val youTubeRepository: YouTubeRepository,
    private val downloader: AudioDownloader,
    private val converter: Mp3Converter,
    private val mediaSaver: MediaSaver,
    private val onNotification: (DownloadItem) -> Unit,
) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addNetworkInterceptor(SafeUrls.validatingInterceptor(SafeUrls.COVER_HOSTS))
        .build()

    suspend fun process(item: DownloadItem, ensureActive: () -> Unit) {
        val video = YouTubeVideo(
            videoId = item.videoId,
            url = "https://www.youtube.com/watch?v=${item.videoId}",
            title = item.title,
            uploader = item.uploader,
            durationSeconds = item.durationSeconds,
            thumbnailUrl = item.thumbnailUrl,
        )
        var audio = youTubeRepository.resolveAudio(video)
        ensureActive()

        var sourceExtension = extensionForMime(audio.mimeType)
        val tempDir = File(context.cacheDir, "downloads").apply { mkdirs() }
        // Los parciales de otro formato para el mismo elemento no sirven para reanudar.
        tempDir.listFiles { file ->
            file.name.startsWith("download-${item.id}.") &&
                file.name != "download-${item.id}.$sourceExtension"
        }?.forEach { it.delete() }
        var source = File(tempDir, "download-${item.id}.$sourceExtension")
        var partial = item.copy(status = DownloadStatus.DOWNLOADING, progress = 0, error = null)
        save(partial)

        try {
            // El CDN de YouTube puede rechazar una URL concreta de forma
            // intermitente (HTTP 403); se re-extrae y se reintenta una vez.
            var attempt = 0
            while (true) {
                try {
                    downloader.download(audio.url, source) { downloaded, total ->
                        val percent = if (total > 0) (downloaded * 70 / total).toInt() else 0
                        if (percent != partial.progress) {
                            partial = partial.copy(
                                progress = percent.coerceIn(0, 70),
                                downloadedBytes = downloaded,
                                totalBytes = total,
                            )
                            save(partial)
                        }
                    }
                    break
                } catch (e: IOException) {
                    if (attempt >= MAX_DOWNLOAD_RETRIES || !isHttp403(e)) throw e
                    attempt++
                    // El parcial pertenece a otra URL: no se reutiliza.
                    source.delete()
                    partial = partial.copy(progress = 0)
                    save(partial)
                    audio = youTubeRepository.resolveAudio(video)
                    sourceExtension = extensionForMime(audio.mimeType)
                    source = File(tempDir, "download-${item.id}.$sourceExtension")
                    ensureActive()
                }
            }
            ensureActive()

            if (mediaSaver.freeBytes() < source.length() + MIN_FREE_AFTER_BYTES) {
                throw IOException("No hay espacio suficiente en el almacenamiento")
            }

            val coverBytes = downloadCover(item.thumbnailUrl)
            val baseName = sanitizeName("${item.uploader} - ${item.title}")

            if (item.format == DownloadFormat.MP3) {
                partial = convertOrFallback(
                    item = item,
                    video = video,
                    audio = audio,
                    source = source,
                    sourceExtension = sourceExtension,
                    coverBytes = coverBytes,
                    baseName = baseName,
                    partial = partial,
                    ensureActive = ensureActive,
                )
            } else {
                partial = saveOriginal(
                    item = item,
                    audio = audio,
                    source = source,
                    sourceExtension = sourceExtension,
                    coverBytes = coverBytes,
                    baseName = baseName,
                    partial = partial,
                )
            }
        } catch (e: CancellationException) {
            // Se conserva el parcial: permite reanudar con Range al reanudar la
            // descarga. El servicio borra los temporales si la cancelación es
            // definitiva.
            throw e
        } finally {
            if (partial.status == DownloadStatus.COMPLETED) source.delete()
        }
    }

    /**
     * Intenta convertir a MP3; si falla, prueba un stream M4A y, si tampoco,
     * guarda el original con un aviso en el estado.
     */
    private suspend fun convertOrFallback(
        item: DownloadItem,
        video: YouTubeVideo,
        audio: YouTubeAudio,
        source: File,
        sourceExtension: String,
        coverBytes: ByteArray?,
        baseName: String,
        partial: DownloadItem,
        ensureActive: () -> Unit,
    ): DownloadItem {
        var current = partial.copy(status = DownloadStatus.CONVERTING, progress = 72)
        save(current)
        val mp3 = File(source.parentFile, "download-${item.id}.mp3")
        try {
            var converted = attemptConversion(item, source, mp3, current, ensureActive) {
                current = it
            }

            if (!converted && !audio.mimeType.contains("mp4")) {
                // Fallback 1: stream M4A/AAC alternativo (decodificación más común).
                val m4a = youTubeRepository.resolveM4aAudio(video)
                if (m4a != null && m4a.url != audio.url) {
                    val fallback = File(source.parentFile, "download-${item.id}-fallback.m4a")
                    try {
                        downloader.download(m4a.url, fallback) { _, _ -> }
                        ensureActive()
                        converted = attemptConversion(item, fallback, mp3, current, ensureActive) {
                            current = it
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        Log.w(TAG, "Fallback M4A no disponible: ${e.message}")
                    } finally {
                        fallback.delete()
                    }
                }
            }

            if (converted) {
                ensureActive()
                current = current.copy(status = DownloadStatus.TAGGING, progress = 96)
                save(current)
                DownloadTagger.tag(
                    file = mp3,
                    audioMimeType = "audio/mpeg",
                    title = item.title,
                    artist = item.uploader,
                    album = null,
                    coverBytes = coverBytes,
                )
                val name = mediaSaver.uniqueName(baseName, "mp3")
                val savedPath = mediaSaver.save(mp3, name, "audio/mpeg")
                current = current.copy(
                    status = DownloadStatus.COMPLETED,
                    progress = 100,
                    savedPath = savedPath,
                    error = null,
                )
                save(current)
            } else {
                // Fallback 2: guardar el original con aviso (no bloquear la app).
                Log.w(TAG, "Conversión no posible; se guarda el original ${source.name}")
                current = current.copy(status = DownloadStatus.TAGGING, progress = 96)
                save(current)
                runCatching {
                    DownloadTagger.tag(
                        file = source,
                        audioMimeType = audio.mimeType,
                        title = item.title,
                        artist = item.uploader,
                        album = null,
                        coverBytes = coverBytes,
                    )
                }.onFailure { Log.w(TAG, "Etiquetado pospuesto: ${it.message}") }
                val name = mediaSaver.uniqueName(baseName, sourceExtension)
                val savedPath = mediaSaver.save(source, name, audio.mimeType)
                current = current.copy(
                    status = DownloadStatus.COMPLETED,
                    progress = 100,
                    savedPath = savedPath,
                    error = context.getString(R.string.download_saved_original_warning),
                )
                save(current)
            }
        } finally {
            mp3.delete()
        }
        return current
    }

    /** @return true si LAME produjo el MP3 completo. */
    private suspend fun attemptConversion(
        item: DownloadItem,
        input: File,
        output: File,
        partial: DownloadItem,
        ensureActive: () -> Unit,
        onPartial: (DownloadItem) -> Unit,
    ): Boolean = try {
        var lastProgress = partial.progress
        converter.convert(
            input = input,
            output = output,
            bitrateKbps = item.bitrateKbps,
            onProgress = { percent ->
                val overall = 72 + percent * 22 / 100
                if (overall != lastProgress) {
                    lastProgress = overall
                    val updated = partial.copy(progress = overall)
                    onPartial(updated)
                    save(updated)
                }
            },
            ensureActive = ensureActive,
        )
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Conversión MP3 fallida (${input.name}): ${e.message}")
        false
    }

    /** Guarda el stream original (M4A/WebM…) con etiquetado best-effort. */
    private suspend fun saveOriginal(
        item: DownloadItem,
        audio: YouTubeAudio,
        source: File,
        sourceExtension: String,
        coverBytes: ByteArray?,
        baseName: String,
        partial: DownloadItem,
    ): DownloadItem {
        var current = partial.copy(status = DownloadStatus.TAGGING, progress = 96)
        save(current)
        fun tag(file: File) = DownloadTagger.tag(
            file = file,
            audioMimeType = audio.mimeType,
            title = item.title,
            artist = item.uploader,
            album = null,
            coverBytes = coverBytes,
        )

        var finalSource = source
        val tagged = runCatching { tag(source) }
        if (tagged.isFailure && audio.mimeType == "audio/mp4") {
            // Reintento tras remux: el MP4 fragmentado de YouTube no lo
            // reconoce jaudiotagger como audio.
            val remuxed = File(source.parentFile, "download-${item.id}-remux.m4a")
            val ok = Mp4Remuxer.remux(source, remuxed) &&
                runCatching { tag(remuxed) }.isSuccess
            if (ok) finalSource = remuxed else remuxed.delete()
        }
        tagged.onFailure {
            Log.w(TAG, "Etiquetado pospuesto: ${it.message}")
        }
        val name = mediaSaver.uniqueName(baseName, sourceExtension)
        val savedPath = mediaSaver.save(finalSource, name, audio.mimeType)
        if (finalSource != source) finalSource.delete()
        current = current.copy(
            status = DownloadStatus.COMPLETED,
            progress = 100,
            savedPath = savedPath,
            error = null,
        )
        save(current)
        return current
    }

    private suspend fun save(item: DownloadItem) {
        dao.update(item)
        onNotification(item)
    }

    private fun downloadCover(url: String?): ByteArray? {
        if (url.isNullOrBlank()) return null
        val safeUrl = SafeUrls.safeOrNull(url, SafeUrls.COVER_HOSTS) ?: return null
        return runCatching {
            val request = Request.Builder()
                .url(safeUrl)
                .header("User-Agent", YouTubeHttp.USER_AGENT)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                if (body.contentLength() > MAX_COVER_BYTES) return null
                val bytes = body.byteStream().readLimited(MAX_COVER_BYTES)
                CoverProcessor.process(bytes)
            }
        }.getOrNull()
    }

    private fun isHttp403(e: IOException): Boolean =
        e.message?.contains("403") == true

    private fun extensionForMime(mime: String): String = when {
        mime.contains("mp4") -> "m4a"
        mime.contains("webm") -> "webm"
        mime.contains("ogg") -> "ogg"
        mime.contains("mpeg") -> "mp3"
        else -> "audio"
    }

    private fun sanitizeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private companion object {
        const val TAG = "MusiclyDownload"
        const val MIN_FREE_AFTER_BYTES = 5L * 1024 * 1024
        const val MAX_DOWNLOAD_RETRIES = 1
        const val MAX_COVER_BYTES = 10 * MB
    }
}
