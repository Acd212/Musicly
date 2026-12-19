package com.alvaro.musicly.data.cloud

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Ajustes de la nube en un SharedPreferences propio (no se incluye en las
 * copias de seguridad ni se registra en logs). La clave de API es personal.
 */
class CloudSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _apiKey = MutableStateFlow(prefs.getString(KEY_API_KEY, "").orEmpty().trim())
    val apiKeyFlow: StateFlow<String> = _apiKey.asStateFlow()

    private val _ready = MutableStateFlow(_enabled.value && _apiKey.value.isNotBlank())
    /** Nube activada y con clave: único estado en el que se permite red. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    var isEnabled: Boolean
        get() = _enabled.value
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
            _enabled.value = value
            _ready.value = value && _apiKey.value.isNotBlank()
        }

    var apiKey: String
        get() = _apiKey.value
        set(value) {
            val clean = value.trim()
            prefs.edit().putString(KEY_API_KEY, clean).apply()
            _apiKey.value = clean
            _ready.value = _enabled.value && clean.isNotBlank()
        }

    val isReady: Boolean get() = _ready.value

    companion object {
        private const val PREFS_NAME = "musicly_cloud"
        private const val KEY_ENABLED = "cloud_enabled"
        private const val KEY_API_KEY = "drive_api_key"
    }
}
