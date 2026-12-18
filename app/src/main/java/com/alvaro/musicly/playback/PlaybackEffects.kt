package com.alvaro.musicly.playback

import android.content.Context
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.util.Log

/**
 * Efectos de audio ligados a la sesión del reproductor.
 *
 * - Volumen extra 100–200 % con LoudnessEnhancer (+6 dB a 200 %).
 * - Ecualizador del dispositivo (si existe), con niveles persistidos.
 */
class PlaybackEffects(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var audioSessionId: Int = 0
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var equalizer: Equalizer? = null

    var boostPercent: Int = 100
        private set

    var equalizerAvailable: Boolean = false
        private set

    var equalizerEnabled: Boolean = false
        private set

    var bandCount: Int = 0
        private set
    var minBandLevelMb: Int = -1500
        private set
    var maxBandLevelMb: Int = 1500
        private set

    private var bandLevels: IntArray = IntArray(0)

    val isReady: Boolean
        get() = audioSessionId > 0

    /**
     * Engancha los efectos a la sesión de audio del reproductor.
     * Si cambia el id de sesión (nueva salida, nueva pista), se recrean.
     */
    fun attach(sessionId: Int) {
        if (sessionId <= 0) return
        if (sessionId == audioSessionId && (loudnessEnhancer != null || equalizer != null)) return
        releaseEffects()
        audioSessionId = sessionId

        loudnessEnhancer = runCatching { LoudnessEnhancer(sessionId) }
            .onFailure { Log.w(TAG, "LoudnessEnhancer no disponible", it) }
            .getOrNull()
        applyBoost()

        createEqualizer(sessionId)
    }

    private fun createEqualizer(sessionId: Int) {
        val eq = runCatching { Equalizer(0, sessionId) }.getOrNull()
        if (eq == null) {
            equalizerAvailable = false
            return
        }
        val count = runCatching { eq.numberOfBands.toInt() }.getOrDefault(0)
        val range = runCatching { eq.bandLevelRange }.getOrNull()
        if (count <= 0 || range == null || range.size < 2) {
            runCatching { eq.release() }
            equalizerAvailable = false
            return
        }

        equalizer = eq
        bandCount = count
        minBandLevelMb = range[0].toInt()
        maxBandLevelMb = range[1].toInt()
        equalizerEnabled = prefs.getBoolean(KEY_EQ_ENABLED, false)

        val saved = prefs.getString(KEY_BAND_LEVELS, null)
            ?.split(',')
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?.takeIf { it.size == count }
        bandLevels = IntArray(count) { index ->
            (saved?.get(index) ?: 0).coerceIn(minBandLevelMb, maxBandLevelMb)
        }
        equalizerAvailable = true
        applyEqualizer()
    }

    // --- Volumen extra -------------------------------------------------------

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

    // --- Ecualizador ---------------------------------------------------------

    fun setEqualizerEnabled(enabled: Boolean): Boolean {
        equalizerEnabled = enabled
        prefs.edit().putBoolean(KEY_EQ_ENABLED, enabled).apply()
        return applyEqualizer()
    }

    fun bandLevel(index: Int): Int = bandLevels.getOrElse(index) { 0 }

    fun bandCenterFrequencyHz(index: Int): Int {
        val eq = equalizer ?: return 0
        return runCatching { eq.getCenterFreq(index.toShort()) / 1000 }.getOrDefault(0)
    }

    fun setBandLevel(index: Int, levelMb: Int): Boolean {
        if (index !in bandLevels.indices) return false
        bandLevels[index] = levelMb.coerceIn(minBandLevelMb, maxBandLevelMb)
        persistBandLevels()
        return applyEqualizer()
    }

    fun resetEqualizer(): Boolean {
        for (i in bandLevels.indices) bandLevels[i] = 0
        persistBandLevels()
        return applyEqualizer()
    }

    private fun persistBandLevels() {
        prefs.edit().putString(KEY_BAND_LEVELS, bandLevels.joinToString(",")).apply()
    }

    private fun applyEqualizer(): Boolean {
        val eq = equalizer ?: return false
        return runCatching {
            for (i in bandLevels.indices) {
                eq.setBandLevel(i.toShort(), bandLevels[i].toShort())
            }
            eq.enabled = equalizerEnabled
        }.onFailure { Log.w(TAG, "No se pudo aplicar ecualizador", it) }.isSuccess
    }

    // --- Ciclo de vida -------------------------------------------------------

    fun release() {
        releaseEffects()
        audioSessionId = 0
    }

    private fun releaseEffects() {
        equalizer?.let { runCatching { it.release() } }
        equalizer = null
        equalizerAvailable = false
        loudnessEnhancer?.let { runCatching { it.release() } }
        loudnessEnhancer = null
    }

    companion object {
        private const val TAG = "PlaybackEffects"
        private const val PREFS_NAME = "playback_effects"
        private const val KEY_EQ_ENABLED = "eq_enabled"
        private const val KEY_BAND_LEVELS = "eq_band_levels"
        const val MIN_BOOST = 100
        const val MAX_BOOST = 200
        private const val MAX_GAIN_MB = 6000 // +6 dB
    }
}
