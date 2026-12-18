package com.alvaro.musicly.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.alvaro.musicly.DownloadsActivity
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.R
import com.alvaro.musicly.data.local.AppSettings
import com.alvaro.musicly.data.local.StorageAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

/** Procesa la cola de descargas en primer plano con notificación de progreso. */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var dao: DownloadDao
    private lateinit var settings: AppSettings
    private lateinit var processor: DownloadProcessor
    private var queueJob: Job? = null
    private var itemJob: Job? = null
    private var currentId: Long? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundStarted = false
    private var waitingForWifi = false
    private var pauseRequested = false
    private var wifiGate: ((Boolean) -> Unit)? = null

    private val cancelReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val id = intent?.getLongExtra(EXTRA_ID, -1L) ?: return
            scope.launch { cancelItem(id) }
        }
    }

    private val pauseReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val id = intent?.getLongExtra(EXTRA_ID, ID_ALL) ?: ID_ALL
            pauseRequested = true
            // Si se está esperando Wi-Fi, se corta la espera (los pendientes quedan en espera).
            wifiGate?.invoke(false)
            if (id == ID_ALL || id == currentId) itemJob?.cancel()
            scope.launch {
                dao.pausePending()
                updateNotification(null)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as MusiclyApp
        dao = app.database.downloadDao()
        settings = app.settings
        processor = DownloadProcessor(
            context = this,
            dao = dao,
            youTubeRepository = app.youTubeRepository,
            downloader = AudioDownloader(),
            converter = Mp3Converter(),
            mediaSaver = MediaSaver(this, settings, StorageAccess(this)),
            onNotification = ::updateNotification,
        )
        createChannel()
        ContextCompat.registerReceiver(
            this,
            cancelReceiver,
            IntentFilter(ACTION_CANCEL),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            this,
            pauseReceiver,
            IntentFilter(ACTION_PAUSE),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat(buildNotification(null))
        startQueue()
        return START_NOT_STICKY
    }

    private fun startQueue() {
        if (queueJob?.isActive == true) return
        queueJob = scope.launch {
            dao.resetInterrupted()
            acquireWakeLock()
            try {
                while (isActive) {
                    if (dao.pendingCount() == 0) break
                    if (settings.downloadWifiOnly && !isOnWifi()) {
                        waitingForWifi = true
                        updateNotification(null)
                        releaseWakeLock()
                        val wifi = withTimeoutOrNull(WIFI_WAIT_TIMEOUT_MS) { awaitWifi() } ?: false
                        waitingForWifi = false
                        if (!wifi || !isActive) break
                        acquireWakeLock()
                    }
                    val item = dao.nextPending() ?: break
                    currentId = item.id
                    pauseRequested = false
                    itemJob = launch { processItem(item) }
                    itemJob?.join()
                }
            } finally {
                releaseWakeLock()
                withContext(NonCancellable) {
                    if (foregroundStarted) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        foregroundStarted = false
                    }
                    stopSelf()
                }
            }
        }
    }

    /**
     * Espera a que haya una red Wi-Fi activa. Devuelve true al conectarse y
     * false si se cancela (pausa del usuario o cierre del servicio).
     */
    private suspend fun awaitWifi(): Boolean = suspendCancellableCoroutine { cont ->
        val manager = getSystemService(ConnectivityManager::class.java)
        if (manager == null) {
            cont.resume(true)
            return@suspendCancellableCoroutine
        }
        var callback: ConnectivityManager.NetworkCallback? = null
        fun finish(connected: Boolean) {
            if (!cont.isActive) return
            callback?.let { runCatching { manager.unregisterNetworkCallback(it) } }
            wifiGate = null
            cont.resume(connected)
        }
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) finish(true)
            }
        }
        callback = networkCallback
        manager.registerDefaultNetworkCallback(networkCallback)
        wifiGate = { connected -> finish(connected) }
        cont.invokeOnCancellation {
            runCatching { manager.unregisterNetworkCallback(networkCallback) }
            wifiGate = null
        }
    }

    private suspend fun processItem(item: DownloadItem) {
        val coroutineContext = currentCoroutineContext()
        try {
            processor.process(item) { coroutineContext.ensureActive() }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                dao.byId(item.id)?.let { current ->
                    if (current.status.isActive()) {
                        if (pauseRequested) {
                            dao.update(current.copy(status = DownloadStatus.PAUSED, error = null))
                        } else {
                            dao.update(current.copy(status = DownloadStatus.CANCELLED))
                            deletePartials(item.id)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            dao.byId(item.id)?.let { current ->
                dao.update(
                    current.copy(
                        status = DownloadStatus.FAILED,
                        error = e.message ?: e.javaClass.simpleName,
                    ),
                )
            }
        } finally {
            currentId = null
            pauseRequested = false
            val current = dao.byId(item.id)
            if (current != null) updateNotification(current)
            if (current?.status == DownloadStatus.COMPLETED) refreshLibraryAndMetadata()
        }
    }

    /**
     * Tras completar una descarga: reescanea la biblioteca (el archivo ya está
     * en MediaStore) y lanza la búsqueda automática de metadatos si procede.
     */
    private suspend fun refreshLibraryAndMetadata() {
        runCatching {
            val app = application as MusiclyApp
            val result = app.libraryRepository.scan()
            android.util.Log.i(
                "MusiclyDownload",
                "Biblioteca tras descarga: ${result.total} canciones, ${result.newSongs.size} nuevas",
            )
            if (result.newSongs.isNotEmpty()) {
                app.autoMetadataResolver.launchResolve(result.newSongs)
            }
        }.onFailure {
            android.util.Log.w("MusiclyDownload", "Sin refresco de biblioteca: ${it.message}")
        }
    }

    /** Borra los temporales/parciales de una descarga cancelada. */
    private fun deletePartials(id: Long) {
        File(cacheDir, "downloads")
            .listFiles { file -> file.name.startsWith("download-$id.") }
            ?.forEach { it.delete() }
    }

    private suspend fun cancelItem(id: Long) {
        if (currentId == id) {
            itemJob?.cancel()
        } else {
            dao.cancelPending(id)
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        foregroundStarted = true
    }

    private fun updateNotification(item: DownloadItem?) {
        if (!foregroundStarted) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(item))
    }

    private fun buildNotification(item: DownloadItem?): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, DownloadsActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getBroadcast(
            this,
            1,
            Intent(ACTION_CANCEL)
                .setPackage(packageName)
                .putExtra(EXTRA_ID, item?.id ?: -1L),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = item?.title
            ?: if (waitingForWifi) getString(R.string.downloads_waiting_wifi)
            else getString(R.string.downloads_preparing)
        val text = item?.let { DownloadStatusFormatter.format(this, it) }
            ?: if (waitingForWifi) getString(R.string.download_wifi_required) else ""
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (item != null && item.status.isActive()) {
            builder.setProgress(100, item.progress, false)
            builder.addAction(
                R.drawable.ic_close,
                getString(R.string.cancel),
                cancelIntent,
            )
        }
        return builder.build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.downloads_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun isOnWifi(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val powerManager = getSystemService(PowerManager::class.java) ?: return
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "Musicly:downloads",
        ).apply {
            setReferenceCounted(false)
            acquire(30 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(cancelReceiver) }
        runCatching { unregisterReceiver(pauseReceiver) }
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 42
        private const val WIFI_WAIT_TIMEOUT_MS = 10 * 60 * 1000L
        const val ACTION_CANCEL = "com.alvaro.musicly.action.CANCEL_DOWNLOAD"
        const val ACTION_PAUSE = "com.alvaro.musicly.action.PAUSE_DOWNLOAD"
        const val ID_ALL = -1L
        private const val EXTRA_ID = "download_id"

        fun start(context: Context) {
            val intent = Intent(context, DownloadService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        /** Cancela la descarga activa (si la hay) mediante el receptor del servicio. */
        fun cancelActive(context: Context, id: Long) {
            context.sendBroadcast(
                Intent(ACTION_CANCEL).setPackage(context.packageName).putExtra(EXTRA_ID, id),
            )
        }

        /** Pausa la descarga activa indicada (o todas con [ID_ALL]). */
        fun pauseActive(context: Context, id: Long) {
            context.sendBroadcast(
                Intent(ACTION_PAUSE).setPackage(context.packageName).putExtra(EXTRA_ID, id),
            )
        }
    }
}
