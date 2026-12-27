package com.acd212.musicly.playback

import android.content.Context
import android.media.audiofx.LoudnessEnhancer
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/**
 * Efectos de audio del reproductor.
 *
 * - Ecualizador DSP propio ([MusiclyEqAudioProcessor], 10 bandas + preamp)
 *   como `AudioProcessor` de Media3 dentro de la cadena del reproductor; ya
 *   no se usa `android.media.audiofx.Equalizer`. El procesador se crea aquí
 *   y [PlaybackService] lo inyecta en el `DefaultAudioSink`. Estado y
 *   preajustes (integrados y personalizados) persisten como JSON en
 *   `SharedPreferences("playback_effects")`, con migración desde el formato
 *   legado de niveles en milibelios.
 * - Volumen extra 100–200 % con [LoudnessEnhancer] (+6 dB a 200 %), ligado a
 *   la sesión de audio del reproductor (sin cambios respecto a antes).
 *
 * Se mantiene la API histórica (`bandLevel`, `setBandLevel` en milibelios,
 * `bandCenterFrequencyHz`, …) aunque la UI nueva usa la API en dB.
 */
class PlaybackEffects(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    /** Procesador DSP a inyectar en la cadena de audio de ExoPlayer. */
    val audioProcessor = MusiclyEqAudioProcessor()

    private var audioSessionId: Int = 0
    private var loudnessEnhancer: LoudnessEnhancer? = null

    var boostPercent: Int = 100
        private set

    /**
     * El ecualizador DSP propio no depende del hardware: siempre disponible.
     * Se conserva la propiedad por compatibilidad con la UI anterior.
     */
    var equalizerAvailable: Boolean = true
        private set

    var equalizerEnabled: Boolean = false
        private set

    /** Ganancias actuales por banda, en dB (-12..+12). */
    private var bandGainsDb = FloatArray(EqualizerPresets.BAND_COUNT)

    var preampDb: Float = 0f
        private set

    /**
     * Nombre del preajuste activo: uno integrado, uno personalizado guardado
     * o [EqualizerPresets.CUSTOM_NAME] si los valores no coinciden con ninguno.
     */
    var activePresetName: String = EqualizerPresets.FLAT.name
        private set

    private val customPresetsList = mutableListOf<EqPreset>()

    // --- Compatibilidad con la API histórica (milibelios) ---------------------

    val bandCount: Int = EqualizerPresets.BAND_COUNT
    val minBandLevelMb: Int = (EqualizerPresets.MIN_GAIN_DB * 1000).toInt()
    val maxBandLevelMb: Int = (EqualizerPresets.MAX_GAIN_DB * 1000).toInt()

    val isReady: Boolean
        get() = audioSessionId > 0

    init {
        loadState()
        publishToProcessor()
    }

    // --- Sesión de audio / volumen extra (LoudnessEnhancer, sin cambios) ------

    /**
     * Engancha el volumen extra a la sesión de audio del reproductor.
     * Si cambia el id de sesión (nueva salida, nueva pista), se recrea.
     * El ecualizador no necesita la sesión: vive en la cadena de Media3.
     */
    fun attach(sessionId: Int) {
        if (sessionId <= 0) return
        if (sessionId == audioSessionId && loudnessEnhancer != null) return
        releaseEffects()
        audioSessionId = sessionId

        loudnessEnhancer = runCatching { LoudnessEnhancer(sessionId) }
            .onFailure { Log.w(TAG, "LoudnessEnhancer no disponible", it) }
            .getOrNull()
        applyBoost()
    }

    fun setBoostPercent(percent: Int): Boolean {
        val clamped = percent.coerceIn(MIN_BOOST, MAX_BOOST)
        boostPercent = clamped
        return applyBoost()
    }

    fun resetBoost() {
        boostPercent = MIN_BOOST
        applyBoost()
    }

    private fun applyBoost(): Boolean {
        val enhancer = loudnessEnhancer ?: return false
        return runCatching {
            val gainMb = ((boostPercent - MIN_BOOST) * MAX_GAIN_MB /
                (MAX_BOOST - MIN_BOOST)).coerceAtLeast(0)
            if (gainMb == 0) {
                enhancer.setTargetGain(0)
                enhancer.enabled = false
            } else {
                enhancer.setTargetGain(gainMb)
                enhancer.enabled = true
            }
        }.onFailure { Log.w(TAG, "No se pudo aplicar volumen extra", it) }.isSuccess
    }

    // --- Ecualizador: API histórica en milibelios -----------------------------

    fun bandLevel(index: Int): Int =
        (bandGainsDb.getOrElse(index) { 0f } * 1000f).roundToInt()

    fun bandCenterFrequencyHz(index: Int): Int =
        EqualizerPresets.BAND_FREQUENCIES_HZ.getOrElse(index) { 0 }

    fun setBandLevel(index: Int, levelMb: Int): Boolean =
        setBandGainDb(index, levelMb / 1000f)

    // --- Ecualizador: API en dB y preajustes ----------------------------------

    fun bandGainDb(index: Int): Float = bandGainsDb.getOrElse(index) { 0f }

    fun setBandGainDb(index: Int, gainDb: Float): Boolean {
        if (index !in bandGainsDb.indices) return false
        synchronized(lock) {
            bandGainsDb[index] =
                gainDb.coerceIn(EqualizerPresets.MIN_GAIN_DB, EqualizerPresets.MAX_GAIN_DB)
            onManualChangeLocked()
        }
        return true
    }

    fun setPreampDb(preampDbValue: Float): Boolean {
        synchronized(lock) {
            preampDb = EqualizerPresets.sanitizePreamp(preampDbValue)
            onManualChangeLocked()
        }
        return true
    }

    fun setEqualizerEnabled(enabled: Boolean): Boolean {
        synchronized(lock) {
            equalizerEnabled = enabled
            persistStateLocked()
            publishToProcessor()
        }
        return true
    }

    /** Aplica un preajuste (integrado o personalizado) tal cual. */
    fun applyPreset(preset: EqPreset): Boolean {
        synchronized(lock) {
            bandGainsDb = EqualizerPresets.sanitizeBands(preset.bandsDb.toFloatArray())
            preampDb = EqualizerPresets.sanitizePreamp(preset.preampDb)
            activePresetName = preset.name
            persistStateLocked()
            publishToProcessor()
        }
        return true
    }

    /**
     * Guarda (o sobrescribe) un preajuste personalizado con el nombre dado y
     * los valores actuales. Devuelve false si el nombre está vacío o coincide
     * con un preajuste integrado (esos no se pueden sobrescribir).
     */
    fun saveCustomPreset(name: String): Boolean {
        val trimmed = name.trim().take(MAX_PRESET_NAME_LENGTH)
        if (trimmed.isEmpty()) return false
        synchronized(lock) {
            if (EqualizerPresets.BUILT_IN.any { it.name.equals(trimmed, ignoreCase = true) }) {
                return false
            }
            val preset = EqPreset(
                name = trimmed,
                bandsDb = bandGainsDb.toList(),
                preampDb = preampDb,
                builtIn = false,
            )
            val existingIndex = customPresetsList.indexOfFirst {
                it.name.equals(trimmed, ignoreCase = true)
            }
            if (existingIndex >= 0) {
                customPresetsList[existingIndex] = preset
            } else {
                customPresetsList += preset
            }
            activePresetName = trimmed
            persistCustomPresetsLocked()
            persistStateLocked()
        }
        return true
    }

    /** Borra un preajuste personalizado por nombre. Los integrados no se tocan. */
    fun deleteCustomPreset(name: String): Boolean {
        synchronized(lock) {
            val removed = customPresetsList.removeAll {
                it.name.equals(name, ignoreCase = true)
            }
            if (!removed) return false
            if (activePresetName.equals(name, ignoreCase = true)) {
                activePresetName = resolvePresetNameLocked()
            }
            persistCustomPresetsLocked()
            persistStateLocked()
        }
        return true
    }

    fun customPresets(): List<EqPreset> = synchronized(lock) { customPresetsList.toList() }

    fun allPresets(): List<EqPreset> =
        synchronized(lock) { EqualizerPresets.BUILT_IN + customPresetsList }

    fun isCustomPreset(name: String): Boolean =
        synchronized(lock) {
            customPresetsList.any { it.name.equals(name, ignoreCase = true) }
        }

    /**
     * Restablece bandas y preamp a plano (preajuste Flat). No cambia si el
     * ecualizador está activado o desactivado.
     */
    fun resetEqualizer(): Boolean = applyPreset(EqualizerPresets.FLAT)

    // --- Interno ----------------------------------------------------------------

    /**
     * Tras un cambio manual: el nombre pasa a ser el preajuste coincidente
     * (integrado o personalizado) o "Personalizado" si no hay coincidencia.
     * Llamar con [lock] adquirido.
     */
    private fun onManualChangeLocked() {
        activePresetName = resolvePresetNameLocked()
        persistStateLocked()
        publishToProcessor()
    }

    private fun resolvePresetNameLocked(): String {
        val candidates = EqualizerPresets.BUILT_IN + customPresetsList
        return EqualizerPresets.matchingPreset(bandGainsDb, preampDb, candidates)?.name
            ?: EqualizerPresets.CUSTOM_NAME
    }

    private fun publishToProcessor() {
        audioProcessor.updateParameters(bandGainsDb, preampDb, equalizerEnabled)
    }

    // --- Ciclo de vida -----------------------------------------------------------

    fun release() {
        releaseEffects()
        audioSessionId = 0
    }

    private fun releaseEffects() {
        loudnessEnhancer?.let { runCatching { it.release() } }
        loudnessEnhancer = null
    }

    // --- Persistencia (JSON) -----------------------------------------------------

    @Serializable
    private data class PersistedState(
        val bandsDb: List<Float>,
        val preampDb: Float = 0f,
        val enabled: Boolean = false,
        val presetName: String? = null,
    )

    private fun loadState() {
        synchronized(lock) {
            customPresetsList += loadCustomPresets()
            equalizerEnabled = prefs.getBoolean(KEY_EQ_ENABLED, false)

            val stateJson = prefs.getString(KEY_EQ_STATE, null)
            val state = stateJson?.let { raw ->
                runCatching { json.decodeFromString(PersistedState.serializer(), raw) }
                    .onFailure { Log.w(TAG, "Estado de ecualizador ilegible, se ignora", it) }
                    .getOrNull()
            }
            if (state != null) {
                bandGainsDb = EqualizerPresets.sanitizeBands(state.bandsDb.toFloatArray())
                preampDb = EqualizerPresets.sanitizePreamp(state.preampDb)
                equalizerEnabled = state.enabled
                activePresetName = state.presetName ?: resolvePresetNameLocked()
                return
            }

            // Migración desde el formato legado: niveles en milibelios
            // separados por comas (número de bandas dependiente del dispositivo).
            val legacy = prefs.getString(KEY_LEGACY_BAND_LEVELS, null)
                ?.split(',')
                ?.mapNotNull { it.trim().toIntOrNull() }
                .orEmpty()
            if (legacy.isNotEmpty()) {
                bandGainsDb = FloatArray(EqualizerPresets.BAND_COUNT) { index ->
                    val mb = legacy.getOrElse(index) { 0 }
                    (mb / 1000f).coerceIn(
                        EqualizerPresets.MIN_GAIN_DB,
                        EqualizerPresets.MAX_GAIN_DB,
                    )
                }
            }
            preampDb = 0f
            activePresetName = resolvePresetNameLocked()
        }
    }

    private fun loadCustomPresets(): List<EqPreset> {
        val raw = prefs.getString(KEY_CUSTOM_PRESETS, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(EqPreset.serializer()), raw)
        }.onFailure { Log.w(TAG, "Preajustes personalizados ilegibles, se ignoran", it) }
            .getOrNull()
            .orEmpty()
            .filter { it.bandsDb.size == EqualizerPresets.BAND_COUNT && it.name.isNotBlank() }
            .map { preset ->
                preset.copy(bandsDb = EqualizerPresets.sanitizeBands(preset.bandsDb))
            }
    }

    private fun persistStateLocked() {
        val state = PersistedState(
            bandsDb = bandGainsDb.toList(),
            preampDb = preampDb,
            enabled = equalizerEnabled,
            presetName = activePresetName,
        )
        prefs.edit()
            .putString(KEY_EQ_STATE, json.encodeToString(PersistedState.serializer(), state))
            // Espejo legado por si otra versión de la app lee la clave antigua.
            .putBoolean(KEY_EQ_ENABLED, equalizerEnabled)
            .apply()
    }

    private fun persistCustomPresetsLocked() {
        prefs.edit()
            .putString(
                KEY_CUSTOM_PRESETS,
                json.encodeToString(
                    ListSerializer(EqPreset.serializer()),
                    customPresetsList.toList(),
                ),
            )
            .apply()
    }

    companion object {
        private const val TAG = "PlaybackEffects"
        private const val PREFS_NAME = "playback_effects"
        private const val KEY_EQ_ENABLED = "eq_enabled"
        private const val KEY_LEGACY_BAND_LEVELS = "eq_band_levels"
        private const val KEY_EQ_STATE = "eq_state_json"
        private const val KEY_CUSTOM_PRESETS = "eq_custom_presets_json"
        private const val MAX_PRESET_NAME_LENGTH = 40
        const val MIN_BOOST = 100
        const val MAX_BOOST = 200
        private const val MAX_GAIN_MB = 6000 // +6 dB
    }
}
