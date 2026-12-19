package com.alvaro.musicly.data.download

import android.content.Context
import com.alvaro.musicly.data.youtube.YouTubeVideo
import kotlinx.coroutines.flow.Flow

/** Cola de descargas persistida en Room y control del servicio que la procesa. */
class DownloadRepository(
    private val context: Context,
    private val dao: DownloadDao,
) {

    val downloads: Flow<List<DownloadItem>> = dao.observeAll()

    suspend fun enqueue(
        video: YouTubeVideo,
        format: DownloadFormat,
        bitrateKbps: Int,
    ): Long {
        val duplicate = dao.findQueuedByVideoId(video.videoId)
        if (duplicate != null) return duplicate.id

        val id = dao.insert(
            DownloadItem(
                videoId = video.videoId,
                title = video.title,
                uploader = video.uploader,
                thumbnailUrl = video.thumbnailUrl,
                durationSeconds = video.durationSeconds,
                format = format,
                bitrateKbps = bitrateKbps,
            ),
        )
        start()
        return id
    }

    /**
     * Encola varios vídeos de una vez (descarga en lote de la cola de YouTube).
     * Ignora los que ya están en cola, arranca el servicio una sola vez y
     * devuelve cuántos se añadieron.
     */
    suspend fun enqueueAll(
        videos: List<YouTubeVideo>,
        format: DownloadFormat,
        bitrateKbps: Int,
    ): Int {
        var added = 0
        videos.forEach { video ->
            if (dao.findQueuedByVideoId(video.videoId) != null) return@forEach
            dao.insert(
                DownloadItem(
                    videoId = video.videoId,
                    title = video.title,
                    uploader = video.uploader,
                    thumbnailUrl = video.thumbnailUrl,
                    durationSeconds = video.durationSeconds,
                    format = format,
                    bitrateKbps = bitrateKbps,
                ),
            )
            added++
        }
        if (added > 0) start()
        return added
    }

    fun start() = DownloadService.start(context)

    /** Reanuda descargas que quedaron a medias (servicio o app cerrados). */
    suspend fun recoverInterrupted() {
        dao.resetInterrupted()
        if (dao.pendingCount() > 0) start()
    }

    suspend fun cancel(id: Long) {
        val item = dao.byId(id) ?: return
        when (item.status) {
            DownloadStatus.PENDING -> dao.cancelPending(id)
            DownloadStatus.DOWNLOADING,
            DownloadStatus.CONVERTING,
            DownloadStatus.TAGGING,
            -> DownloadService.cancelActive(context, id)

            else -> Unit
        }
    }

    /** Pausa un elemento: el actual se detiene conservando el parcial; los pendientes pasan a PAUSED. */
    suspend fun pause(id: Long) {
        val item = dao.byId(id) ?: return
        when (item.status) {
            DownloadStatus.PENDING -> {
                dao.pausePending(id)
                DownloadService.pauseActive(context, id)
            }
            DownloadStatus.DOWNLOADING,
            DownloadStatus.CONVERTING,
            DownloadStatus.TAGGING,
            -> DownloadService.pauseActive(context, id)

            else -> Unit
        }
    }

    suspend fun resume(id: Long) {
        val item = dao.byId(id) ?: return
        if (item.status != DownloadStatus.PAUSED) return
        dao.update(item.copy(status = DownloadStatus.PENDING, error = null))
        start()
    }

    /** Pausa la descarga activa (si la hay) y todos los elementos pendientes. */
    suspend fun pauseAll() {
        DownloadService.pauseActive(context, DownloadService.ID_ALL)
        dao.pausePending()
    }

    suspend fun resumeAll() {
        dao.resumePaused()
        start()
    }

    suspend fun retry(id: Long) {
        val item = dao.byId(id) ?: return
        if (item.status != DownloadStatus.FAILED && item.status != DownloadStatus.CANCELLED) return
        dao.update(
            item.copy(
                status = DownloadStatus.PENDING,
                progress = 0,
                error = null,
                downloadedBytes = 0,
                totalBytes = 0,
            ),
        )
        start()
    }

    suspend fun remove(id: Long) {
        val item = dao.byId(id) ?: return
        if (item.status.isActive()) return
        dao.delete(id)
    }

    suspend fun clearFinished() = dao.clearFinished()
}

internal fun DownloadStatus.isActive(): Boolean = when (this) {
    DownloadStatus.PENDING,
    DownloadStatus.DOWNLOADING,
    DownloadStatus.CONVERTING,
    DownloadStatus.TAGGING,
    -> true

    else -> false
}
