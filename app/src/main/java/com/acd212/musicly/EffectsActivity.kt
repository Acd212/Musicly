package com.acd212.musicly

import android.content.ComponentName
import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import com.acd212.musicly.ui.common.BaseActivity
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.acd212.musicly.databinding.ActivityEffectsBinding
import com.acd212.musicly.databinding.DialogEditTextBinding
import com.acd212.musicly.playback.EqualizerPresets
import com.acd212.musicly.playback.EqPreset
import com.acd212.musicly.playback.PlaybackEffects
import com.acd212.musicly.playback.PlaybackService
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale
import kotlin.math.roundToInt

class EffectsActivity : BaseActivity() {

    private lateinit var binding: ActivityEffectsBinding
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private var service: PlaybackService? = null
    private var effects: PlaybackEffects? = null
    private val bandSliders = mutableListOf<Slider>()
    private val bandValueViews = mutableListOf<TextView>()
    private var currentPresets: List<EqPreset> = emptyList()

    /** Evita bucles al refrescar la UI: los listeners no actúan mientras se actualiza programáticamente. */
    private var updatingUi = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEffectsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.boostValue.text = formatBoost(PlaybackEffects.MIN_BOOST)
        binding.boostSlider.addOnChangeListener { _, value, fromUser ->
            binding.boostValue.text = formatBoost(value.toInt())
            if (fromUser) service?.effects()?.setBoostPercent(value.toInt())
        }
        binding.eqSwitch.setOnCheckedChangeListener { _, checked ->
            if (!updatingUi) {
                effects?.setEqualizerEnabled(checked)
                updateEqControlsEnabled(checked)
            }
        }
        binding.eqPreampSlider.addOnChangeListener { _, value, fromUser ->
            binding.eqPreampValue.text = formatDb(value)
            if (fromUser && !updatingUi) {
                val fx = effects ?: return@addOnChangeListener
                fx.setPreampDb(value)
                syncActivePresetLabel(fx)
            }
        }
        binding.eqPresetDropdown.setOnItemClickListener { _, _, position, _ ->
            if (updatingUi) return@setOnItemClickListener
            val fx = effects ?: return@setOnItemClickListener
            val preset = currentPresets.getOrNull(position) ?: return@setOnItemClickListener
            fx.applyPreset(preset)
            refreshEqUi(fx)
        }
        binding.eqSavePreset.setOnClickListener { showSavePresetDialog() }
        binding.eqDeletePreset.setOnClickListener { showDeletePresetConfirmation() }
        binding.eqReset.setOnClickListener {
            val fx = effects ?: return@setOnClickListener
            fx.resetEqualizer()
            refreshEqUi(fx)
        }
        binding.eqBandsContainer.visibility = View.GONE
        binding.eqSwitch.visibility = View.GONE
        binding.eqControlsContainer.visibility = View.GONE
        binding.eqSavedNote.visibility = View.GONE
        binding.eqUnavailable.visibility = View.GONE

        connectController()
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        super.onDestroy()
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener({
            controller = controllerFuture?.get()
            service = PlaybackService.instance
            effects = service?.effects()
            bindEffects()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindEffects() {
        val effects = effects
        val ready = effects?.isReady == true && service?.isAudioSessionReady() == true
        binding.boostSlider.isEnabled = ready
        binding.boostUnavailable.visibility = if (ready) View.GONE else View.VISIBLE

        if (effects != null) {
            val percent = effects.boostPercent
            val snapped = snapBoost(percent)
            binding.boostSlider.value = snapped.toFloat()
            binding.boostValue.text = formatBoost(snapped)
        }

        if (effects == null || !effects.equalizerAvailable) {
            binding.eqSwitch.visibility = View.GONE
            binding.eqControlsContainer.visibility = View.GONE
            binding.eqBandsContainer.visibility = View.GONE
            binding.eqSavedNote.visibility = View.GONE
            binding.eqUnavailable.visibility = View.VISIBLE
            return
        }

        binding.eqUnavailable.visibility = View.GONE
        binding.eqSwitch.visibility = View.VISIBLE
        binding.eqControlsContainer.visibility = View.VISIBLE
        binding.eqBandsContainer.visibility = View.VISIBLE
        binding.eqSavedNote.visibility = View.VISIBLE

        buildBands(effects)
        refreshEqUi(effects)
    }

    private fun snapBoost(percent: Int): Int {
        val step = 5
        val clamped = percent.coerceIn(PlaybackEffects.MIN_BOOST, PlaybackEffects.MAX_BOOST)
        return PlaybackEffects.MIN_BOOST +
            ((clamped - PlaybackEffects.MIN_BOOST) / step) * step
    }

    private fun buildBands(effects: PlaybackEffects) {
        binding.eqBandsContainer.removeAllViews()
        bandSliders.clear()
        bandValueViews.clear()

        val minDb = EqualizerPresets.MIN_GAIN_DB
        val maxDb = EqualizerPresets.MAX_GAIN_DB

        for (index in 0 until effects.bandCount) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }

            val freq = effects.bandCenterFrequencyHz(index)
            val label = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(56), LinearLayout.LayoutParams.WRAP_CONTENT)
                text = formatFrequency(freq)
                setTextAppearance(R.style.TextAppearance_Musicly_Caption)
                setTextColor(ContextCompat.getColor(this@EffectsActivity, R.color.color_on_surface_variant))
            }
            row.addView(label)

            val initialDb = snapDb(effects.bandGainDb(index))
            val valueView = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT)
                gravity = android.view.Gravity.END
                text = formatDb(initialDb)
                setTextAppearance(R.style.TextAppearance_Musicly_Caption)
                setTextColor(ContextCompat.getColor(this@EffectsActivity, R.color.color_on_surface_variant))
            }

            val slider = Slider(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                valueFrom = minDb
                valueTo = maxDb
                stepSize = EQ_STEP_DB
                value = initialDb
                contentDescription = getString(R.string.equalizer_band_description, formatFrequency(freq))
                isEnabled = effects.equalizerEnabled
                addOnChangeListener { _, value, fromUser ->
                    valueView.text = formatDb(value)
                    if (fromUser && !updatingUi) {
                        effects.setBandGainDb(index, value)
                        syncActivePresetLabel(effects)
                    }
                }
            }
            bandSliders += slider
            bandValueViews += valueView
            row.addView(slider)
            row.addView(valueView)

            binding.eqBandsContainer.addView(row)
        }
    }

    /** Refresca sliders, preamp, dropdown y estados sin disparar los listeners (ver [updatingUi]). */
    private fun refreshEqUi(effects: PlaybackEffects) {
        updatingUi = true
        try {
            binding.eqSwitch.isChecked = effects.equalizerEnabled

            val preampDb = snapDb(effects.preampDb)
            binding.eqPreampSlider.value = preampDb
            binding.eqPreampValue.text = formatDb(preampDb)

            bandSliders.forEachIndexed { index, slider ->
                val db = snapDb(effects.bandGainDb(index))
                slider.value = db
                bandValueViews.getOrNull(index)?.text = formatDb(db)
            }

            refreshPresetDropdown(effects)
            updateEqControlsEnabled(effects.equalizerEnabled)
        } finally {
            updatingUi = false
        }
    }

    private fun refreshPresetDropdown(effects: PlaybackEffects) {
        currentPresets = effects.allPresets()
        val names = currentPresets.map { it.name }
        binding.eqPresetDropdown.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_list_item_1, names),
        )
        binding.eqPresetDropdown.setText(effects.activePresetName, false)
        updateDeletePresetEnabled()
    }

    /** Tras un ajuste manual: el dropdown refleja el preajuste coincidente o «Personalizado». */
    private fun syncActivePresetLabel(effects: PlaybackEffects) {
        if (!updatingUi) {
            binding.eqPresetDropdown.setText(effects.activePresetName, false)
        }
        updateDeletePresetEnabled()
    }

    private fun updateEqControlsEnabled(enabled: Boolean) {
        bandSliders.forEach { it.isEnabled = enabled }
        binding.eqPresetLayout.isEnabled = enabled
        binding.eqPreampSlider.isEnabled = enabled
        binding.eqSavePreset.isEnabled = enabled
        binding.eqReset.isEnabled = enabled
        updateDeletePresetEnabled()
    }

    /** Solo se puede eliminar cuando el preajuste activo es uno personalizado guardado. */
    private fun updateDeletePresetEnabled() {
        val fx = effects
        binding.eqDeletePreset.isEnabled = fx != null && fx.equalizerEnabled &&
            fx.isCustomPreset(fx.activePresetName)
    }

    private fun showSavePresetDialog() {
        val fx = effects ?: return
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater)
        val activeName = fx.activePresetName
        if (fx.isCustomPreset(activeName)) {
            dialogBinding.editText.setText(activeName)
            dialogBinding.editText.setSelection(activeName.length)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.equalizer_save_preset_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val name = dialogBinding.editText.text?.toString().orEmpty()
            if (fx.saveCustomPreset(name)) {
                dialog.dismiss()
                refreshEqUi(fx)
                Snackbar.make(binding.root, R.string.equalizer_preset_saved, Snackbar.LENGTH_LONG).show()
            } else {
                dialogBinding.editText.error = getString(R.string.equalizer_preset_name_invalid)
                dialogBinding.editText.requestFocus()
            }
        }
    }

    private fun showDeletePresetConfirmation() {
        val fx = effects ?: return
        val name = fx.activePresetName
        if (!fx.isCustomPreset(name)) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.equalizer_delete_preset)
            .setMessage(getString(R.string.equalizer_delete_preset_message, name))
            .setPositiveButton(R.string.delete) { _, _ ->
                if (fx.deleteCustomPreset(name)) {
                    refreshEqUi(fx)
                    Snackbar.make(binding.root, R.string.equalizer_preset_deleted, Snackbar.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun snapDb(db: Float): Float {
        val clamped = db.coerceIn(EqualizerPresets.MIN_GAIN_DB, EqualizerPresets.MAX_GAIN_DB)
        return (clamped / EQ_STEP_DB).roundToInt() * EQ_STEP_DB
    }

    private fun formatDb(db: Float): String {
        val value = snapDb(db)
        val text = if (value == value.toInt().toFloat()) {
            value.toInt().toString()
        } else {
            String.format(Locale.getDefault(), "%.1f", value)
        }
        return if (value > 0f) "+$text dB" else "$text dB"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun formatFrequency(hz: Int): String =
        if (hz >= 1000) String.format(Locale.getDefault(), "%.1f kHz", hz / 1000f)
        else "$hz Hz"

    private fun formatBoost(percent: Int): String = getString(R.string.boost_value, percent)

    companion object {
        private const val EQ_STEP_DB = 0.5f
    }
}
