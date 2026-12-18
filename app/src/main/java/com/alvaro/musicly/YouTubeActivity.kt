package com.alvaro.musicly

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.alvaro.musicly.data.download.DownloadFormat
import com.alvaro.musicly.data.local.AppSettings
import com.alvaro.musicly.data.metadata.AlbumArtLoader
import com.alvaro.musicly.data.youtube.YouTubeAudio
import com.alvaro.musicly.data.youtube.YouTubeVideo
import com.alvaro.musicly.databinding.ActivityYoutubeBinding
import com.alvaro.musicly.databinding.DialogDownloadBinding
import com.alvaro.musicly.playback.PlaybackService
import com.alvaro.musicly.ui.common.MiniPlayerCoverLoader
import com.alvaro.musicly.ui.youtube.YouTubeAdapter
import com.alvaro.musicly.ui.youtube.YouTubeUiState
import com.alvaro.musicly.ui.youtube.YouTubeViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class YouTubeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityYoutubeBinding
    private val viewModel: YouTubeViewModel by viewModels()
    private lateinit var adapter: YouTubeAdapter

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var resolveJob: Job? = null
    private var lastQuery: String = ""

    private val settings by lazy { (application as MusiclyApp).settings }
    private val downloadRepository by lazy { (application as MusiclyApp).downloadRepository }
    private var pendingDownloadVideo: YouTubeVideo? = null

    private val writePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val video = pendingDownloadVideo
        pendingDownloadVideo = null
        if (video == null) return@registerForActivityResult
        if (granted) {
            showDownloadDialog(video)
        } else {
            Snackbar.make(
                binding.root,
                R.string.download_needs_write_permission,
                Snackbar.LENGTH_LONG,
            ).show()
        }
    }

    private val albumArtLoader by lazy { AlbumArtLoader(this) }
    private val miniCoverLoader by lazy {
        MiniPlayerCoverLoader(
            lifecycleScope,
            albumArtLoader,
            binding.miniPlayer.miniCover,
            binding.miniPlayer.miniCoverFallback,
        )
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = updateMiniPlayer()
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = updateMiniPlayer()
        override fun onPlaybackStateChanged(playbackState: Int) = updateMiniPlayer()
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = updateMiniPlayer()
        override fun onRepeatModeChanged(repeatMode: Int) = updateMiniPlayer()

        override fun onPlayerError(error: PlaybackException) {
            val cause = error.cause
            if (cause is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                android.util.Log.w(
                    "MusiclyYT",
                    "HTTP ${cause.responseCode} body=${cause.responseBody?.toString(Charsets.UTF_8)}",
                )
            }
            // Durante la resolución ya se gestiona el error con reintento/aviso.
            if (resolveJob?.isActive == true) return
            val message = when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                -> getString(R.string.youtube_error_network)

                else -> getString(R.string.youtube_error_playback)
            }
            Toast.makeText(this@YouTubeActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityYoutubeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = YouTubeAdapter(
            onClick = ::resolveAndPlay,
            onDownloadClick = ::onDownloadClick,
            onQueueClick = ::resolveAndEnqueue,
        )
        binding.resultList.adapter = adapter

        binding.searchButton.setOnClickListener { search() }
        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                search()
                true
            } else {
                false
            }
        }
        binding.searchInput.doAfterTextChanged { text ->
            if (text.isNullOrBlank() && lastQuery.isNotEmpty()) {
                lastQuery = ""
                viewModel.cancelSearch()
            }
        }
        binding.retryButton.setOnClickListener { viewModel.search(lastQuery) }

        binding.miniPlayer.miniPlayPause.setOnClickListener {
            val player = controller ?: return@setOnClickListener
            when {
                player.isPlaying -> player.pause()
                player.playbackState == Player.STATE_IDLE -> {
                    player.prepare()
                    player.play()
                }
                else -> player.play()
            }
        }
        binding.miniPlayer.miniPrevious.setOnClickListener {
            controller?.let { player ->
                if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem()
                else player.seekTo(0)
            }
        }
        binding.miniPlayer.miniNext.setOnClickListener {
            controller?.let { player ->
                if (player.hasNextMediaItem()) player.seekToNextMediaItem()
            }
        }
        binding.miniPlayer.miniClose.setOnClickListener {
            val player = controller ?: return@setOnClickListener
            player.pause()
            player.clearMediaItems()
            binding.miniPlayer.root.visibility = View.GONE
            miniCoverLoader.clear()
        }
        binding.miniPlayer.root.setOnClickListener {
            startActivity(Intent(this, NowPlayingActivity::class.java))
        }

        observeState()
        connectController()
    }

    override fun onDestroy() {
        resolveJob?.cancel()
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        super.onDestroy()
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener({
            controller = controllerFuture?.get()?.also { it.addListener(playerListener) }
            updateMiniPlayer()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun updateMiniPlayer() {
        val player = controller
        val item = player?.currentMediaItem
        if (player == null || item == null) {
            binding.miniPlayer.root.visibility = View.GONE
            miniCoverLoader.clear()
            return
        }
        binding.miniPlayer.root.visibility = View.VISIBLE
        binding.miniPlayer.miniTitle.text = item.mediaMetadata.title
        binding.miniPlayer.miniArtist.text = item.mediaMetadata.artist
        miniCoverLoader.load(item)

        val playing = player.isPlaying
        binding.miniPlayer.miniPlayPause.setImageResource(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play,
        )
        binding.miniPlayer.miniPlayPause.contentDescription =
            getString(if (playing) R.string.pause else R.string.play)
    }

    private fun search() {
        val query = binding.searchInput.text?.toString().orEmpty().trim()
        if (query.isEmpty()) {
            binding.searchInput.requestFocus()
            return
        }
        lastQuery = query
        hideKeyboard()
        viewModel.search(query)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java) ?: return
        imm.hideSoftInputFromWindow(binding.searchInput.windowToken, 0)
        binding.searchInput.clearFocus()
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect(::render)
            }
        }
    }

    private fun render(state: YouTubeUiState) {
        when (state) {
            is YouTubeUiState.Idle -> {
                binding.progress.visibility = View.GONE
                binding.resultList.visibility = View.GONE
                binding.statusState.visibility = View.VISIBLE
                binding.statusTitle.setText(R.string.youtube_idle_title)
                binding.statusBody.setText(R.string.youtube_idle_body)
                binding.retryButton.visibility = View.GONE
                adapter.submitList(emptyList())
            }
            is YouTubeUiState.Loading -> {
                binding.progress.visibility = View.VISIBLE
                binding.retryButton.visibility = View.GONE
            }
            is YouTubeUiState.Success -> {
                binding.progress.visibility = View.GONE
                adapter.submitList(state.videos)
                if (state.videos.isEmpty()) {
                    binding.resultList.visibility = View.GONE
                    binding.statusState.visibility = View.VISIBLE
                    binding.statusTitle.setText(R.string.youtube_no_results_title)
                    binding.statusBody.text = getString(R.string.youtube_no_results_body, state.query)
                    binding.retryButton.visibility = View.GONE
                } else {
                    binding.statusState.visibility = View.GONE
                    binding.resultList.visibility = View.VISIBLE
                }
            }
            is YouTubeUiState.Error -> {
                binding.progress.visibility = View.GONE
                binding.resultList.visibility = View.GONE
                binding.statusState.visibility = View.VISIBLE
                binding.statusTitle.setText(R.string.youtube_error_title)
                binding.statusBody.text = state.message
                binding.retryButton.visibility = View.VISIBLE
            }
        }
    }

    private fun resolveAndPlay(video: YouTubeVideo) {
        val repository = (application as MusiclyApp).youTubeRepository
        resolveJob?.cancel()
        adapter.setResolving(video.videoId)
        resolveJob = lifecycleScope.launch {
            try {
                persistLocalQueue()
                // YouTube puede rechazar una URL concreta (HTTP 403) de forma
                // intermitente; una extracción nueva suele funcionar.
                var attempt = 0
                while (true) {
                    val audio = repository.resolveAudio(video)
                    val started = withTimeoutOrNull(PLAYBACK_TIMEOUT_MS) {
                        tryPlay(toMediaItem(video, audio))
                    } ?: false
                    if (started) {
                        adapter.setResolving(null)
                        return@launch
                    }
                    attempt++
                    if (attempt > MAX_RETRIES) {
                        adapter.setResolving(null)
                        Snackbar.make(
                            binding.root,
                            R.string.youtube_error_playback,
                            Snackbar.LENGTH_LONG,
                        ).show()
                        return@launch
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                adapter.setResolving(null)
                Snackbar.make(
                    binding.root,
                    getString(
                        R.string.youtube_play_error,
                        e.message ?: e.javaClass.simpleName,
                    ),
                    Snackbar.LENGTH_LONG,
                ).show()
            }
        }
    }

    /** Añade un vídeo de YouTube a la cola sin cortar la reproducción actual. */
    private fun resolveAndEnqueue(video: YouTubeVideo) {
        val repository = (application as MusiclyApp).youTubeRepository
        resolveJob?.cancel()
        adapter.setResolving(video.videoId)
        resolveJob = lifecycleScope.launch {
            try {
                val audio = repository.resolveAudio(video)
                val player = controller
                if (player == null) {
                    Snackbar.make(binding.root, R.string.youtube_error_playback, Snackbar.LENGTH_LONG).show()
                    return@launch
                }
                val wasEmpty = player.mediaItemCount == 0
                player.addMediaItem(toMediaItem(video, audio))
                if (wasEmpty) {
                    player.prepare()
                    player.play()
                }
                Snackbar.make(
                    binding.root,
                    R.string.youtube_added_to_queue,
                    Snackbar.LENGTH_SHORT,
                ).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Snackbar.make(
                    binding.root,
                    getString(R.string.youtube_play_error, e.message ?: e.javaClass.simpleName),
                    Snackbar.LENGTH_LONG,
                ).show()
            } finally {
                adapter.setResolving(null)
            }
        }
    }

    private fun onDownloadClick(video: YouTubeVideo) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadVideo = video
            writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        showDownloadDialog(video)
    }

    private fun showDownloadDialog(video: YouTubeVideo) {
        val dialogBinding = DialogDownloadBinding.inflate(layoutInflater)
        dialogBinding.downloadTitle.text = video.title
        dialogBinding.formatMp3.isChecked = settings.downloadFormat == AppSettings.FORMAT_MP3
        dialogBinding.formatOriginal.isChecked = settings.downloadFormat != AppSettings.FORMAT_MP3
        val bitrateValues = intArrayOf(128, 192, 256, 320)
        val bitrateLabels = bitrateValues.map { getString(R.string.download_bitrate_option, it) }
        dialogBinding.bitrateDropdown.setAdapter(
            android.widget.ArrayAdapter(
                this,
                android.R.layout.simple_list_item_1,
                bitrateLabels,
            ),
        )
        val currentBitrate = bitrateValues
            .indexOf(settings.downloadBitrateKbps).takeIf { it >= 0 } ?: 1
        dialogBinding.bitrateDropdown.setText(bitrateLabels[currentBitrate], false)
        updateBitrateEnabled(dialogBinding)
        dialogBinding.formatGroup.setOnCheckedChangeListener { _, _ ->
            updateBitrateEnabled(dialogBinding)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.download_dialog_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.download) { _, _ ->
                val format = if (dialogBinding.formatMp3.isChecked) {
                    DownloadFormat.MP3
                } else {
                    DownloadFormat.ORIGINAL
                }
                val bitrate = bitrateValues
                    .getOrNull(bitrateLabels.indexOf(dialogBinding.bitrateDropdown.text.toString()))
                    ?: 192
                lifecycleScope.launch {
                    try {
                        downloadRepository.enqueue(video, format, bitrate)
                        Snackbar.make(
                            binding.root,
                            R.string.download_enqueued,
                            Snackbar.LENGTH_SHORT,
                        ).show()
                    } catch (e: Exception) {
                        Snackbar.make(
                            binding.root,
                            getString(
                                R.string.download_prepare_error,
                                e.message ?: e.javaClass.simpleName,
                            ),
                            Snackbar.LENGTH_LONG,
                        ).show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updateBitrateEnabled(dialogBinding: DialogDownloadBinding) {
        val enabled = dialogBinding.formatMp3.isChecked
        dialogBinding.bitrateLayout.isEnabled = enabled
        dialogBinding.bitrateLayout.alpha = if (enabled) 1f else 0.4f
    }

    private fun toMediaItem(video: YouTubeVideo, audio: YouTubeAudio): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(video.title)
            .setArtist(video.uploader)
            .setDurationMs(video.durationSeconds * 1000)
            .setArtworkUri(video.thumbnailUrl?.toUri())
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
        return MediaItem.Builder()
            .setMediaId("yt:${video.videoId}")
            .setUri(audio.url)
            .setMediaMetadata(metadata)
            .build()
    }

    /** Prepara el elemento y espera a que esté listo; false si da error antes. */
    private suspend fun tryPlay(item: MediaItem): Boolean = suspendCancellableCoroutine { cont ->
        val player = controller
        if (player == null) {
            cont.resume(false)
            return@suspendCancellableCoroutine
        }
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    player.removeListener(this)
                    if (cont.isActive) cont.resume(true)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                player.removeListener(this)
                if (cont.isActive) cont.resume(false)
            }
        }
        cont.invokeOnCancellation {
            player.removeListener(listener)
            player.stop()
        }
        player.addListener(listener)
        player.setMediaItem(item)
        player.prepare()
        player.play()
    }

    /**
     * Guarda la cola local actual antes de sustituirla por el streaming de YouTube,
     * para poder restaurarla la próxima vez que se abra la app.
     */
    private fun persistLocalQueue() {
        val player = controller ?: return
        if (player.mediaItemCount == 0) return
        val ids = (0 until player.mediaItemCount).mapNotNull { index ->
            player.getMediaItemAt(index).mediaId.toLongOrNull()
        }
        if (ids.size != player.mediaItemCount) return
        val repository = (application as MusiclyApp).libraryRepository
        val currentIndex = player.currentMediaItemIndex
        val position = player.currentPosition
        val shuffle = player.shuffleModeEnabled
        val repeat = player.repeatMode
        lifecycleScope.launch {
            repository.saveQueue(ids, currentIndex, position, shuffle, repeat)
        }
    }

    private companion object {
        const val PLAYBACK_TIMEOUT_MS = 25_000L
        const val MAX_RETRIES = 1
    }
}
