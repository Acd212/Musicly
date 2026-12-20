package com.alvaro.musicly.data.cloud

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.R
import com.alvaro.musicly.data.download.DownloadTagger
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.metadata.CoverProcessor
import com.alvaro.musicly.data.metadata.SongFileAccess
import com.alvaro.musicly.util.readLimited
import com.alvaro.musicly.data.network.SafeUrls
import com.alvaro.musicly.data.youtube.YouTubeHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Descarga en primer plano pistas de Google Drive a la carpeta pública de
 * música y las convierte en canciones locales normales (conservando su icono
 * de nube y remapeando favoritos, historial, cola y listas).
 */
class CloudDownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: MusiclyApp
    private val requests = Channel<JobRequest>(Channel.UNLIMITED)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var workerStarted = false
    private var pendingJobs = 0
    private var foregroundStarted = false

    private val coverClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .addNetworkInterceptor(SafeUrls.validatingInterceptor(SafeUrls.COVER_HOSTS))
        .build()

    private sealed interface JobRequest {
        data class Song(val songId: Long) : JobRequest
        data class Folder(val linkId: String, val folderId: String) : JobRequest
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        app = application as MusiclyApp
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DOWNLOAD_SONG -> {
                val songId = intent.getLongExtra(EXTRA_SONG_ID, NO_SONG_ID)
                // Los mediaId de streaming son negativos: no se puede exigir > 0.
                if (songId != NO_SONG_ID) enqueue(JobRequest.Song(songId)) else stopSelf(startId)
            }
            ACTION_DOWNLOAD_FOLDER -> {
                val linkId = intent.getStringExtra(EXTRA_LINK_ID)
                val folderId = intent.getStringExtra(EXTRA_FOLDER_ID)
                if (!linkId.isNullOrBlank() && !folderId.isNullOrBlank()) {
                    enqueue(JobRequest.Folder(linkId, folderId))
                } else {
                    stopSelf(startId)
                }
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun enqueue(request: JobRequest) {
        pendingJobs++
        startForegroundCompat(getString(R.string.cloud_download_preparing))
        if (!workerStarted) {
            workerStarted = true
            scope.launch { worker() }
        }
        requests.trySend(request)
    }

    private suspend fun worker() {
        for (request in requests) {
            try {
                when (request) {
                    is JobRequest.Song -> {
                        val song = app.cloudRepository.songById(request.songId)
                        if (song != null && song.isCloudStreaming) processOne(song)
                    }
                    is JobRequest.Folder -> {
                        val targets = app.cloudRepository.streamingTargets(
                            request.linkId,
                            request.folderId,
                        )
                        for (song in targets) {
                            if (!app.cloudSettings.isReady || !app.networkMonitor.isOnlineNow) break
                            runCatching { processOne(song) }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notifyError(e)
            } finally {
                pendingJobs--
                if (pendingJobs <= 0) {
                    pendingJobs = 0
                    withContext(Dispatchers.Main) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        foregroundStarted = false
                        stopSelf()
                    }
                }
            }
        }
        workerStarted = false
        if (pendingJobs > 0) {
            workerStarted = true
            scope.launch { worker() }
        }
    }

    private suspend fun processOne(song: Song) {
        if (!app.cloudSettings.isReady) throw CloudException(CloudException.Kind.NOT_CONFIGURED)
        if (!app.networkMonitor.isOnlineNow) throw CloudException(CloudException.Kind.OFFLINE)
        val remoteId = song.remoteId ?: throw CloudException(CloudException.Kind.DOWNLOAD_FAILED)
        val existing = app.cloudRepository.findLocalCopy(song.remoteId, song.cloudLinkId)
        if (existing != null) return

        val apiKey = app.cloudSettings.apiKey
        val remoteName = song.remotePath?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() } ?: "${song.title}.${extensionFor(song.mimeType)}"
        val extension = remoteName.substringAfterLast('.', extensionFor(song.mimeType))
        val baseName = remoteName.substringBeforeLast('.').ifBlank { song.title }
        val relativeDir = song.remotePath?.substringBeforeLast('/', "").orEmpty()

        notifyProgress(song.title, 0)
        val tempDir = File(cacheDir, "cloud-downloads").apply { mkdirs() }
        val temp = File(tempDir, "cloud-${song.mediaId}.$extension")
        temp.delete()
        try {
            try {
                app.googleDriveClient.downloadMedia(remoteId, apiKey, temp) { percent ->
                    notifyProgress(song.title, (percent * 0.85f).toInt())
                }
            } catch (e: DriveException) {
                throw e.toCloudException()
            }
            val saver = CloudMediaSaver(this)
            if (saver.freeBytes() < temp.length() + MIN_FREE_AFTER_BYTES) {
                throw IOException(getString(R.string.cloud_download_no_space))
            }
            val cover = fetchCover(song.thumbnailUrl)
            val mime = song.mimeType?.takeIf { it.isNotBlank() } ?: mimeForExtension(extension)
            runCatching {
                DownloadTagger.tag(
                    file = temp,
                    audioMimeType = mime,
                    title = song.title,
                    artist = song.artist,
                    album = song.album,
                    coverBytes = cover,
                )
            }
            if (!app.networkMonitor.isOnlineNow) throw CloudException(CloudException.Kind.OFFLINE)
            val saved = saver.save(temp, relativeDir, baseName, extension, mime)
            // La fila de streaming no trae duración: se toma del archivo ya descargado.
            val durationMs = AudioDuration.of(temp).takeIf { it > 0L } ?: saved.durationMs

            var tagsTitle = song.title
            var tagsArtist = song.artist
            var tagsAlbum = song.album
            var tagsGenre = song.genre
            var tagsYear = song.year
            var tagsTrack = song.trackNumber
            var tagsAlbumId = song.albumId
            val provisional = song.copy(
                mediaId = saved.mediaId,
                contentUri = saved.contentUri,
                filePath = saved.path,
                source = Song.SOURCE_LOCAL,
            )
            runCatching { SongFileAccess.readTags(this, provisional) }.getOrNull()?.let { tag ->
                if (tag.title.isNotBlank()) tagsTitle = tag.title.trim()
                if (tag.artist.isNotBlank()) tagsArtist = tag.artist.trim()
                if (tag.album.isNotBlank()) tagsAlbum = tag.album.trim()
                if (tag.genre.isNotBlank()) tagsGenre = tag.genre.trim()
                tag.year.trim().toIntOrNull()?.takeIf { it > 0 }?.let { tagsYear = it }
                tag.trackNumber.trim().toIntOrNull()?.takeIf { it > 0 }?.let { tagsTrack = it }
            }
            if (tagsArtist.isBlank() || tagsArtist == getString(R.string.unknown_artist)) {
                tagsArtist = song.artist
            }
            if (tagsAlbum.isBlank() || tagsAlbum == getString(R.string.unknown_album)) {
                tagsAlbum = song.album
            }

            val localSong = song.copy(
                mediaId = saved.mediaId,
                title = tagsTitle.ifBlank { song.title },
                artist = tagsArtist.ifBlank { getString(R.string.unknown_artist) },
                album = tagsAlbum.ifBlank { getString(R.string.unknown_album) },
                albumId = tagsAlbumId,
                durationMs = if (durationMs > 0L) durationMs else song.durationMs,
                genre = tagsGenre,
                year = tagsYear,
                trackNumber = tagsTrack,
                contentUri = saved.contentUri,
                filePath = saved.path,
                source = Song.SOURCE_LOCAL,
                cloudAvailable = true,
            )
            app.cloudRepository.replaceWithLocalCopy(song, localSong)
            notifyComplete(song.title)
            mainHandler.post {
                Toast.makeText(
                    this,
                    getString(R.string.cloud_download_done, localSong.title),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        } finally {
            temp.delete()
        }
    }

    private fun fetchCover(url: String?): ByteArray? {
        if (url.isNullOrBlank()) return null
        val safe = SafeUrls.safeOrNull(url, SafeUrls.COVER_HOSTS) ?: return null
        return runCatching {
            val request = Request.Builder()
                .url(safe)
                .header("User-Agent", YouTubeHttp.USER_AGENT)
                .build()
            coverClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                if (body.contentLength() > MAX_COVER_BYTES) return null
                CoverProcessor.process(body.byteStream().readLimited(MAX_COVER_BYTES))
            }
        }.getOrNull()
    }

    private fun extensionFor(mime: String?): String = when {
        mime == null -> "mp3"
        mime.contains("mpeg") -> "mp3"
        mime.contains("mp4") || mime.contains("m4a") -> "m4a"
        mime.contains("flac") -> "flac"
        mime.contains("ogg") -> "ogg"
        mime.contains("opus") -> "opus"
        mime.contains("wav") -> "wav"
        mime.contains("aac") -> "aac"
        else -> "mp3"
    }

    private fun mimeForExtension(extension: String): String = when (extension.lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a", "mp4" -> "audio/mp4"
        "flac" -> "audio/flac"
        "ogg" -> "audio/ogg"
        "opus" -> "audio/opus"
        "wav" -> "audio/wav"
        "aac" -> "audio/aac"
        else -> "audio/mpeg"
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.cloud_download_channel),
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cloud_download)
            .setContentTitle(getString(R.string.cloud_download_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun startForegroundCompat(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    private fun notifyProgress(title: String, percent: Int) {
        if (!foregroundStarted) return
        updateNotification(getString(R.string.cloud_download_progress, title, percent))
    }

    private fun notifyComplete(title: String) {
        updateNotification(getString(R.string.cloud_download_done, title))
    }

    private fun notifyError(error: Throwable) {
        val message = when (error) {
            is CloudException -> when (error.kind) {
                CloudException.Kind.INVALID_KEY -> getString(R.string.cloud_error_invalid_key)
                CloudException.Kind.NOT_PUBLIC_OR_MISSING ->
                    getString(R.string.cloud_error_not_public)
                CloudException.Kind.QUOTA -> getString(R.string.cloud_error_quota)
                CloudException.Kind.OFFLINE -> getString(R.string.cloud_error_offline)
                CloudException.Kind.NOT_CONFIGURED ->
                    getString(R.string.cloud_error_not_configured)
                else -> getString(R.string.cloud_download_failed)
            }
            else -> error.message ?: getString(R.string.cloud_download_failed)
        }
        updateNotification(message)
        mainHandler.post {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "musicly_cloud_download"
        private const val NOTIFICATION_ID = 4202
        private const val ACTION_DOWNLOAD_SONG = "com.alvaro.musicly.action.CLOUD_DOWNLOAD_SONG"
        private const val ACTION_DOWNLOAD_FOLDER = "com.alvaro.musicly.action.CLOUD_DOWNLOAD_FOLDER"
        private const val EXTRA_SONG_ID = "song_id"
        private const val EXTRA_LINK_ID = "link_id"
        private const val EXTRA_FOLDER_ID = "folder_id"
        private const val NO_SONG_ID = Long.MIN_VALUE
        private const val MIN_FREE_AFTER_BYTES = 5L * 1024 * 1024
        private const val MAX_COVER_BYTES = 10L * 1024 * 1024

        fun enqueueSong(context: Context, songId: Long) {
            val intent = Intent(context, CloudDownloadService::class.java)
                .setAction(ACTION_DOWNLOAD_SONG)
                .putExtra(EXTRA_SONG_ID, songId)
            ContextCompat.startForegroundService(context, intent)
        }

        fun enqueueFolder(context: Context, linkId: String, folderId: String) {
            val intent = Intent(context, CloudDownloadService::class.java)
                .setAction(ACTION_DOWNLOAD_FOLDER)
                .putExtra(EXTRA_LINK_ID, linkId)
                .putExtra(EXTRA_FOLDER_ID, folderId)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
