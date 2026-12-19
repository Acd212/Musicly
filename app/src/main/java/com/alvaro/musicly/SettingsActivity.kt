package com.alvaro.musicly

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import coil.Coil
import androidx.activity.result.contract.ActivityResultContracts
import com.alvaro.musicly.ui.common.BaseActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.alvaro.musicly.data.cloud.CloudException
import com.alvaro.musicly.data.local.AllFilesAccess
import com.alvaro.musicly.data.local.AppSettings
import com.alvaro.musicly.data.local.BackupManager
import com.alvaro.musicly.data.local.CloudLink
import com.alvaro.musicly.data.local.MusicFolders
import com.alvaro.musicly.data.local.StorageAccess
import com.alvaro.musicly.data.metadata.LyricsRepository
import com.alvaro.musicly.data.update.ApkVerifier
import com.alvaro.musicly.data.update.UpdateChecker
import com.alvaro.musicly.data.update.UpdateInfo
import com.alvaro.musicly.databinding.ActivitySettingsBinding
import com.alvaro.musicly.databinding.DialogLyricsBinding
import com.alvaro.musicly.databinding.ItemSettingsCloudLinkBinding
import com.alvaro.musicly.databinding.ItemSettingsFolderBinding
import com.alvaro.musicly.playback.PlaybackService
import com.alvaro.musicly.ui.common.ThemeAccent
import com.alvaro.musicly.util.formatDuration
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : BaseActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val app: MusiclyApp get() = application as MusiclyApp

    // Como máximo 6 opciones para que la lista quepa completa en pantallas pequeñas.
    private val durationValues = intArrayOf(0, 15, 30, 60, 120, 300)
    private val sizeValuesKb = intArrayOf(0, 100, 250, 500, 1024, 5120)
    private val bitrateValues = intArrayOf(128, 192, 256, 320)
    private val concurrencyValues = intArrayOf(1, 2, 3, 4)

    private val storageAccess by lazy { StorageAccess(this) }
    private var pendingDownloadSd = false
    private var cloudBusy = false
    private var cloudLinks: List<CloudLink> = emptyList()

    private val folderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) addFolder(uri)
        }

    private val downloadFolderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val wasPending = pendingDownloadSd
            pendingDownloadSd = false
            if (uri == null || !wasPending) return@registerForActivityResult
            val folder = MusicFolders.parse(this, uri)
            if (folder == null) {
                Toast.makeText(this, R.string.settings_folder_invalid, Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            storageAccess.rememberTree(uri)
            app.settings.downloadToSd = true
            renderDownloadSettings()
            Toast.makeText(
                this,
                getString(R.string.settings_download_location_saved, folder.displayName),
                Toast.LENGTH_SHORT,
            ).show()
        }

    private val exportBackupPicker =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) exportBackup(uri)
        }

    private val importBackupPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) confirmImportBackup(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.autoMetadataSwitch.isChecked = app.settings.autoMetadataEnabled
        binding.autoMetadataSwitch.setOnCheckedChangeListener { _, checked ->
            app.settings.autoMetadataEnabled = checked
        }
        binding.effectsRow.setOnClickListener {
            startActivity(Intent(this, EffectsActivity::class.java))
        }
        binding.sleepTimerRow.setOnClickListener { showSleepTimerDialog() }
        binding.lyricsRow.setOnClickListener { showCurrentLyrics() }
        binding.batteryGuideRow.setOnClickListener { showBatteryGuide() }
        binding.minDurationRow.setOnClickListener { showDurationDialog() }
        binding.minSizeRow.setOnClickListener { showSizeDialog() }
        binding.addFolderButton.setOnClickListener { folderPicker.launch(null) }
        binding.backupRow.setOnClickListener { showBackupDialog() }
        binding.cacheRow.setOnClickListener { confirmClearCache() }
        binding.allFilesRow.visibility = if (AllFilesAccess.isRequired()) View.VISIBLE else View.GONE
        binding.allFilesRow.setOnClickListener {
            if (!AllFilesAccess.openSettings(this)) {
                Toast.makeText(this, R.string.all_files_access_settings_error, Toast.LENGTH_LONG).show()
            }
        }
        binding.themeRow.setOnClickListener { showThemeDialog() }
        renderTheme()
        binding.accentRow.setOnClickListener { showAccentDialog() }
        renderAccent()
        binding.blurBackgroundSwitch.isChecked = app.settings.nowPlayingBlurBackground
        binding.blurBackgroundSwitch.setOnCheckedChangeListener { _, checked ->
            app.settings.nowPlayingBlurBackground = checked
        }
        binding.aboutRow.setOnClickListener { showAboutDialog() }
        binding.updateRow.setOnClickListener { checkForUpdates() }
        binding.licensesRow.setOnClickListener { showLicensesDialog() }
        binding.aboutVersionValue.text = getString(R.string.settings_version, appVersionName())
        renderCacheSize()
        binding.downloadLocationRow.setOnClickListener { showDownloadLocationDialog() }
        binding.downloadFormatRow.setOnClickListener { showDownloadFormatDialog() }
        binding.downloadBitrateRow.setOnClickListener { showDownloadBitrateDialog() }
        binding.downloadConcurrencyRow.setOnClickListener { showDownloadConcurrencyDialog() }
        binding.downloadWifiSwitch.isChecked = app.settings.downloadWifiOnly
        binding.downloadWifiSwitch.setOnCheckedChangeListener { _, checked ->
            app.settings.downloadWifiOnly = checked
        }

        renderDuration()
        renderSize()
        renderFolders()
        renderDownloadSettings()
        renderAllFilesAccess()
        binding.cloudEnabledSwitch.setOnCheckedChangeListener { _, checked ->
            val settings = app.cloudSettings
            if (settings.isEnabled == checked) return@setOnCheckedChangeListener
            settings.isEnabled = checked
            renderCloud()
            if (checked) syncAllCloud(showToast = false)
        }
        binding.cloudKeySave.setOnClickListener { saveCloudKey() }
        binding.cloudAddLinkButton.setOnClickListener { addCloudLink() }
        binding.cloudSyncAllButton.setOnClickListener { syncAllCloud(showToast = true) }
        observeCloudLinks()
        renderCloud()
    }

    override fun onResume() {
        super.onResume()
        renderAllFilesAccess()
        renderSleepTimer()
        showRestoreResult()
    }

    private fun showRestoreResult() {
        val result = BackupManager.consumeRestoreResult(this) ?: return
        val message = if (result == "ok") {
            getString(R.string.backup_restored)
        } else {
            getString(R.string.backup_restore_failed, result.removePrefix("error: ").trim())
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun renderSleepTimer() {
        val remaining = PlaybackService.instance?.sleepTimerRemainingMs() ?: 0L
        binding.sleepTimerValue.text = if (remaining > 0) {
            getString(R.string.timer_active, formatDuration(remaining))
        } else {
            getString(R.string.settings_option_off)
        }
    }

    private fun showSleepTimerDialog() {
        val service = PlaybackService.instance
        if (service == null) {
            Toast.makeText(this, R.string.timer_needs_playback, Toast.LENGTH_SHORT).show()
            return
        }
        val minutes = intArrayOf(5, 10, 15, 30, 60)
        val active = service.sleepTimerRemainingMs() > 0
        val options = buildList {
            if (active) add(getString(R.string.timer_disable))
            minutes.forEach { add(getString(R.string.timer_minutes, it)) }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sleep_timer)
            .setItems(options.toTypedArray()) { _, which ->
                if (active && which == 0) {
                    service.cancelSleepTimer()
                    Toast.makeText(this, R.string.timer_cancelled, Toast.LENGTH_SHORT).show()
                } else {
                    val index = if (active) which - 1 else which
                    val selected = minutes[index.coerceIn(0, minutes.lastIndex)]
                    service.setSleepTimer(selected)
                    Toast.makeText(
                        this,
                        getString(R.string.timer_set, selected),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                renderSleepTimer()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCurrentLyrics() {
        val songId = PlaybackService.instance?.currentSongId()
        if (songId == null) {
            Toast.makeText(this, R.string.lyrics_no_song, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val song = app.libraryRepository.songById(songId)
            if (song == null) {
                Toast.makeText(this@SettingsActivity, R.string.lyrics_no_song, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val lyrics = LyricsRepository().load(song)
            val dialogBinding = DialogLyricsBinding.inflate(layoutInflater)
            dialogBinding.lyricsText.text = lyrics ?: getString(R.string.lyrics_empty)
            MaterialAlertDialogBuilder(this@SettingsActivity)
                .setTitle(getString(R.string.lyrics_title) + " · " + song.title)
                .setView(dialogBinding.root)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private fun observeCloudLinks() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.cloudRepository.links.collect { links ->
                    cloudLinks = links
                    renderCloudLinks(links)
                }
            }
        }
    }

    private fun renderCloud() {
        val settings = app.cloudSettings
        val enabled = settings.isEnabled
        val hasKey = settings.apiKey.isNotBlank()
        if (binding.cloudEnabledSwitch.isChecked != enabled) {
            binding.cloudEnabledSwitch.isChecked = enabled
        }
        binding.cloudKeySection.visibility = if (enabled) View.VISIBLE else View.GONE
        binding.cloudLinksSection.visibility =
            if (enabled && hasKey) View.VISIBLE else View.GONE
        binding.cloudApiKeyLayout.isEnabled = enabled && !cloudBusy
        binding.cloudKeySave.isEnabled = enabled && !cloudBusy
        binding.cloudKeyStatus.text = if (hasKey) {
            getString(R.string.settings_cloud_key_saved_masked)
        } else {
            getString(R.string.settings_cloud_not_ready)
        }
        binding.cloudAddLinkLayout.isEnabled = !cloudBusy
        binding.cloudAddLinkButton.isEnabled = !cloudBusy
        binding.cloudSyncAllButton.isEnabled = !cloudBusy && cloudLinks.isNotEmpty()
        binding.cloudBusyText.visibility = if (cloudBusy) View.VISIBLE else View.GONE
        for (index in 0 until binding.cloudLinkList.childCount) {
            val row = binding.cloudLinkList.getChildAt(index)
            row.findViewById<View>(R.id.cloudLinkSync)?.isEnabled = !cloudBusy
            row.findViewById<View>(R.id.cloudLinkUnlink)?.isEnabled = !cloudBusy
        }
    }

    private fun renderCloudLinks(links: List<CloudLink>) {
        val container = binding.cloudLinkList
        container.removeAllViews()
        binding.cloudEmptyLinks.visibility = if (links.isEmpty()) View.VISIBLE else View.GONE
        binding.cloudSyncAllButton.isEnabled = !cloudBusy && links.isNotEmpty()
        if (links.isEmpty()) return
        val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        for (link in links) {
            val row = ItemSettingsCloudLinkBinding.inflate(
                layoutInflater,
                container,
                false,
            )
            row.cloudLinkName.text = link.name
            val status = when {
                link.lastError != null -> getString(
                    R.string.settings_cloud_link_error,
                    cloudKindNameMessage(link.lastError),
                )
                link.lastSyncAt > 0L -> getString(
                    R.string.settings_cloud_link_status,
                    dateFormat.format(Date(link.lastSyncAt)),
                )
                else -> getString(R.string.settings_cloud_link_never_synced)
            }
            row.cloudLinkStatus.text = status
            row.cloudLinkSync.isEnabled = !cloudBusy
            row.cloudLinkUnlink.isEnabled = !cloudBusy
            row.cloudLinkSync.contentDescription =
                "${getString(R.string.settings_cloud_link_sync)} ${link.name}"
            row.cloudLinkUnlink.contentDescription =
                "${getString(R.string.settings_cloud_link_unlink)} ${link.name}"
            row.cloudLinkSync.setOnClickListener { syncCloudLink(link) }
            row.cloudLinkUnlink.setOnClickListener { confirmUnlinkCloud(link) }
            container.addView(row.root)
        }
    }

    private fun syncCloudLink(link: CloudLink) {
        if (!checkCloudReadyForNetwork()) return
        launchCloudOperation {
            val count = app.cloudRepository.syncLink(link.linkId)
            Toast.makeText(
                this@SettingsActivity,
                getString(R.string.cloud_sync_done, count),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun syncAllCloud(showToast: Boolean) {
        if (!app.cloudSettings.isReady) {
            if (showToast) {
                Toast.makeText(this, R.string.settings_cloud_not_ready, Toast.LENGTH_LONG).show()
            }
            return
        }
        if (!app.networkMonitor.isOnlineNow) {
            if (showToast) {
                Toast.makeText(this, R.string.cloud_error_offline, Toast.LENGTH_LONG).show()
            }
            return
        }
        launchCloudOperation {
            app.cloudRepository.syncAll()
            if (showToast) {
                Toast.makeText(
                    this@SettingsActivity,
                    R.string.settings_cloud_link_synced,
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun addCloudLink() {
        val input = binding.cloudAddLinkInput.text?.toString().orEmpty().trim()
        if (input.isEmpty()) {
            Toast.makeText(this, R.string.settings_cloud_link_required, Toast.LENGTH_LONG).show()
            return
        }
        if (!checkCloudReadyForNetwork()) return
        launchCloudOperation {
            app.cloudRepository.addLink(input)
            binding.cloudAddLinkInput.text?.clear()
            Toast.makeText(
                this@SettingsActivity,
                R.string.settings_cloud_link_added,
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun confirmUnlinkCloud(link: CloudLink) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_cloud_link_unlink_title)
            .setMessage(R.string.settings_cloud_link_unlink_message)
            .setPositiveButton(R.string.settings_cloud_link_unlink) { _, _ ->
                launchCloudOperation {
                    app.cloudRepository.unlink(link.linkId)
                    Toast.makeText(
                        this@SettingsActivity,
                        R.string.settings_cloud_link_unlinked,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun saveCloudKey() {
        val key = binding.cloudApiKeyInput.text?.toString().orEmpty().trim()
        if (key.isEmpty()) {
            Toast.makeText(this, R.string.settings_cloud_key_required, Toast.LENGTH_LONG).show()
            return
        }
        app.cloudSettings.apiKey = key
        binding.cloudApiKeyInput.text?.clear()
        renderCloud()
        Toast.makeText(this, R.string.settings_cloud_key_saved, Toast.LENGTH_SHORT).show()
        if (app.cloudSettings.isEnabled && app.networkMonitor.isOnlineNow) {
            syncAllCloud(showToast = false)
        }
    }

    private fun checkCloudReadyForNetwork(): Boolean {
        if (!app.cloudSettings.isReady) {
            Toast.makeText(this, R.string.settings_cloud_not_ready, Toast.LENGTH_LONG).show()
            return false
        }
        if (!app.networkMonitor.isOnlineNow) {
            Toast.makeText(this, R.string.cloud_error_offline, Toast.LENGTH_LONG).show()
            return false
        }
        return true
    }

    private fun launchCloudOperation(block: suspend () -> Unit) {
        if (cloudBusy) return
        cloudBusy = true
        renderCloud()
        lifecycleScope.launch {
            try {
                block()
            } catch (e: Exception) {
                Toast.makeText(
                    this@SettingsActivity,
                    cloudErrorMessage(e),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                cloudBusy = false
                renderCloud()
            }
        }
    }

    private fun cloudErrorMessage(error: Throwable): String {
        val kind = (error as? CloudException)?.kind
            ?: return getString(R.string.cloud_error_generic)
        return getString(
            when (kind) {
                CloudException.Kind.NOT_CONFIGURED -> R.string.cloud_error_not_configured
                CloudException.Kind.INVALID_KEY -> R.string.cloud_error_invalid_key
                CloudException.Kind.NOT_PUBLIC_OR_MISSING -> R.string.cloud_error_not_public
                CloudException.Kind.QUOTA -> R.string.cloud_error_quota
                CloudException.Kind.OFFLINE -> R.string.cloud_error_offline
                CloudException.Kind.INVALID_LINK -> R.string.cloud_error_invalid_link
                CloudException.Kind.ALREADY_LINKED -> R.string.cloud_error_already_linked
                CloudException.Kind.DOWNLOAD_FAILED -> R.string.cloud_error_generic
            },
        )
    }

    private fun cloudKindNameMessage(name: String?): String {
        val kind = runCatching { CloudException.Kind.valueOf(name.orEmpty()) }.getOrNull()
            ?: return getString(R.string.cloud_error_generic)
        return getString(
            when (kind) {
                CloudException.Kind.NOT_CONFIGURED -> R.string.cloud_error_not_configured
                CloudException.Kind.INVALID_KEY -> R.string.cloud_error_invalid_key
                CloudException.Kind.NOT_PUBLIC_OR_MISSING -> R.string.cloud_error_not_public
                CloudException.Kind.QUOTA -> R.string.cloud_error_quota
                CloudException.Kind.OFFLINE -> R.string.cloud_error_offline
                CloudException.Kind.INVALID_LINK -> R.string.cloud_error_invalid_link
                CloudException.Kind.ALREADY_LINKED -> R.string.cloud_error_already_linked
                CloudException.Kind.DOWNLOAD_FAILED -> R.string.cloud_error_generic
            },
        )
    }

    private fun renderAllFilesAccess() {
        if (!AllFilesAccess.isRequired()) return
        binding.allFilesValue.text = getString(
            if (AllFilesAccess.isGranted()) R.string.all_files_access_granted
            else R.string.all_files_access_not_granted,
        )
    }

    private fun showDownloadLocationDialog() {
        val current = app.settings.downloadToSd
        val options = arrayOf(
            getString(R.string.settings_download_location_internal),
            getString(R.string.settings_download_location_sd),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_download_location_title)
            .setSingleChoiceItems(options, if (current) 1 else 0) { dialog, which ->
                if (which == 0) {
                    app.settings.downloadToSd = false
                    renderDownloadSettings()
                } else if (!hasSdWriteAccess()) {
                    pendingDownloadSd = true
                    Toast.makeText(
                        this,
                        R.string.settings_download_location_sd_needed,
                        Toast.LENGTH_LONG,
                    ).show()
                    downloadFolderPicker.launch(null)
                } else {
                    app.settings.downloadToSd = true
                    renderDownloadSettings()
                }
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderTheme() {
        binding.themeValue.text = getString(
            when (app.settings.themeMode) {
                AppSettings.THEME_LIGHT -> R.string.settings_theme_light
                AppSettings.THEME_DARK -> R.string.settings_theme_dark
                else -> R.string.settings_theme_system
            },
        )
    }

    private fun showThemeDialog() {
        val values = arrayOf(
            AppSettings.THEME_SYSTEM,
            AppSettings.THEME_LIGHT,
            AppSettings.THEME_DARK,
        )
        val labels = arrayOf(
            getString(R.string.settings_theme_system),
            getString(R.string.settings_theme_light),
            getString(R.string.settings_theme_dark),
        )
        val checked = values.indexOf(app.settings.themeMode).takeIf { it >= 0 } ?: 0
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_theme_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                app.settings.themeMode = values[which]
                AppCompatDelegate.setDefaultNightMode(
                    when (which) {
                        1 -> AppCompatDelegate.MODE_NIGHT_NO
                        2 -> AppCompatDelegate.MODE_NIGHT_YES
                        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                    },
                )
                renderTheme()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderAccent() {
        binding.accentValue.text = getString(
            ThemeAccent.from(app.settings.accentColor).labelRes,
        )
    }

    private fun showAccentDialog() {
        val accents = ThemeAccent.entries
        val labels = accents.map { getString(it.labelRes) }.toTypedArray()
        val checked = accents.indexOfFirst { it.key == app.settings.accentColor }
            .takeIf { it >= 0 } ?: 0
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_accent_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                app.settings.accentColor = accents[which].key
                renderAccent()
                dialog.dismiss()
                // Recrea la pantalla para aplicar el nuevo tema al momento.
                recreate()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun appVersionName(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }
            .getOrNull().orEmpty()

    private fun renderCacheSize() {
        lifecycleScope.launch {
            val size = withContext(Dispatchers.IO) { cacheSizeBytes() }
            binding.cacheSizeValue.text = getString(
                R.string.settings_cache_size,
                Formatter.formatShortFileSize(this@SettingsActivity, size),
            )
        }
    }

    private fun cacheSizeBytes(): Long {
        val dirs = listOf(File(cacheDir, "covers"), File(cacheDir, "image_cache"))
        return dirs.sumOf { dir ->
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }

    private fun confirmClearCache() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_clear_cache_title)
            .setMessage(R.string.settings_clear_cache_message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        File(cacheDir, "covers").deleteRecursively()
                        Coil.imageLoader(this@SettingsActivity).apply {
                            memoryCache?.clear()
                            diskCache?.clear()
                        }
                    }
                    Toast.makeText(
                        this@SettingsActivity,
                        R.string.settings_cache_cleared,
                        Toast.LENGTH_SHORT,
                    ).show()
                    renderCacheSize()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAboutDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.app_name)
            .setMessage(
                getString(R.string.settings_version, appVersionName()) + "\n" +
                    getString(R.string.settings_newpipe_version, getString(R.string.newpipe_version)) +
                    "\n\n" +
                    getString(R.string.settings_about_body),
            )
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun checkForUpdates() {
        binding.updateValue.setText(R.string.update_checking)
        lifecycleScope.launch {
            val result = runCatching { UpdateChecker().latest(appVersionName()) }
            binding.updateValue.setText(R.string.settings_check_updates_body)
            result.onSuccess { info ->
                if (info == null) {
                    MaterialAlertDialogBuilder(this@SettingsActivity)
                        .setTitle(R.string.update_up_to_date_title)
                        .setMessage(getString(R.string.update_up_to_date_message, appVersionName()))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                } else {
                    showUpdateDialog(info)
                }
            }.onFailure { error ->
                Toast.makeText(
                    this@SettingsActivity,
                    getString(R.string.update_error, error.message.orEmpty()),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun showUpdateDialog(info: UpdateInfo) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.update_available_title, info.version))
            .setMessage(info.notes.ifBlank { getString(R.string.update_available_message) })
            .setPositiveButton(R.string.update_download) { _, _ -> downloadAndInstall(info) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun downloadAndInstall(info: UpdateInfo) {
        val progressDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.update_downloading_title)
            .setMessage(getString(R.string.update_downloading, 0))
            .setCancelable(false)
            .create()
        progressDialog.show()
        lifecycleScope.launch {
            val target = File(cacheDir, "updates/Musicly-${info.version}.apk")
            runCatching {
                UpdateChecker().download(info, target) { percent ->
                    runOnUiThread {
                        progressDialog.setMessage(getString(R.string.update_downloading, percent))
                    }
                }
            }.onSuccess { apk ->
                progressDialog.dismiss()
                ApkVerifier.verify(this@SettingsActivity, apk).fold(
                    onSuccess = { installApk(apk) },
                    onFailure = { error ->
                        apk.delete()
                        Toast.makeText(
                            this@SettingsActivity,
                            getString(R.string.update_error, error.message.orEmpty()),
                            Toast.LENGTH_LONG,
                        ).show()
                    },
                )
            }.onFailure { error ->
                progressDialog.dismiss()
                Toast.makeText(
                    this@SettingsActivity,
                    getString(R.string.update_error, error.message.orEmpty()),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun installApk(file: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
            Toast.makeText(this, R.string.update_install_hint, Toast.LENGTH_LONG).show()
        }.onFailure { error ->
            Toast.makeText(
                this,
                getString(R.string.update_install_error, error.message.orEmpty()),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun showLicensesDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_licenses_title)
            .setMessage(R.string.settings_licenses_body)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showBackupDialog() {
        val options = arrayOf(
            getString(R.string.backup_export),
            getString(R.string.backup_import),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_backup_title)
            .setItems(options) { _, which ->
                if (which == 0) {
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                    exportBackupPicker.launch("musicly-copia-$stamp.zip")
                } else {
                    importBackupPicker.launch(
                        arrayOf("application/zip", "application/octet-stream", "*/*"),
                    )
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun exportBackup(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                BackupManager(this@SettingsActivity, app.database).export(uri)
            }
            Toast.makeText(
                this@SettingsActivity,
                result.fold(
                    onSuccess = { getString(R.string.backup_exported, it) },
                    onFailure = { getString(R.string.backup_error, it.message.orEmpty()) },
                ),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun confirmImportBackup(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                BackupManager.stageImport(this@SettingsActivity, uri)
            }
            result.onSuccess { info -> showStagedBackupDialog(info) }
                .onFailure { error ->
                    Toast.makeText(
                        this@SettingsActivity,
                        getString(R.string.backup_error, error.message.orEmpty()),
                        Toast.LENGTH_LONG,
                    ).show()
                }
        }
    }

    private fun showStagedBackupDialog(info: BackupManager.BackupInfo) {
        val date = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
            .format(Date(info.timestamp))
        val size = Formatter.formatShortFileSize(this, info.sizeBytes)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.backup_confirm_title)
            .setMessage(getString(R.string.backup_confirm_details, date, size, info.databaseVersion))
            .setPositiveButton(R.string.backup_restore) { _, _ ->
                BackupManager.commitStagedImport(this)
                Toast.makeText(
                    this,
                    R.string.backup_import_staged,
                    Toast.LENGTH_LONG,
                ).show()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                BackupManager.discardPendingImport(this)
            }
            .setOnCancelListener {
                BackupManager.discardPendingImport(this)
            }
            .show()
    }

    private fun hasSdWriteAccess(): Boolean {
        val tree = app.settings.sdTreeUri ?: return false
        return contentResolver.persistedUriPermissions.any {
            it.uri.toString() == tree && it.isWritePermission
        }
    }

    private fun showDownloadFormatDialog() {
        val options = arrayOf(
            getString(R.string.download_format_mp3),
            getString(R.string.download_format_original),
        )
        val current = app.settings.downloadFormat
        val checked = if (current == AppSettings.FORMAT_MP3) 0 else 1
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_download_format_title)
            .setSingleChoiceItems(options, checked) { dialog, which ->
                app.settings.downloadFormat =
                    if (which == 0) AppSettings.FORMAT_MP3 else AppSettings.FORMAT_ORIGINAL
                renderDownloadSettings()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showDownloadBitrateDialog() {
        val current = app.settings.downloadBitrateKbps
        val checked = bitrateValues.indexOf(current).takeIf { it >= 0 } ?: 1
        val labels = bitrateValues.map { "$it kbps" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_download_bitrate_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                app.settings.downloadBitrateKbps = bitrateValues[which]
                renderDownloadSettings()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderDownloadSettings() {
        binding.downloadLocationValue.text =
            if (app.settings.downloadToSd && hasSdWriteAccess()) {
                getString(R.string.settings_download_location_sd)
            } else {
                getString(R.string.settings_download_location_internal)
            }
        binding.downloadFormatValue.text =
            if (app.settings.downloadFormat == AppSettings.FORMAT_MP3) {
                getString(R.string.download_format_mp3)
            } else {
                getString(R.string.download_format_original)
            }
        binding.downloadBitrateValue.text = "${app.settings.downloadBitrateKbps} kbps"
        binding.downloadConcurrencyValue.text = getString(
            R.string.settings_download_concurrency_value,
            app.settings.downloadConcurrency,
        )
    }

    private fun showDownloadConcurrencyDialog() {
        val current = app.settings.downloadConcurrency
        val checked = concurrencyValues.indexOf(current).takeIf { it >= 0 } ?: 1
        val labels = concurrencyValues.map {
            getString(R.string.settings_download_concurrency_value, it)
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_download_concurrency_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                app.settings.downloadConcurrency = concurrencyValues[which]
                renderDownloadSettings()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showDurationDialog() {
        val current = app.settings.minDurationSec
        val checked = durationValues.indexOf(current).takeIf { it >= 0 } ?: 0
        val labels = durationValues.map(::formatDurationOption).toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_min_duration_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                app.settings.minDurationSec = durationValues[which]
                renderDuration()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSizeDialog() {
        val current = app.settings.minSizeKb
        val checked = sizeValuesKb.indexOf(current).takeIf { it >= 0 } ?: 0
        val labels = sizeValuesKb.map(::formatSizeOption).toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_min_size_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                app.settings.minSizeKb = sizeValuesKb[which]
                renderSize()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showBatteryGuide() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_battery_dialog_title)
            .setMessage(R.string.settings_battery_dialog_body)
            .setPositiveButton(R.string.settings_battery_open) { _, _ ->
                val opened = runCatching {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }.isSuccess
                if (!opened) {
                    runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun formatDurationOption(sec: Int): String = when {
        sec <= 0 -> getString(R.string.settings_option_off)
        sec < 60 -> getString(R.string.settings_value_seconds, sec)
        sec == 60 -> getString(R.string.settings_value_minutes_one)
        sec % 60 == 0 -> getString(R.string.settings_value_minutes, sec / 60)
        else -> getString(R.string.settings_value_seconds, sec)
    }

    private fun formatSizeOption(kb: Int): String = when {
        kb <= 0 -> getString(R.string.settings_option_off)
        kb >= 1024 && kb % 1024 == 0 -> getString(R.string.settings_value_mb, kb / 1024)
        else -> getString(R.string.settings_value_kb, kb)
    }

    private fun renderDuration() {
        binding.minDurationValue.text = formatDurationOption(app.settings.minDurationSec)
    }

    private fun renderSize() {
        binding.minSizeValue.text = formatSizeOption(app.settings.minSizeKb)
    }

    private fun renderFolders() {
        val uris = app.settings.songFolderUris
        val folders = MusicFolders.folders(this, uris)
        binding.folderSummary.text = if (uris.isEmpty()) {
            getString(R.string.settings_folders_all)
        } else {
            getString(R.string.settings_folders_count, uris.size)
        }
        binding.folderList.removeAllViews()
        binding.folderList.visibility = if (folders.isEmpty()) View.GONE else View.VISIBLE
        val inflater = LayoutInflater.from(this)
        folders.forEach { folder ->
            val row = ItemSettingsFolderBinding.inflate(inflater, binding.folderList, false)
            row.folderName.text = folder.displayName
            row.folderRemove.contentDescription =
                getString(R.string.settings_remove_folder, folder.displayName)
            row.folderRemove.setOnClickListener { removeFolder(folder.uri) }
            binding.folderList.addView(row.root)
        }
    }

    private fun addFolder(uri: Uri) {
        val folder = MusicFolders.parse(this, uri)
        if (folder == null) {
            Toast.makeText(this, R.string.settings_folder_invalid, Toast.LENGTH_LONG).show()
            return
        }
        val current = app.settings.songFolderUris.toMutableList()
        if (folder.uri in current) {
            Toast.makeText(this, R.string.settings_folder_duplicate, Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        current.add(folder.uri)
        app.settings.songFolderUris = current
        renderFolders()
        Toast.makeText(
            this,
            getString(R.string.settings_folder_added, folder.displayName),
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun removeFolder(uriString: String) {
        val current = app.settings.songFolderUris.toMutableList()
        if (current.remove(uriString)) {
            runCatching {
                contentResolver.releasePersistableUriPermission(
                    Uri.parse(uriString),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            app.settings.songFolderUris = current
            renderFolders()
            Toast.makeText(this, R.string.settings_folder_removed, Toast.LENGTH_SHORT).show()
        }
    }
}
