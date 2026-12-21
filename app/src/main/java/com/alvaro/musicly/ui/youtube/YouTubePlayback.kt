package com.alvaro.musicly.ui.youtube

import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.alvaro.musicly.data.youtube.YouTubeAudio
import com.alvaro.musicly.data.youtube.YouTubeRepository
import com.alvaro.musicly.data.youtube.YouTubeVideo
import com.alvaro.musicly.data.ytmusic.YtMusicDownloaded
import com.alvaro.musicly.playback.QueueMarkers
import com.alvaro.musicly.ui.queue.QueueEditor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

/** Reproducción de pistas de YouTube / YouTube Music reutilizada por sus pantallas. */
object YouTubePlayback {

    data class QueueResult(val items: List<MediaItem>, val skipped: Int)

    /** URI reproducible para una ruta guardada (MediaStore, file:// o ruta absoluta). */
    fun savedUri(path: String): Uri =
        if (path.startsWith("content://") || path.startsWith("file://")) Uri.parse(path)
        else Uri.fromFile(File(path))

    /** Comprueba si el archivo descargado sigue accesible para la ruta guardada. */
    fun savedExists(context: android.content.Context, path: String): Boolean =
        when {
            path.startsWith("content://") -> runCatching {
                context.contentResolver.openAssetFileDescriptor(Uri.parse(path), "r")?.use { true }
            }.getOrNull() == true
            path.startsWith("file://") -> runCatching { File(Uri.parse(path).path.orEmpty()).exists() }
                .getOrDefault(false)
            else -> File(path).exists()
        }

    fun mediaItem(
        video: YouTubeVideo,
        audio: YouTubeAudio,
        manual: Boolean = false,
    ): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(video.title)
            .setArtist(video.uploader)
            .setDurationMs(video.durationSeconds * 1000)
            .setArtworkUri(video.thumbnailUrl?.toUri())
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
        return MediaItem.Builder()
            .setMediaId("yt:${video.videoId}")
            .setUri(audio.url)
            .setMediaMetadata(QueueMarkers.metadata(metadata, manual))
            .build()
    }

    fun localMediaItem(downloaded: YtMusicDownloaded, manual: Boolean = false): MediaItem =
        MediaItem.Builder()
            .setMediaId("ytlocal:${downloaded.videoId}")
            .setUri(savedUri(downloaded.filePath))
            .setMediaMetadata(
                QueueMarkers.metadata(
                    MediaMetadata.Builder()
                        .setTitle(downloaded.title)
                        .setArtist(downloaded.artist)
                        .setDurationMs(downloaded.durationSeconds * 1000)
                        .setArtworkUri(downloaded.thumbnailUrl?.toUri())
                        .setIsPlayable(true)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                        .build(),
                    manual,
                ),
            )
            .build()

    /** Resuelve el audio y lo reproduce; reintenta una vez ante un 403 intermitente. */
    suspend fun play(
        controller: MediaController,
        repository: YouTubeRepository,
        video: YouTubeVideo,
    ): Boolean {
        var attempt = 0
        while (true) {
            val audio = repository.resolveAudio(video)
            val started = tryPlay(controller, mediaItem(video, audio))
            if (started) return true
            attempt++
            if (attempt > MAX_RETRIES) return false
        }
    }

    /** Añade la canción a la cola sin cortar la reproducción actual. */
    suspend fun enqueue(
        controller: MediaController,
        repository: YouTubeRepository,
        video: YouTubeVideo,
    ): Boolean {
        val audio = repository.resolveAudio(video)
        return QueueEditor.addManual(controller, listOf(mediaItem(video, audio, manual = true)))
    }

    /** Añade una descarga local a la cola; true si la cola estaba vacía y empieza a sonar. */
    fun enqueueLocal(controller: MediaController, downloaded: YtMusicDownloaded): Boolean =
        QueueEditor.addManual(controller, listOf(localMediaItem(downloaded, manual = true)))

    /** Añade varias descargas locales a la cola; true si la cola estaba vacía y empieza a sonar. */
    fun enqueueAllLocal(controller: MediaController, downloads: List<YtMusicDownloaded>): Boolean {
        if (downloads.isEmpty()) return false
        val items = downloads.map { localMediaItem(it, manual = true) }
        return QueueEditor.addManual(controller, items)
    }

    /** Resuelve todas las canciones en orden, omitiendo las que fallen. */
    suspend fun buildQueue(
        videos: List<YouTubeVideo>,
        repository: YouTubeRepository,
    ): QueueResult {
        val items = mutableListOf<MediaItem>()
        var skipped = 0
        for (video in videos) {
            val audio = try {
                repository.resolveAudio(video)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (audio == null) {
                skipped++
            } else {
                items += mediaItem(video, audio)
            }
        }
        return QueueResult(items, skipped)
    }

    /** Prepara el elemento y espera a que esté listo; false si da error o expira. */
    private suspend fun tryPlay(controller: MediaController, item: MediaItem): Boolean {
        var listener: Player.Listener? = null
        val ready = withTimeoutOrNull(PLAY_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val current = object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            controller.removeListener(this)
                            if (cont.isActive) cont.resume(true)
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        controller.removeListener(this)
                        if (cont.isActive) cont.resume(false)
                    }
                }
                listener = current
                cont.invokeOnCancellation {
                    controller.removeListener(current)
                    runCatching { controller.stop() }
                }
                controller.addListener(current)
                controller.setMediaItem(item)
                controller.prepare()
                controller.play()
            }
        }
        if (ready == null) {
            listener?.let(controller::removeListener)
            return false
        }
        return ready
    }

    private const val MAX_RETRIES = 1
    private const val PLAY_TIMEOUT_MS = 20_000L
}
