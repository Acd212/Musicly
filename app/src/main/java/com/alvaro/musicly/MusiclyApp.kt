package com.alvaro.musicly

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.alvaro.musicly.data.cloud.RemoteStatus
import com.alvaro.musicly.data.download.DownloadRepository
import com.alvaro.musicly.data.local.AppSettings
import com.alvaro.musicly.data.local.BackupManager
import com.alvaro.musicly.data.local.MusicLibraryRepository
import com.alvaro.musicly.data.local.MusiclyDatabase
import com.alvaro.musicly.data.local.PlaylistRepository
import com.alvaro.musicly.data.metadata.AutoMetadataResolver
import com.alvaro.musicly.data.metadata.MetadataRepository
import com.alvaro.musicly.data.network.SafeUrls
import com.alvaro.musicly.data.youtube.YouTubeRepository
import com.alvaro.musicly.data.ytmusic.YtMusicRepository
import com.alvaro.musicly.playback.PlaybackAvailability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

class MusiclyApp : Application(), ImageLoaderFactory {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        // Al recuperar la conexión se reintenta lo que había fallado por red.
        appScope.launch {
            networkMonitor.isOnline.drop(1).collect { online ->
                if (online) PlaybackAvailability.clearAll()
            }
        }
        // Restauración pendiente: debe aplicarse antes de que Room abra la BD.
        // Si Room no consigue abrir la copia restaurada, se recupera la anterior.
        if (BackupManager.applyPendingImport(this)) {
            runCatching { database.openHelper.writableDatabase }
                .onSuccess { BackupManager.confirmPendingImport(this) }
                .onFailure { BackupManager.rollbackPendingImport(this, it) }
        }
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
            when (settings.themeMode) {
                AppSettings.THEME_LIGHT -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                AppSettings.THEME_DARK -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            },
        )
    }

    /** Coil comparte la validación de URLs: solo HTTPS público y hosts conocidos. */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient {
            OkHttpClient.Builder()
                .addNetworkInterceptor(SafeUrls.validatingInterceptor(SafeUrls.COVER_HOSTS))
                .build()
        }
        .build()

    val database: MusiclyDatabase by lazy { MusiclyDatabase.getInstance(this) }

    val libraryRepository: MusicLibraryRepository by lazy {
        MusicLibraryRepository(
            context = this,
            songDao = database.songDao(),
            favoriteDao = database.favoriteDao(),
            historyDao = database.historyDao(),
            queueDao = database.queueDao(),
            settings = settings,
        )
    }

    val playlistRepository: PlaylistRepository by lazy {
        PlaylistRepository(database.playlistDao(), database.songDao())
    }

    val settings: AppSettings by lazy { AppSettings(this) }

    val cloudSettings: com.alvaro.musicly.data.cloud.CloudSettings by lazy {
        com.alvaro.musicly.data.cloud.CloudSettings(this)
    }

    val networkMonitor: com.alvaro.musicly.data.cloud.NetworkMonitor by lazy {
        com.alvaro.musicly.data.cloud.NetworkMonitor(this)
    }

    val googleDriveClient: com.alvaro.musicly.data.cloud.GoogleDriveClient by lazy {
        com.alvaro.musicly.data.cloud.GoogleDriveClient()
    }

    val cloudRepository: com.alvaro.musicly.data.cloud.CloudRepository by lazy {
        com.alvaro.musicly.data.cloud.CloudRepository(
            context = this,
            database = database,
            settings = cloudSettings,
            network = networkMonitor,
            client = googleDriveClient,
        )
    }

    /** Estado combinado de red, ajustes de Nube y fallos temporales de reproducción. */
    val remoteStatus: StateFlow<RemoteStatus> by lazy {
        combine(
            networkMonitor.isOnline,
            cloudSettings.enabled,
            cloudSettings.apiKeyFlow,
            PlaybackAvailability.failedKeys,
        ) { online, enabled, key, failed ->
            RemoteStatus(
                online = online,
                cloudEnabled = enabled,
                hasKey = key.isNotBlank(),
                failedKeys = failed,
            )
        }.stateIn(
            scope = appScope,
            started = SharingStarted.Eagerly,
            initialValue = RemoteStatus(
                online = networkMonitor.isOnlineNow,
                cloudEnabled = cloudSettings.isEnabled,
                hasKey = cloudSettings.apiKey.isNotBlank(),
                failedKeys = PlaybackAvailability.failedKeys.value,
            ),
        )
    }

    val metadataRepository: MetadataRepository by lazy { MetadataRepository() }

    val youTubeRepository: YouTubeRepository by lazy { YouTubeRepository() }

    val ytMusicRepository: YtMusicRepository by lazy { YtMusicRepository(youTube = youTubeRepository) }

    val downloadRepository: DownloadRepository by lazy {
        DownloadRepository(this, database.downloadDao())
    }

    val autoMetadataResolver: AutoMetadataResolver by lazy {
        AutoMetadataResolver(
            context = this,
            libraryRepository = libraryRepository,
            metadataRepository = metadataRepository,
            settings = settings,
        )
    }
}
