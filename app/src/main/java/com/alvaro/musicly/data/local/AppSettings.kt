package com.alvaro.musicly.data.local

import android.content.Context
import android.content.SharedPreferences

/** Ajustes persistidos de la app. */
class AppSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Interruptor “Buscar metadatos automáticamente”; activado por defecto. */
    var autoMetadataEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_METADATA, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_METADATA, value).apply()
        }

    /** URI de árbol SAF con permiso persistente sobre la carpeta de la microSD. */
    var sdTreeUri: String?
        get() = prefs.getString(KEY_SD_TREE_URI, null)
        set(value) {
            prefs.edit().putString(KEY_SD_TREE_URI, value).apply()
        }

    /** Duración mínima (segundos) para incluir una pista en la biblioteca; 0 = sin filtro. */
    var minDurationSec: Int
        get() = prefs.getInt(KEY_MIN_DURATION_SEC, DEFAULT_MIN_DURATION_SEC)
        set(value) {
            prefs.edit().putInt(KEY_MIN_DURATION_SEC, value.coerceAtLeast(0)).apply()
        }

    /** Tamaño mínimo (KB) para incluir una pista en la biblioteca; 0 = sin filtro. */
    var minSizeKb: Int
        get() = prefs.getInt(KEY_MIN_SIZE_KB, DEFAULT_MIN_SIZE_KB)
        set(value) {
            prefs.edit().putInt(KEY_MIN_SIZE_KB, value.coerceAtLeast(0)).apply()
        }

    /** URIs de árbol SAF de las carpetas elegidas manualmente; vacío = todas. */
    var songFolderUris: List<String>
        get() = prefs.getStringSet(KEY_SONG_FOLDERS, emptySet())?.toList().orEmpty()
        set(value) {
            prefs.edit().putStringSet(KEY_SONG_FOLDERS, value.toSet()).apply()
        }

    /** Formato de descarga por defecto (F4): MP3 convertido o audio original. */
    var downloadFormat: String
        get() = prefs.getString(KEY_DOWNLOAD_FORMAT, FORMAT_MP3) ?: FORMAT_MP3
        set(value) {
            prefs.edit().putString(KEY_DOWNLOAD_FORMAT, value).apply()
        }

    /** Bitrate MP3 por defecto para las descargas. */
    var downloadBitrateKbps: Int
        get() = prefs.getInt(KEY_DOWNLOAD_BITRATE, DEFAULT_BITRATE_KBPS)
        set(value) {
            prefs.edit().putInt(KEY_DOWNLOAD_BITRATE, value).apply()
        }

    /** Descargar solo con Wi-Fi. */
    var downloadWifiOnly: Boolean
        get() = prefs.getBoolean(KEY_DOWNLOAD_WIFI_ONLY, false)
        set(value) {
            prefs.edit().putBoolean(KEY_DOWNLOAD_WIFI_ONLY, value).apply()
        }

    /** Guardar las descargas en la microSD (requiere permiso de árbol SAF). */
    var downloadToSd: Boolean
        get() = prefs.getBoolean(KEY_DOWNLOAD_TO_SD, false)
        set(value) {
            prefs.edit().putBoolean(KEY_DOWNLOAD_TO_SD, value).apply()
        }

    /** Tema de la interfaz: system, light o dark. */
    var themeMode: String
        get() = prefs.getString(KEY_THEME_MODE, THEME_SYSTEM) ?: THEME_SYSTEM
        set(value) {
            prefs.edit().putString(KEY_THEME_MODE, value).apply()
        }

    /** True si ya se mostró el diálogo inicial de “Acceso a todos los archivos”. */
    var allFilesPromptShown: Boolean
        get() = prefs.getBoolean(KEY_ALL_FILES_PROMPT, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ALL_FILES_PROMPT, value).apply()
        }

    /** Vista de la biblioteca de canciones: lista o tarjetas. */
    var libraryViewMode: String
        get() = prefs.getString(KEY_LIBRARY_VIEW, VIEW_LIST) ?: VIEW_LIST
        set(value) {
            prefs.edit().putString(KEY_LIBRARY_VIEW, value).apply()
        }

    /** Color de acento del tema (violet, blue, green, amber, pink o teal). */
    var accentColor: String
        get() = prefs.getString(KEY_ACCENT, ACCENT_VIOLET) ?: ACCENT_VIOLET
        set(value) {
            prefs.edit().putString(KEY_ACCENT, value).apply()
        }

    /** Descargas que pueden avanzar a la vez (1-4). */
    var downloadConcurrency: Int
        get() = prefs.getInt(KEY_DOWNLOAD_CONCURRENCY, DEFAULT_DOWNLOAD_CONCURRENCY).coerceIn(1, 4)
        set(value) {
            prefs.edit().putInt(KEY_DOWNLOAD_CONCURRENCY, value.coerceIn(1, 4)).apply()
        }

    /** Fondo difuminado con la carátula en “Ahora suena”; activado por defecto. */
    var nowPlayingBlurBackground: Boolean
        get() = prefs.getBoolean(KEY_NP_BLUR, true)
        set(value) {
            prefs.edit().putBoolean(KEY_NP_BLUR, value).apply()
        }

    companion object {
        const val DEFAULT_MIN_DURATION_SEC = 30
        const val DEFAULT_MIN_SIZE_KB = 500
        const val DEFAULT_BITRATE_KBPS = 192
        const val DEFAULT_DOWNLOAD_CONCURRENCY = 2
        const val FORMAT_MP3 = "MP3"
        const val FORMAT_ORIGINAL = "ORIGINAL"
        const val VIEW_LIST = "list"
        const val VIEW_CARDS = "cards"
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        const val ACCENT_VIOLET = "violet"
        private const val PREFS_NAME = "musicly_settings"
        private const val KEY_AUTO_METADATA = "auto_metadata_enabled"
        private const val KEY_SD_TREE_URI = "sd_tree_uri"
        private const val KEY_MIN_DURATION_SEC = "min_duration_sec"
        private const val KEY_MIN_SIZE_KB = "min_size_kb"
        private const val KEY_SONG_FOLDERS = "song_folder_uris"
        private const val KEY_DOWNLOAD_FORMAT = "download_format"
        private const val KEY_DOWNLOAD_BITRATE = "download_bitrate"
        private const val KEY_DOWNLOAD_WIFI_ONLY = "download_wifi_only"
        private const val KEY_DOWNLOAD_TO_SD = "download_to_sd"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_ALL_FILES_PROMPT = "all_files_prompt_shown"
        private const val KEY_LIBRARY_VIEW = "library_view_mode"
        private const val KEY_ACCENT = "accent_color"
        private const val KEY_DOWNLOAD_CONCURRENCY = "download_concurrency"
        private const val KEY_NP_BLUR = "now_playing_blur_background"
    }
}
