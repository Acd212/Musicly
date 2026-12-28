package com.acd212.musicly.data.cloud

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Ajustes de la nube. La clave de API se guarda cifrada en reposo con
 * EncryptedSharedPreferences; el resto en un SharedPreferences propio (no se
 * incluye en las copias de seguridad ni se registra en logs). La clave de API
 * es personal.
 */
class CloudSettings(context: Context) {

    private val appContext: Context = context.applicationContext

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Almacén cifrado; null si el Keystore falla (la clave queda solo en memoria). */
    private val securePrefs: SharedPreferences? = runCatching {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            SECURE_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.onFailure {
        Log.w(TAG, "Almacén cifrado no disponible; la API key quedará solo en memoria", it)
    }.getOrNull()

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _apiKey = MutableStateFlow(loadApiKey())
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
            persistApiKey(clean)
            _apiKey.value = clean
            _ready.value = _enabled.value && clean.isNotBlank()
        }

    val isReady: Boolean get() = _ready.value

    /**
     * Lee la clave: primero del almacén cifrado y, si existe todavía en claro en
     * las preferencias antiguas, la migra (copia cifrada y borra el original).
     * Si el almacén cifrado no está disponible, no migra ni escribe en claro y
     * devuelve vacío para no filtrar la clave desde disco.
     */
    private fun loadApiKey(): String {
        val secure = securePrefs
        val plain = prefs.getString(KEY_API_KEY, null)

        if (secure == null) {
            if (!plain.isNullOrEmpty()) {
                Log.w(TAG, "Almacén cifrado no disponible; se ignora la API key en claro")
            }
            return ""
        }

        val stored = secure.getString(KEY_API_KEY, null).orEmpty()
        if (!plain.isNullOrEmpty()) {
            if (stored.isEmpty()) {
                val clean = plain.trim()
                val saved = runCatching {
                    secure.edit().putString(KEY_API_KEY, clean).commit()
                }.onFailure {
                    Log.w(TAG, "No se pudo migrar la API key al almacén cifrado", it)
                }.getOrDefault(false)
                if (saved) {
                    prefs.edit().remove(KEY_API_KEY).apply()
                }
                return clean
            }
            // Ya había una cifrada: se descarta la copia en claro antigua.
            prefs.edit().remove(KEY_API_KEY).apply()
        }
        return stored.trim()
    }

    private fun persistApiKey(clean: String) {
        val secure = securePrefs
        if (secure == null) {
            Log.w(TAG, "Almacén cifrado no disponible; la API key solo se mantiene en memoria")
            return
        }
        runCatching {
            if (clean.isEmpty()) {
                secure.edit().remove(KEY_API_KEY).apply()
            } else {
                secure.edit().putString(KEY_API_KEY, clean).apply()
            }
        }.onFailure {
            Log.w(TAG, "No se pudo cifrar la API key; queda solo en memoria", it)
        }
    }

    companion object {
        private const val TAG = "CloudSettings"
        private const val PREFS_NAME = "musicly_cloud"
        private const val SECURE_PREFS_NAME = "musicly_cloud_secure"
        private const val KEY_ENABLED = "cloud_enabled"
        private const val KEY_API_KEY = "drive_api_key"
    }
}
