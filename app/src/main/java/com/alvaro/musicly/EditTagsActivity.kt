package com.alvaro.musicly

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.alvaro.musicly.ui.common.BaseActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.alvaro.musicly.data.local.AllFilesAccess
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.local.StorageAccess
import com.alvaro.musicly.data.metadata.CoverProcessor
import com.alvaro.musicly.data.metadata.EditableTags
import com.alvaro.musicly.data.network.SafeUrls
import com.alvaro.musicly.databinding.ActivityEditTagsBinding
import com.alvaro.musicly.databinding.DialogCoverUrlBinding
import com.alvaro.musicly.ui.tags.EditTagsViewModel
import com.alvaro.musicly.util.MB
import com.alvaro.musicly.util.readLimited
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

class EditTagsActivity : BaseActivity() {

    companion object {
        const val EXTRA_SONG_ID = "song_id"
        private const val MAX_COVER_URL_BYTES = 10 * MB
        private const val MAX_PICKED_IMAGE_BYTES = 20 * MB
    }

    private val coverClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .addNetworkInterceptor(SafeUrls.validatingInterceptor())
        .build()

    private lateinit var binding: ActivityEditTagsBinding
    private val viewModel: EditTagsViewModel by viewModels()

    private var song: Song? = null
    private var newArtwork: ByteArray? = null
    private var removeArtwork = false
    private var hasExistingArtwork = false
    private var saving = false
    private var pendingSaveAfterAllFiles = false

    private val imagePicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            uri?.let(::loadPickedImage)
        }

    private var pendingPhotoUri: Uri? = null
    private val takePicture =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            val uri = pendingPhotoUri
            pendingPhotoUri = null
            if (success && uri != null) loadPickedImage(uri)
        }

    private val writePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                checkStorageAndSave()
            } else {
                Toast.makeText(this, R.string.write_permission_needed, Toast.LENGTH_LONG).show()
            }
        }

    private val sdTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult
            val storage = StorageAccess(this)
            storage.rememberTree(uri)
            val current = song
            if (current != null && !storage.needsAccess(current.filePath)) {
                performSave()
            } else {
                Toast.makeText(this, R.string.sd_access_wrong_folder, Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEditTagsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.chooseImage.setOnClickListener { imagePicker.launch("image/*") }
        binding.coverFromUrl.setOnClickListener { showCoverUrlDialog() }
        binding.takePhoto.setOnClickListener { takeCoverPhoto() }
        binding.removeImage.setOnClickListener {
            newArtwork = null
            removeArtwork = true
            showCover(null)
            updateCoverButtons()
        }
        binding.saveButton.setOnClickListener { onSaveClicked() }

        val songId = intent.getLongExtra(EXTRA_SONG_ID, Long.MIN_VALUE)
        if (songId == Long.MIN_VALUE) {
            finish()
            return
        }

        lifecycleScope.launch {
            val loaded = viewModel.loadSong(songId)
            if (loaded == null) {
                Toast.makeText(this@EditTagsActivity, R.string.song_not_found, Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }
            song = loaded
            if (loaded.isCloudStreaming) {
                Toast.makeText(this@EditTagsActivity, R.string.cloud_read_only, Toast.LENGTH_LONG)
                    .show()
                finish()
                return@launch
            }
            val tags = viewModel.loadTags(loaded)
            populate(tags)
        }
    }

    override fun onResume() {
        super.onResume()
        if (pendingSaveAfterAllFiles) {
            pendingSaveAfterAllFiles = false
            if (AllFilesAccess.isGranted()) checkStorageAndSave()
        }
    }

    private fun showAllFilesAccessDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.all_files_access_title)
            .setMessage(R.string.all_files_access_message)
            .setPositiveButton(R.string.all_files_access_open_settings) { _, _ ->
                if (!AllFilesAccess.openSettings(this)) {
                    pendingSaveAfterAllFiles = false
                    Toast.makeText(
                        this,
                        R.string.all_files_access_settings_error,
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            .setNegativeButton(R.string.all_files_access_later) { _, _ ->
                pendingSaveAfterAllFiles = false
            }
            .setOnCancelListener { pendingSaveAfterAllFiles = false }
            .show()
    }

    private fun populate(tags: EditableTags) {
        binding.editTitle.setText(tags.title)
        binding.editArtist.setText(tags.artist)
        binding.editAlbum.setText(tags.album)
        binding.editAlbumArtist.setText(tags.albumArtist)
        binding.editGenre.setText(tags.genre)
        binding.editYear.setText(tags.year)
        binding.editTrack.setText(tags.trackNumber)
        binding.editDisc.setText(tags.discNumber)
        binding.editComposer.setText(tags.composer)
        binding.editComment.setText(tags.comment)
        binding.editLyrics.setText(tags.lyrics)

        hasExistingArtwork = tags.artworkBytes != null
        if (hasExistingArtwork) {
            val bitmap = tags.artworkBytes?.let { CoverProcessor.decodePreview(it) }
            showCover(bitmap)
        } else {
            showCover(null)
        }
        updateCoverButtons()
    }

    /** Abre la cámara del sistema y guarda la foto en caché vía FileProvider. */
    private fun takeCoverPhoto() {
        val dir = File(cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "cover-${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        pendingPhotoUri = uri
        takePicture.launch(uri)
    }

    private fun loadPickedImage(uri: Uri) {
        lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openInputStream(uri)?.use {
                        it.readLimited(MAX_PICKED_IMAGE_BYTES)
                    }
                }.getOrNull()
            }
            applyCoverBytes(raw)
        }
    }

    private fun showCoverUrlDialog() {
        val dialogBinding = DialogCoverUrlBinding.inflate(layoutInflater)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.cover_url_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.cover_from_url) { _, _ ->
                loadCoverFromUrl(dialogBinding.coverUrlInput.text?.toString().orEmpty().trim())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun loadCoverFromUrl(urlText: String) {
        val safeUrl = SafeUrls.safeOrNull(urlText)
        if (safeUrl == null) {
            Toast.makeText(this, R.string.cover_url_invalid, Toast.LENGTH_SHORT).show()
            return
        }
        binding.chooseImage.isEnabled = false
        binding.coverFromUrl.isEnabled = false
        Toast.makeText(this, R.string.cover_url_loading, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    val request = Request.Builder()
                        .url(safeUrl)
                        .header("User-Agent", "Musicly/0.1")
                        .get()
                        .build()
                    coverClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@runCatching null
                        val body = response.body ?: return@runCatching null
                        if (body.contentLength() > MAX_COVER_URL_BYTES) return@runCatching null
                        body.byteStream().readLimited(MAX_COVER_URL_BYTES)
                    }
                }.getOrNull()
            }
            binding.chooseImage.isEnabled = true
            binding.coverFromUrl.isEnabled = true
            if (raw == null) {
                Toast.makeText(this@EditTagsActivity, R.string.cover_download_error, Toast.LENGTH_SHORT).show()
                return@launch
            }
            applyCoverBytes(raw)
        }
    }

    private fun applyCoverBytes(raw: ByteArray?) {
        lifecycleScope.launch {
            val processed = withContext(Dispatchers.IO) {
                raw?.let { runCatching { CoverProcessor.process(it) }.getOrNull() }
            }
            if (processed == null) {
                Toast.makeText(this@EditTagsActivity, R.string.cover_process_error, Toast.LENGTH_SHORT).show()
                return@launch
            }
            newArtwork = processed
            removeArtwork = false
            showCover(CoverProcessor.decodePreview(processed))
            updateCoverButtons()
        }
    }

    private fun showCover(bitmap: android.graphics.Bitmap?) {
        if (bitmap != null) {
            binding.coverPreview.setImageBitmap(bitmap)
            binding.coverPreview.visibility = View.VISIBLE
            binding.coverPlaceholder.visibility = View.GONE
            binding.coverHint.text = getString(R.string.cover_title)
        } else {
            binding.coverPreview.setImageDrawable(null)
            binding.coverPreview.visibility = View.GONE
            binding.coverPlaceholder.visibility = View.VISIBLE
            binding.coverHint.setText(R.string.cover_empty_hint)
        }
    }

    private fun updateCoverButtons() {
        val hasCover = newArtwork != null || (hasExistingArtwork && !removeArtwork)
        binding.removeImage.visibility = if (hasCover) View.VISIBLE else View.GONE
    }

    private fun onSaveClicked() {
        if (saving) return
        binding.titleLayout.error = null
        binding.yearLayout.error = null
        binding.trackLayout.error = null
        binding.discLayout.error = null

        val title = binding.editTitle.text?.toString().orEmpty().trim()
        if (title.isEmpty()) {
            binding.titleLayout.error = getString(R.string.title_required)
            return
        }
        val year = binding.editYear.text?.toString().orEmpty().trim()
        val track = binding.editTrack.text?.toString().orEmpty().trim()
        val disc = binding.editDisc.text?.toString().orEmpty().trim()
        var valid = true
        if (year.isNotEmpty() && year.toIntOrNull() == null) {
            binding.yearLayout.error = getString(R.string.invalid_number)
            valid = false
        }
        if (track.isNotEmpty() && track.toIntOrNull() == null) {
            binding.trackLayout.error = getString(R.string.invalid_number)
            valid = false
        }
        if (disc.isNotEmpty() && disc.toIntOrNull() == null) {
            binding.discLayout.error = getString(R.string.invalid_number)
            valid = false
        }
        if (!valid) return
        checkStorageAndSave()
    }

    private fun checkStorageAndSave() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val path = song?.filePath
        val storage = StorageAccess(this)
        if (storage.needsAccess(path)) {
            Toast.makeText(this, R.string.sd_access_needed, Toast.LENGTH_LONG).show()
            sdTreeLauncher.launch(storage.initialTreeUri(path))
            return
        }
        if (AllFilesAccess.needsAccessForInternal(path)) {
            pendingSaveAfterAllFiles = true
            showAllFilesAccessDialog()
            return
        }
        performSave()
    }

    private fun performSave() {
        val currentSong = song ?: return
        if (saving) return
        saving = true
        binding.saveButton.isEnabled = false
        binding.saveButton.text = getString(R.string.saving)

        val tags = EditableTags(
            title = binding.editTitle.text?.toString().orEmpty().trim(),
            artist = binding.editArtist.text?.toString().orEmpty().trim(),
            albumArtist = binding.editAlbumArtist.text?.toString().orEmpty().trim(),
            album = binding.editAlbum.text?.toString().orEmpty().trim(),
            genre = binding.editGenre.text?.toString().orEmpty().trim(),
            year = binding.editYear.text?.toString().orEmpty().trim(),
            trackNumber = binding.editTrack.text?.toString().orEmpty().trim(),
            discNumber = binding.editDisc.text?.toString().orEmpty().trim(),
            composer = binding.editComposer.text?.toString().orEmpty().trim(),
            comment = binding.editComment.text?.toString().orEmpty().trim(),
            lyrics = binding.editLyrics.text?.toString().orEmpty().trim(),
        )

        lifecycleScope.launch {
            val result = viewModel.save(currentSong, tags, newArtwork, removeArtwork)
            saving = false
            binding.saveButton.isEnabled = true
            binding.saveButton.setText(R.string.save_changes)
            result.onSuccess {
                Toast.makeText(this@EditTagsActivity, R.string.tags_saved, Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
                finish()
            }.onFailure { error ->
                Toast.makeText(
                    this@EditTagsActivity,
                    getString(R.string.tags_save_error, error.message.orEmpty()),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
}
