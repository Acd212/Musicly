package com.alvaro.musicly

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.Manifest
import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.view.View
import android.widget.Toast
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.alvaro.musicly.ui.common.BaseActivity
import com.alvaro.musicly.ui.common.BlurUtils
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.Coil
import coil.load
import coil.request.ImageRequest
import com.alvaro.musicly.data.metadata.AlbumArtLoader
import com.alvaro.musicly.data.cloud.CloudDownloadService
import com.alvaro.musicly.data.cloud.RemoteStatus
import com.alvaro.musicly.data.download.DownloadFormat
import com.alvaro.musicly.data.local.AppSettings
import com.alvaro.musicly.data.youtube.YouTubeVideo
import com.alvaro.musicly.databinding.ActivityNowPlayingBinding
import com.alvaro.musicly.databinding.DialogDownloadBinding
import com.alvaro.musicly.databinding.DialogLyricsBinding
import com.alvaro.musicly.playback.PlaybackService
import com.alvaro.musicly.playback.PlaybackPlanner
import com.alvaro.musicly.playback.QueueMarkers
import com.alvaro.musicly.playback.SongMediaItems
import com.alvaro.musicly.ui.queue.QueueEditor
import com.alvaro.musicly.ui.nowplaying.NowPlayingViewModel
import com.alvaro.musicly.util.formatDuration
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NowPlayingActivity : BaseActivity() {

    private lateinit var binding: ActivityNowPlayingBinding
    private val viewModel: NowPlayingViewModel by viewModels()
    private val albumArtLoader by lazy { AlbumArtLoader(this) }

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var currentSongId: Long? = null
    private var remoteStatus: RemoteStatus = RemoteStatus.Empty
    private var coverJob: Job? = null
    private var blurJob: Job? = null
    private val blurCache = object : LruCache<String, Bitmap>(4) {}
    private var lastPosition = -1L
    private var lastTimerTitle: String? = null
    private var pendingDownloadVideo: YouTubeVideo? = null

    private val writePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val video = pendingDownloadVideo
            pendingDownloadVideo = null
            if (granted && video != null) {
                showDownloadDialog(video)
            } else {
                Toast.makeText(this, R.string.write_permission_needed, Toast.LENGTH_LONG).show()
            }
        }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = bindCurrent()
        override fun onIsPlayingChanged(isPlaying: Boolean) = updatePlayPause()
        override fun onPlaybackStateChanged(playbackState: Int) = updatePlayPause()
        override fun onRepeatModeChanged(repeatMode: Int) = updateModes()
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = updateModes()
        override fun onPlayerError(error: PlaybackException) {
            val message = if (controller?.currentMediaItem?.let(SongMediaItems::isCloudStreaming) == true) {
                R.string.cloud_unavailable_error
            } else {
                R.string.youtube_error_playback
            }
            Toast.makeText(this@NowPlayingActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNowPlayingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_now_playing)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_favorite -> {
                    currentSongId?.let(viewModel::toggleFavorite)
                    true
                }
                R.id.action_queue -> {
                    startActivity(Intent(this, QueueActivity::class.java))
                    true
                }
                R.id.action_effects -> {
                    startActivity(Intent(this, EffectsActivity::class.java))
                    true
                }
                R.id.action_timer -> {
                    showSleepTimerDialog()
                    true
                }
                R.id.action_speed -> {
                    showSpeedDialog()
                    true
                }
                R.id.action_lyrics -> {
                    val id = currentSongId
                    if (id != null) {
                        lifecycleScope.launch {
                            showLyricsDialog(viewModel.loadLyrics(id))
                        }
                    } else {
                        Toast.makeText(this, R.string.song_not_found, Toast.LENGTH_SHORT).show()
                    }
                    true
                }
                R.id.action_edit_tags -> {
                    currentSongId?.let { id ->
                        startActivity(
                            Intent(this, EditTagsActivity::class.java)
                                .putExtra(EditTagsActivity.EXTRA_SONG_ID, id),
                        )
                    } ?: Toast.makeText(this, R.string.song_not_found, Toast.LENGTH_SHORT).show()
                    true
                }
                R.id.action_add_to_queue -> {
                    val player = controller
                    val mediaItem = player?.currentMediaItem
                    if (player != null && mediaItem != null) {
                        if (player.shuffleModeEnabled) {
                            player.shuffleModeEnabled = false
                            Toast.makeText(
                                this,
                                R.string.shuffle_off_for_queue,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        QueueEditor.addManual(
                            player,
                            listOf(QueueMarkers.markManual(mediaItem)),
                        )
                        if (player.playbackState == Player.STATE_IDLE) player.prepare()
                        Toast.makeText(this, R.string.song_added_to_queue, Toast.LENGTH_SHORT).show()
                    }
                    true
                }
                R.id.action_download -> {
                    onDownloadCurrent()
                    true
                }
                R.id.action_search_metadata -> {
                    currentSongId?.let { id ->
                        startActivity(
                            Intent(this, SearchMetadataActivity::class.java)
                                .putExtra(SearchMetadataActivity.EXTRA_SONG_ID, id),
                        )
                    } ?: Toast.makeText(this, R.string.song_not_found, Toast.LENGTH_SHORT).show()
                    true
                }
                else -> false
            }
        }

        binding.npPlayPause.setOnClickListener {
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
        binding.npPrevious.setOnClickListener { seekPrevious() }
        binding.npNext.setOnClickListener { seekNext() }
        binding.npArtist.setOnClickListener { openGroupInLibrary(MainActivity.EXTRA_OPEN_ARTIST) }
        binding.npAlbum.setOnClickListener { openGroupInLibrary(MainActivity.EXTRA_OPEN_ALBUM) }
        binding.npShuffle.setOnClickListener {
            controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
        }
        binding.npRepeat.setOnClickListener {
            controller?.let { player ->
                player.repeatMode = when (player.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            }
        }
        binding.seekSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) controller?.seekTo(value.toLong())
        }

        observeFavorites()
        observeRemoteStatus()
        connectController()
        observeProgress()
    }

    override fun onResume() {
        super.onResume()
        // Relee el ajuste por si se cambió en Ajustes mientras la pantalla estaba abierta.
        updateBlurBackground()
    }

    override fun onDestroy() {
        coverJob?.cancel()
        blurJob?.cancel()
        blurCache.evictAll()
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
            if (controller?.currentMediaItem == null) {
                finish()
            } else {
                bindCurrent()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun observeFavorites() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.favoriteIds.collect { ids ->
                    currentSongId?.let { updateFavorite(ids.contains(it)) }
                }
            }
        }
    }

    private fun observeProgress() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    updateProgress()
                    updateTimerMenu()
                    delay(500)
                }
            }
        }
    }

    private fun observeRemoteStatus() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                (application as MusiclyApp).remoteStatus.collect { status ->
                    remoteStatus = status
                }
            }
        }
    }

    private fun bindCurrent() {
        val player = controller ?: return
        val item = player.currentMediaItem ?: return

        currentSongId = item.mediaId.toLongOrNull()
        val isLocal = currentSongId != null
        val isYouTube = item.mediaId.startsWith("yt:")
        val isCloud = SongMediaItems.isCloudStreaming(item)
        // Las pistas en streaming de Drive son de solo lectura.
        val editable = isLocal && !isCloud
        binding.toolbar.menu.findItem(R.id.action_favorite)?.isVisible = isLocal
        binding.toolbar.menu.findItem(R.id.action_lyrics)?.isVisible = editable
        binding.toolbar.menu.findItem(R.id.action_edit_tags)?.isVisible = editable
        binding.toolbar.menu.findItem(R.id.action_search_metadata)?.isVisible = editable
        binding.toolbar.menu.findItem(R.id.action_download)?.isVisible = isYouTube || isCloud
        binding.npTitle.text = item.mediaMetadata.title
        binding.npArtist.text = item.mediaMetadata.artist
        binding.npAlbum.text = item.mediaMetadata.albumTitle
        binding.npAlbum.visibility =
            if (item.mediaMetadata.albumTitle.isNullOrBlank()) View.GONE else View.VISIBLE

        val duration = player.duration.coerceAtLeast(0)
        // Primero se reinicia el valor para que nunca quede fuera del nuevo rango
        // del Slider (Material lanza IllegalStateException al dibujar si value > valueTo).
        binding.seekSlider.value = 0f
        binding.seekSlider.valueTo = if (duration > 0) duration.toFloat() else 1f
        binding.currentTime.text = formatDuration(0)
        binding.totalTime.text = formatDuration(duration)

        loadCover(item)
        updatePlayPause()
        updateModes()
        currentSongId?.let { id -> updateFavorite(viewModel.favoriteIds.value.contains(id)) }
    }

    private fun loadCover(item: MediaItem) {
        val mediaId = item.mediaId.toLongOrNull()
        val uri = item.localConfiguration?.uri?.toString()
        val artworkUri = item.mediaMetadata.artworkUri?.toString()
        coverJob?.cancel()

        if (mediaId != null && uri != null && !SongMediaItems.isCloudStreaming(item)) {
            coverJob = lifecycleScope.launch {
                val bitmap = albumArtLoader.load(mediaId, uri)
                if (bitmap != null) {
                    binding.coverArt.setImageBitmap(bitmap)
                    binding.coverArt.visibility = View.VISIBLE
                    binding.coverFallback.visibility = View.GONE
                } else {
                    binding.coverArt.visibility = View.GONE
                    binding.coverFallback.visibility = View.VISIBLE
                }
            }
        } else if (artworkUri != null) {
            // Miniatura de YouTube (u otra imagen remota).
            binding.coverArt.visibility = View.VISIBLE
            binding.coverFallback.visibility = View.GONE
            binding.coverArt.load(artworkUri) {
                crossfade(false)
                listener(
                    onError = { _, _ ->
                        binding.coverArt.visibility = View.GONE
                        binding.coverFallback.visibility = View.VISIBLE
                    },
                )
            }
        } else {
            binding.coverArt.setImageDrawable(null)
            binding.coverArt.visibility = View.GONE
            binding.coverFallback.visibility = View.VISIBLE
        }
        updateBlurBackground()
    }

    /** Aplica o retira el fondo difuminado según el ajuste y la pista actual. */
    private fun updateBlurBackground() {
        val enabled = (application as MusiclyApp).settings.nowPlayingBlurBackground
        if (!enabled) {
            blurJob?.cancel()
            binding.npBlurBackground.visibility = View.GONE
            binding.npScrim.visibility = View.GONE
            return
        }
        controller?.currentMediaItem?.let(::loadBlur)
    }

    private fun loadBlur(item: MediaItem) {
        val key = item.mediaId
        blurCache.get(key)?.let {
            showBlur(it)
            return
        }
        blurJob?.cancel()
        blurJob = lifecycleScope.launch {
            val cover = coverBitmap(item) ?: return@launch
            val prepared = withContext(Dispatchers.Default) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // API 31+ difumina la vista con RenderEffect: basta con reducirla.
                    BlurUtils.downscale(cover, 512)
                } else {
                    BlurUtils.blur(cover, radius = 20)
                }
            }
            if (controller?.currentMediaItem?.mediaId != key) return@launch
            blurCache.put(key, prepared)
            showBlur(prepared)
        }
    }

    /** Carátula incrustada (local) o miniatura remota (YouTube) como bitmap. */
    private suspend fun coverBitmap(item: MediaItem): Bitmap? {
        val mediaId = item.mediaId.toLongOrNull()
        val uri = item.localConfiguration?.uri?.toString()
        if (mediaId != null && uri != null && !SongMediaItems.isCloudStreaming(item)) {
            return albumArtLoader.load(mediaId, uri)
        }
        val artwork = item.mediaMetadata.artworkUri?.toString() ?: return null
        val result = Coil.imageLoader(this).execute(
            ImageRequest.Builder(this)
                .data(artwork)
                .allowHardware(false)
                .build(),
        )
        return (result.drawable as? BitmapDrawable)?.bitmap
    }

    private fun showBlur(bitmap: Bitmap) {
        binding.npBlurBackground.setImageBitmap(bitmap)
        binding.npBlurBackground.visibility = View.VISIBLE
        binding.npScrim.visibility = View.VISIBLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.npBlurBackground.setRenderEffect(
                RenderEffect.createBlurEffect(40f, 40f, Shader.TileMode.CLAMP),
            )
        }
    }

    private fun updateProgress() {
        val player = controller ?: return
        val duration = player.duration
        if (duration > 0) {
            val newTo = duration.toFloat()
            if (binding.seekSlider.valueTo != newTo) {
                binding.seekSlider.value = 0f
                binding.seekSlider.valueTo = newTo
                lastPosition = -1L
            }
            val position = player.currentPosition.coerceIn(0L, duration)
            // Evita invalidaciones de accesibilidad cada 500 ms con el mismo valor.
            if (position != lastPosition) {
                lastPosition = position
                binding.seekSlider.value = position.toFloat().coerceIn(0f, newTo)
                binding.currentTime.text = formatDuration(position)
            }
            binding.totalTime.text = formatDuration(duration)
        }
    }

    private fun updatePlayPause() {
        val player = controller ?: return
        val playing = player.isPlaying
        binding.npPlayPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        binding.npPlayPause.contentDescription = getString(if (playing) R.string.pause else R.string.play)
    }

    private fun updateModes() {
        val player = controller ?: return

        val shuffle = player.shuffleModeEnabled
        binding.npShuffle.alpha = if (shuffle) 1f else 0.5f
        binding.npShuffle.contentDescription =
            getString(if (shuffle) R.string.shuffle_on else R.string.shuffle_off)

        val repeatMode = player.repeatMode
        binding.npRepeat.setImageResource(
            if (repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat,
        )
        binding.npRepeat.alpha = if (repeatMode == Player.REPEAT_MODE_OFF) 0.5f else 1f
        binding.npRepeat.contentDescription = getString(
            when (repeatMode) {
                Player.REPEAT_MODE_ONE -> R.string.repeat_one
                Player.REPEAT_MODE_ALL -> R.string.repeat_all
                else -> R.string.repeat_off
            },
        )
    }

    private fun openGroupInLibrary(extra: String) {
        if (currentSongId == null) return
        val metadata = controller?.currentMediaItem?.mediaMetadata ?: return
        val value = when (extra) {
            MainActivity.EXTRA_OPEN_ARTIST -> metadata.artist?.toString()
            else -> metadata.albumTitle?.toString()
        }?.trim()?.takeIf { it.isNotEmpty() } ?: return
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(extra, value),
        )
    }

    private fun onDownloadCurrent() {
        val item = controller?.currentMediaItem ?: return
        if (SongMediaItems.isCloudStreaming(item)) {
            if (!remoteStatus.isCloudDownloadAllowed()) {
                Toast.makeText(
                    this,
                    if (remoteStatus.online) {
                        R.string.cloud_download_requires_ready
                    } else {
                        R.string.cloud_download_cancelled_offline
                    },
                    Toast.LENGTH_LONG,
                ).show()
                return
            }
            val songId = item.mediaId.toLongOrNull() ?: return
            CloudDownloadService.enqueueSong(this, songId)
            Toast.makeText(this, R.string.cloud_download_started, Toast.LENGTH_SHORT).show()
            return
        }
        if (!item.mediaId.startsWith("yt:")) return
        val videoId = item.mediaId.removePrefix("yt:")
        val video = YouTubeVideo(
            videoId = videoId,
            url = "https://www.youtube.com/watch?v=$videoId",
            title = item.mediaMetadata.title?.toString().orEmpty(),
            uploader = item.mediaMetadata.artist?.toString().orEmpty(),
            durationSeconds = (item.mediaMetadata.durationMs ?: 0L) / 1000,
            thumbnailUrl = item.mediaMetadata.artworkUri?.toString(),
        )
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
        val app = application as MusiclyApp
        val settings = app.settings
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
        val updateBitrate = {
            val enabled = dialogBinding.formatMp3.isChecked
            dialogBinding.bitrateLayout.isEnabled = enabled
            dialogBinding.bitrateLayout.alpha = if (enabled) 1f else 0.4f
        }
        updateBitrate()
        dialogBinding.formatGroup.setOnCheckedChangeListener { _, _ -> updateBitrate() }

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
                        app.downloadRepository.enqueue(video, format, bitrate)
                        Toast.makeText(
                            this@NowPlayingActivity,
                            R.string.download_enqueued,
                            Toast.LENGTH_SHORT,
                        ).show()
                    } catch (e: Exception) {
                        Toast.makeText(
                            this@NowPlayingActivity,
                            getString(
                                R.string.download_prepare_error,
                                e.message ?: e.javaClass.simpleName,
                            ),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun seekPrevious() {
        val player = controller ?: return
        if (player.currentPosition > 3_000) {
            player.seekTo(0)
            return
        }
        if (player.hasPreviousMediaItem()) {
            player.seekToPreviousMediaItem()
            return
        }
        lifecycleScope.launch { playAdjacentFromLibrary(-1) }
    }

    private fun seekNext() {
        val player = controller ?: return
        if (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
            return
        }
        lifecycleScope.launch { playAdjacentFromLibrary(1) }
    }

    /** Añade y reproduce la canción vecina de la biblioteca cuando la cola no tiene más. */
    private suspend fun playAdjacentFromLibrary(offset: Int) {
        val player = controller ?: return
        val currentId = player.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        val songs = viewModel.allSongs()
        val index = songs.indexOfFirst { it.mediaId == currentId }
        if (index < 0) return
        val repeatAll = player.repeatMode != Player.REPEAT_MODE_OFF
        val next: (Int) -> Int = { i ->
            val raw = i + offset
            when {
                raw in songs.indices -> raw
                repeatAll -> if (offset > 0) 0 else songs.lastIndex
                else -> PlaybackPlanner.NO_INDEX
            }
        }
        val available: (Int) -> Boolean = { i ->
            val song = songs[i]
            remoteStatus.isVisibleInLibrary(song) && remoteStatus.reasonFor(song) == null
        }
        // Salta direccionalmente las no disponibles con tope de un ciclo completo.
        val target = PlaybackPlanner.findAvailable(index, songs.size, next, available)
        if (target == null) {
            Snackbar.make(
                binding.root,
                R.string.playback_no_available_offline,
                Snackbar.LENGTH_LONG,
            ).show()
            return
        }
        if (target == index) return
        val song = songs[target]
        val item = SongMediaItems.mediaItem(song)
        val currentIndex = player.currentMediaItemIndex
        val existing = (0 until player.mediaItemCount).firstOrNull { i ->
            player.getMediaItemAt(i).mediaId == song.mediaId.toString() &&
                if (offset < 0) i < currentIndex else i > currentIndex
        }
        if (existing != null) {
            player.seekTo(existing, 0L)
            player.play()
            return
        }
        val insertAt = (if (offset < 0) currentIndex else currentIndex + 1)
            .coerceIn(0, player.mediaItemCount)
        player.addMediaItem(insertAt, item)
        player.seekTo(insertAt, 0L)
        player.play()
    }

    private fun showSpeedDialog() {
        val player = controller ?: return
        val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        val labels = speeds.map {
            getString(R.string.speed_option, it.toString().removeSuffix(".0"))
        }.toTypedArray()
        val current = player.playbackParameters.speed
        val checked = speeds.indexOfFirst { kotlin.math.abs(it - current) < 0.01f }
            .takeIf { it >= 0 } ?: 2
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.speed_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                player.setPlaybackSpeed(speeds[which])
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showLyricsDialog(lyrics: String?) {
        val dialogBinding = DialogLyricsBinding.inflate(layoutInflater)
        dialogBinding.lyricsText.text = lyrics ?: getString(R.string.lyrics_empty)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.lyrics_title)
            .setView(dialogBinding.root)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun updateTimerMenu() {
        val remaining = PlaybackService.instance?.sleepTimerRemainingMs() ?: 0L
        val item = binding.toolbar.menu.findItem(R.id.action_timer) ?: return
        val title = if (remaining > 0) {
            getString(R.string.timer_active, formatDuration(remaining))
        } else {
            getString(R.string.sleep_timer)
        }
        if (title != lastTimerTitle) {
            lastTimerTitle = title
            item.title = title
        }
    }

    private fun showSleepTimerDialog() {
        val remaining = PlaybackService.instance?.sleepTimerRemainingMs() ?: 0L
        val active = remaining > 0
        val minuteOptions = intArrayOf(5, 10, 15, 30, 60)
        val labels = buildList {
            if (active) add(getString(R.string.timer_disable))
            minuteOptions.forEach { add(getString(R.string.timer_minutes, it)) }
        }.toTypedArray()
        val offset = if (active) 1 else 0

        AlertDialog.Builder(this)
            .setTitle(R.string.sleep_timer)
            .setItems(labels) { dialog, which ->
                if (active && which == 0) {
                    PlaybackService.instance?.cancelSleepTimer()
                    Toast.makeText(this, R.string.timer_cancelled, Toast.LENGTH_SHORT).show()
                } else {
                    val minutes = minuteOptions[which - offset]
                    PlaybackService.instance?.setSleepTimer(minutes)
                    Toast.makeText(
                        this,
                        getString(R.string.timer_set, minutes),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                updateTimerMenu()
                dialog.dismiss()
            }
            .show()
    }

    private fun updateFavorite(isFavorite: Boolean) {
        binding.toolbar.menu.findItem(R.id.action_favorite)?.apply {
            setIcon(if (isFavorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
            title = getString(if (isFavorite) R.string.remove_favorite else R.string.add_favorite)
        }
    }
}
