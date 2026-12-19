package com.alvaro.musicly

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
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
import okhttp3.OkHttpClient

class MusiclyApp : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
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

    val metadataRepository: MetadataRepository by lazy { MetadataRepository() }

    val youTubeRepository: YouTubeRepository by lazy { YouTubeRepository() }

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
