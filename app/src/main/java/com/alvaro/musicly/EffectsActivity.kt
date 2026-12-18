package com.alvaro.musicly

import android.content.ComponentName
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.alvaro.musicly.databinding.ActivityEffectsBinding
import com.alvaro.musicly.playback.PlaybackEffects
import com.alvaro.musicly.playback.PlaybackService
import com.google.android.material.slider.Slider
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale
import kotlin.math.roundToInt

class EffectsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityEffectsBinding
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private var service: PlaybackService? = null
    private var effects: PlaybackEffects? = null
    private val bandSliders = mutableListOf<Slider>()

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
            effects?.setEqualizerEnabled(checked)
            updateBandSlidersEnabled(checked)
        }
        binding.eqReset.setOnClickListener {
            effects?.resetEqualizer()
            bandSliders.forEach { slider ->
                val min = slider.valueFrom.toInt()
                slider.value = min + (((0 - min) / slider.stepSize).roundToInt() * slider.stepSize)
            }
        }
        binding.eqBandsContainer.visibility = View.GONE
        binding.eqSwitch.visibility = View.GONE
        binding.eqReset.visibility = View.GONE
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
            binding.eqBandsContainer.visibility = View.GONE
            binding.eqReset.visibility = View.GONE
            binding.eqSavedNote.visibility = View.GONE
            binding.eqUnavailable.visibility = View.VISIBLE
            return
        }

        binding.eqUnavailable.visibility = View.GONE
        binding.eqSwitch.visibility = View.VISIBLE
        binding.eqBandsContainer.visibility = View.VISIBLE
        binding.eqReset.visibility = View.VISIBLE
        binding.eqSavedNote.visibility = View.VISIBLE

        binding.eqSwitch.isChecked = effects.equalizerEnabled
        binding.eqReset.isEnabled = effects.equalizerEnabled
        buildBands(effects)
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

        val min = effects.minBandLevelMb
        val max = effects.maxBandLevelMb
        val range = (max - min).coerceAtLeast(1)
        val step = when {
            range % 100 == 0 -> 100
            range % 50 == 0 -> 50
            else -> 1
        }

        for (index in 0 until effects.bandCount) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }

            val freq = effects.bandCenterFrequencyHz(index)
            val label = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT)
                text = formatFrequency(freq)
                setTextAppearance(R.style.TextAppearance_Musicly_Caption)
                setTextColor(ContextCompat.getColor(this@EffectsActivity, R.color.color_on_surface_variant))
            }
            row.addView(label)

            val slider = Slider(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                valueFrom = min.toFloat()
                valueTo = max.toFloat()
                stepSize = step.toFloat()
                val level = effects.bandLevel(index).coerceIn(min, max)
                value = (min + ((level - min).toFloat() / step).roundToInt() * step)
                    .coerceIn(min, max).toFloat()
                contentDescription = getString(R.string.equalizer_band_description, formatFrequency(freq))
                isEnabled = effects.equalizerEnabled
                addOnChangeListener { _, value, fromUser ->
                    if (fromUser) effects.setBandLevel(index, value.toInt())
                }
            }
            bandSliders += slider
            row.addView(slider)

            binding.eqBandsContainer.addView(row)
        }
    }

    private fun updateBandSlidersEnabled(enabled: Boolean) {
        bandSliders.forEach { it.isEnabled = enabled }
        binding.eqReset.isEnabled = enabled
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun formatFrequency(hz: Int): String =
        if (hz >= 1000) String.format(Locale.getDefault(), "%.1f kHz", hz / 1000f)
        else "$hz Hz"

    private fun formatBoost(percent: Int): String = getString(R.string.boost_value, percent)
}
