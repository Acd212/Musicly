package com.alvaro.musicly

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.alvaro.musicly.ui.common.BaseActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
import com.alvaro.musicly.data.local.AllFilesAccess
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.local.StorageAccess
import com.alvaro.musicly.data.metadata.EditableTags
import com.alvaro.musicly.data.metadata.MetadataCandidate
import com.alvaro.musicly.databinding.ActivitySearchMetadataBinding
import com.alvaro.musicly.databinding.DialogMetadataPreviewBinding
import com.alvaro.musicly.ui.tags.MetadataAdapter
import com.alvaro.musicly.ui.tags.SearchMetadataViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class SearchMetadataActivity : BaseActivity() {

    companion object {
        const val EXTRA_SONG_ID = "song_id"
    }

    private lateinit var binding: ActivitySearchMetadataBinding
    private val viewModel: SearchMetadataViewModel by viewModels()
    private lateinit var adapter: MetadataAdapter

    private var song: Song? = null
    private var baseTags: EditableTags? = null
    private var pendingApply: Pair<MetadataCandidate, Set<String>>? = null
    private var pendingSdApply: Pair<MetadataCandidate, Set<String>>? = null
    private var pendingAllFilesApply: Pair<MetadataCandidate, Set<String>>? = null
    private var busy = false

    private val writePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                pendingApply?.let { (candidate, selected) ->
                    applyWithPermissions(candidate, selected)
                }
            } else {
                Toast.makeText(this, R.string.write_permission_needed, Toast.LENGTH_LONG).show()
            }
            pendingApply = null
        }

    private val sdTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val pending = pendingSdApply
            pendingSdApply = null
            if (uri == null || pending == null) return@registerForActivityResult
            val storage = StorageAccess(this)
            storage.rememberTree(uri)
            if (!storage.needsAccess(song?.filePath)) {
                applyCandidate(pending.first, pending.second)
            } else {
                Toast.makeText(this, R.string.sd_access_wrong_folder, Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySearchMetadataBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        adapter = MetadataAdapter(::showPreviewDialog)
        binding.resultsList.layoutManager = LinearLayoutManager(this)
        binding.resultsList.adapter = adapter

        binding.searchButton.setOnClickListener { runSearch() }
        binding.searchArtist.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch()
                true
            } else {
                false
            }
        }

        val songId = intent.getLongExtra(EXTRA_SONG_ID, Long.MIN_VALUE)
        if (songId == Long.MIN_VALUE) {
            finish()
            return
        }

        lifecycleScope.launch {
            val loaded = viewModel.loadSong(songId)
            if (loaded == null) {
                Toast.makeText(this@SearchMetadataActivity, R.string.song_not_found, Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }
            song = loaded
            if (loaded.isCloudStreaming) {
                Toast.makeText(this@SearchMetadataActivity, R.string.cloud_read_only, Toast.LENGTH_LONG)
                    .show()
                finish()
                return@launch
            }
            val tags = viewModel.loadTags(loaded)
            baseTags = tags
            binding.searchTitle.setText(tags.title.ifBlank { loaded.title })
            binding.searchArtist.setText(
                tags.artist.takeIf { it.isNotBlank() && it != getString(R.string.unknown_artist) }.orEmpty(),
            )
            binding.songContext.text = getString(R.string.metadata_result_subtitle, loaded.title, loaded.artist)
        }
    }

    override fun onResume() {
        super.onResume()
        val pending = pendingAllFilesApply
        if (pending != null) {
            pendingAllFilesApply = null
            if (AllFilesAccess.isGranted()) {
                applyWithPermissions(pending.first, pending.second)
            }
        }
    }

    private fun showAllFilesAccessDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.all_files_access_title)
            .setMessage(R.string.all_files_access_message)
            .setPositiveButton(R.string.all_files_access_open_settings) { _, _ ->
                if (!AllFilesAccess.openSettings(this)) {
                    pendingAllFilesApply = null
                    Toast.makeText(
                        this,
                        R.string.all_files_access_settings_error,
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            .setNegativeButton(R.string.all_files_access_later) { _, _ ->
                pendingAllFilesApply = null
            }
            .setOnCancelListener { pendingAllFilesApply = null }
            .show()
    }

    private fun runSearch() {
        if (busy) return
        val title = binding.searchTitle.text?.toString().orEmpty().trim()
        val artist = binding.searchArtist.text?.toString().orEmpty().trim()
        if (title.isEmpty() && artist.isEmpty()) {
            Toast.makeText(this, R.string.metadata_need_query, Toast.LENGTH_SHORT).show()
            return
        }
        hideKeyboard()
        setBusy(true)
        adapter.submitList(emptyList())
        binding.statusText.visibility = View.GONE
        binding.resultsList.visibility = View.VISIBLE

        lifecycleScope.launch {
            val result = viewModel.search(title, artist)
            setBusy(false)
            result.onSuccess { candidates ->
                adapter.submitList(candidates)
                if (candidates.isEmpty()) {
                    binding.statusText.setText(R.string.metadata_no_results)
                    binding.statusText.visibility = View.VISIBLE
                }
            }.onFailure { error ->
                binding.resultsList.visibility = View.GONE
                binding.statusText.text = getString(
                    R.string.metadata_error,
                    error.message ?: error.javaClass.simpleName,
                )
                binding.statusText.visibility = View.VISIBLE
            }
        }
    }

    private fun showPreviewDialog(candidate: MetadataCandidate) {
        val dialogBinding = DialogMetadataPreviewBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.metadata_preview_title)
            .setView(dialogBinding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.metadata_apply, null)
            .create()

        dialogBinding.previewTitle.text = candidate.title
        dialogBinding.previewArtist.text = candidate.artist.ifBlank { getString(R.string.unknown_artist) }
        dialogBinding.previewSource.text = getString(R.string.metadata_source, candidate.source)
        dialogBinding.previewCoverFallback.visibility = View.VISIBLE
        if (candidate.coverUrl != null) {
            dialogBinding.previewCover.load(candidate.coverUrl) {
                crossfade(false)
                listener(
                    onSuccess = { _, _ -> dialogBinding.previewCoverFallback.visibility = View.GONE },
                    onError = { _, _ -> dialogBinding.previewCoverFallback.visibility = View.VISIBLE },
                )
            }
        }

        configureCheck(dialogBinding.checkTitle, "title", getString(R.string.metadata_field_title), candidate.title)
        configureCheck(dialogBinding.checkArtist, "artist", getString(R.string.metadata_field_artist), candidate.artist)
        configureCheck(dialogBinding.checkAlbum, "album", getString(R.string.metadata_field_album), candidate.album)
        configureCheck(dialogBinding.checkYear, "year", getString(R.string.metadata_field_year), candidate.year?.toString())
        configureCheck(
            dialogBinding.checkTrack,
            "track",
            getString(R.string.metadata_field_track),
            candidate.trackNumber?.toString(),
        )
        configureCheck(
            dialogBinding.checkDisc,
            "disc",
            getString(R.string.metadata_field_disc),
            candidate.discNumber?.toString(),
        )
        configureCheck(dialogBinding.checkGenre, "genre", getString(R.string.metadata_field_genre), candidate.genre)
        configureCheck(
            dialogBinding.checkCover,
            "cover",
            getString(R.string.metadata_field_cover),
            candidate.coverUrl?.let { getString(R.string.metadata_cover_available) },
        )

        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val checks = listOf(
                    dialogBinding.checkTitle,
                    dialogBinding.checkArtist,
                    dialogBinding.checkAlbum,
                    dialogBinding.checkYear,
                    dialogBinding.checkTrack,
                    dialogBinding.checkDisc,
                    dialogBinding.checkGenre,
                    dialogBinding.checkCover,
                )
                val selected = checks
                    .filter { it.visibility == View.VISIBLE && it.isChecked }
                    .mapNotNull { it.tag as? String }
                    .toSet()
                if (selected.isEmpty()) {
                    Toast.makeText(this, R.string.metadata_nothing_selected, Toast.LENGTH_SHORT).show()
                } else {
                    dialog.dismiss()
                    confirmApply(candidate, selected)
                }
            }
        }
        dialog.show()
    }

    private fun configureCheck(check: CheckBox, key: String, label: String, value: String?) {
        if (value.isNullOrBlank()) {
            check.visibility = View.GONE
            return
        }
        check.visibility = View.VISIBLE
        check.tag = key
        check.isChecked = true
        check.text = "$label: $value"
    }

    private fun confirmApply(candidate: MetadataCandidate, selected: Set<String>) {
        val current = song ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.metadata_apply_confirm_title)
            .setMessage(getString(R.string.metadata_apply_confirm_message, current.title))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.metadata_apply) { _, _ ->
                applyWithPermissions(candidate, selected)
            }
            .show()
    }

    private fun applyWithPermissions(candidate: MetadataCandidate, selected: Set<String>) {
        val current = song ?: return
        val needsPermission = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            pendingApply = candidate to selected
            writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val storage = StorageAccess(this)
        if (storage.needsAccess(current.filePath)) {
            pendingSdApply = candidate to selected
            Toast.makeText(this, R.string.sd_access_needed, Toast.LENGTH_LONG).show()
            sdTreeLauncher.launch(storage.initialTreeUri(current.filePath))
            return
        }
        if (AllFilesAccess.needsAccessForInternal(current.filePath)) {
            pendingAllFilesApply = candidate to selected
            showAllFilesAccessDialog()
            return
        }
        applyCandidate(candidate, selected)
    }

    private fun applyCandidate(candidate: MetadataCandidate, selected: Set<String>) {
        val currentSong = song ?: return
        val tags = baseTags ?: return
        if (busy) return
        setBusy(true)
        binding.statusText.text = getString(R.string.metadata_applying)
        binding.statusText.visibility = View.VISIBLE
        lifecycleScope.launch {
            val result = viewModel.applyCandidate(currentSong, tags, candidate, selected)
            setBusy(false)
            result.onSuccess {
                Toast.makeText(this@SearchMetadataActivity, R.string.metadata_applied, Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
                finish()
            }.onFailure { error ->
                binding.statusText.visibility = View.GONE
                Toast.makeText(
                    this@SearchMetadataActivity,
                    getString(R.string.metadata_apply_error, error.message ?: error.javaClass.simpleName),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        binding.loadingRow.visibility = if (value) View.VISIBLE else View.GONE
        binding.searchButton.isEnabled = !value
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.searchTitle.windowToken, 0)
    }
}
