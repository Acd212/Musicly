package com.alvaro.musicly.ui.downloads

import android.content.Context
import android.view.LayoutInflater
import android.widget.ArrayAdapter
import com.alvaro.musicly.R
import com.alvaro.musicly.data.download.DownloadFormat
import com.alvaro.musicly.data.local.AppSettings
import com.alvaro.musicly.databinding.DialogDownloadBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Diálogo reutilizable de formato y bitrate para encolar una descarga. */
object DownloadRequestDialog {

    private val BITRATES = intArrayOf(128, 192, 256, 320)

    fun show(
        context: Context,
        title: String,
        settings: AppSettings,
        onConfirm: (format: DownloadFormat, bitrateKbps: Int) -> Unit,
    ) {
        val binding = DialogDownloadBinding.inflate(LayoutInflater.from(context))
        binding.downloadTitle.text = title
        binding.formatMp3.isChecked = settings.downloadFormat == AppSettings.FORMAT_MP3
        binding.formatOriginal.isChecked = settings.downloadFormat != AppSettings.FORMAT_MP3

        val labels = BITRATES.map { context.getString(R.string.download_bitrate_option, it) }
        binding.bitrateDropdown.setAdapter(
            ArrayAdapter(context, android.R.layout.simple_list_item_1, labels),
        )
        val current = BITRATES.indexOf(settings.downloadBitrateKbps).takeIf { it >= 0 } ?: 1
        binding.bitrateDropdown.setText(labels[current], false)
        updateBitrateEnabled(binding)
        binding.formatGroup.setOnCheckedChangeListener { _, _ ->
            updateBitrateEnabled(binding)
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.download_dialog_title)
            .setView(binding.root)
            .setPositiveButton(R.string.download) { _, _ ->
                val format = if (binding.formatMp3.isChecked) {
                    DownloadFormat.MP3
                } else {
                    DownloadFormat.ORIGINAL
                }
                val bitrate = BITRATES
                    .getOrNull(labels.indexOf(binding.bitrateDropdown.text.toString()))
                    ?: settings.downloadBitrateKbps
                onConfirm(format, bitrate)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updateBitrateEnabled(binding: DialogDownloadBinding) {
        val enabled = binding.formatMp3.isChecked
        binding.bitrateLayout.isEnabled = enabled
        binding.bitrateLayout.alpha = if (enabled) 1f else 0.4f
    }
}
