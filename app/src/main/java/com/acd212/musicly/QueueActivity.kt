package com.acd212.musicly

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.acd212.musicly.databinding.ActivityQueueBinding
import com.acd212.musicly.databinding.DialogEditTextBinding
import com.acd212.musicly.data.cloud.CloudDownloadService
import com.acd212.musicly.data.cloud.RemoteStatus
import com.acd212.musicly.data.local.PlaylistAppend
import com.acd212.musicly.data.local.PlaylistSummary
import com.acd212.musicly.data.local.PlaylistYouTubeItem
import com.acd212.musicly.data.youtube.YouTubeVideo
import com.acd212.musicly.ui.common.BaseActivity
import com.acd212.musicly.ui.common.MiniPlayerController
import com.acd212.musicly.ui.downloads.DownloadRequestDialog
import com.acd212.musicly.ui.queue.QueueAdapter
import com.acd212.musicly.ui.queue.QueueEditor
import com.acd212.musicly.ui.queue.QueueEntry
import com.acd212.musicly.playback.QueueMarkers
import com.acd212.musicly.playback.SongMediaItems
import com.acd212.musicly.ui.queue.QueueModel
import com.acd212.musicly.ui.queue.QueueViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch

class QueueActivity : BaseActivity() {

    private lateinit var binding: ActivityQueueBinding
    private val viewModel: QueueViewModel by viewModels()
    private lateinit var adapter: QueueAdapter
    private lateinit var miniPlayer: MiniPlayerController

    private val controller: MediaController? get() = miniPlayer.controller
    private val app get() = application as MusiclyApp
    private val downloadRepository get() = app.downloadRepository
    private val appSettings get() = app.settings

    private var currentEntries: List<QueueEntry> = emptyList()
    private var remoteStatus: RemoteStatus = RemoteStatus.Empty
    private var scrolledToCurrent = false
    private var lastRefreshSignature: String? = null
    private var pendingBatch: List<YouTubeVideo> = emptyList()
    private var pendingSingle: QueueEntry? = null

    private val writePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val single = pendingSingle
            val batch = pendingBatch
            pendingSingle = null
            pendingBatch = emptyList()
            if (!granted) {
                Snackbar.make(
                    binding.root,
                    R.string.download_needs_write_permission,
                    Snackbar.LENGTH_LONG,
                ).show()
                return@registerForActivityResult
            }
            single?.let(::showDownloadFor)
            if (batch.isNotEmpty()) showBatchDialog(batch)
        }

    private val playerListener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) = refreshQueue()
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) =
            refreshQueue()
        override fun onIsPlayingChanged(isPlaying: Boolean) = refreshIndicator()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityQueueBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_queue)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_download_youtube -> {
                    downloadYouTubeQueue()
                    true
                }
                R.id.action_save_queue -> {
                    showSaveDialog()
                    true
                }
                R.id.action_clear_queue -> {
                    confirmClearQueue()
                    true
                }
                else -> false
            }
        }
        binding.toolbar.menu.findItem(R.id.action_download_youtube)?.isVisible = false

        lateinit var touchHelper: ItemTouchHelper
        adapter = QueueAdapter(
            onPlay = { entry ->
                val reason = remoteStatus.reasonForQueue(
                    mediaKey = entry.mediaKey,
                    isCloudStreaming = entry.isCloudStreaming,
                    isYouTube = entry.isYouTube,
                    cloudAvailable = entry.cloudAvailable,
                )
                if (reason != null) {
                    Snackbar.make(binding.root, reason.messageRes, Snackbar.LENGTH_SHORT).show()
                } else {
                    controller?.let { player ->
                        if (entry.index != player.currentMediaItemIndex) {
                            player.seekTo(entry.index, 0L)
                            player.play()
                        }
                    }
                }
            },
            onRemove = { index ->
                controller?.removeMediaItem(index)
                refreshQueue()
            },
            onStartDrag = { holder -> touchHelper.startDrag(holder) },
            onDownload = ::onQueueDownload,
        )
        binding.queueList.layoutManager = LinearLayoutManager(this)
        binding.queueList.adapter = adapter
        touchHelper = attachDragAndDrop()

        miniPlayer = MiniPlayerController(this, binding.miniPlayer) { connected ->
            connected.addListener(playerListener)
            refreshQueue()
        }
        miniPlayer.connect()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.remoteStatus
                    .collect { status ->
                        remoteStatus = status
                        adapter.setRemoteStatus(status)
                        refreshQueue()
                    }
            }
        }
    }

    override fun onDestroy() {
        miniPlayer.release()
        super.onDestroy()
    }

    private fun attachDragAndDrop(): ItemTouchHelper {
        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0,
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from !in currentEntries.indices || to !in currentEntries.indices) return false
                val player = controller ?: return false
                val fromIndex = currentEntries[from].index
                val toIndex = currentEntries[to].index
                // No se puede cruzar la canción actual.
                if (!QueueModel.canMove(fromIndex, toIndex, player.currentMediaItemIndex)) return false
                adapter.move(from, to)
                player.moveMediaItem(fromIndex, toIndex)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
        }
        val helper = ItemTouchHelper(callback)
        helper.attachToRecyclerView(binding.queueList)
        return helper
    }

    private fun refreshQueue() {
        val player = controller ?: return
        val count = player.mediaItemCount
        val items = List(count) { player.getMediaItemAt(it) }
        val manualFlags = items.map { QueueMarkers.isManual(it) }
        val explicitFlags = items.map { QueueMarkers.isExplicit(it) }
        val currentIndex = player.currentMediaItemIndex
        val cloudReady = remoteStatus.cloudReady
        // Firma del estado que afecta a la lista: temporizador (posición/progreso) y play/pausa
        // no la alteran, así que no se reconstruye ni se vuelve a hacer diff innecesariamente.
        val signature = buildString {
            append(currentIndex)
            append('|')
            append(cloudReady)
            for (i in 0 until count) {
                append('|')
                append(items[i].mediaId)
                if (manualFlags[i]) append('m')
                if (explicitFlags[i]) append('e')
                if (SongMediaItems.isCloudStreaming(items[i])) append('s')
                if (SongMediaItems.isCloudAvailable(items[i])) append('a')
            }
        }
        if (signature == lastRefreshSignature) {
            refreshIndicator()
            return
        }
        lastRefreshSignature = signature
        val entries = QueueModel.visible(manualFlags, explicitFlags, currentIndex).map { index ->
            val item = items[index]
            val mediaKey = item.mediaId
            val isYouTube = mediaKey.startsWith("yt:")
            QueueEntry(
                index = index,
                mediaKey = mediaKey,
                mediaId = mediaKey.toLongOrNull(),
                isYouTube = isYouTube,
                videoId = if (isYouTube) mediaKey.removePrefix("yt:") else null,
                title = item.mediaMetadata.title?.toString().orEmpty(),
                artist = item.mediaMetadata.artist?.toString().orEmpty(),
                thumbnailUrl = item.mediaMetadata.artworkUri?.toString(),
                durationSeconds = (item.mediaMetadata.durationMs ?: 0L) / 1000,
                isCloudStreaming = SongMediaItems.isCloudStreaming(item),
                cloudAvailable = SongMediaItems.isCloudAvailable(item),
            )
        }.filter { entry ->
            // Las pistas solo en streaming se ocultan si Nube no está lista.
            !entry.isCloudStreaming || remoteStatus.cloudReady
        }
        adapter.submit(entries)
        adapter.setNowPlaying(
            if (entries.isEmpty()) null else currentIndex,
            player.isPlaying,
        )
        binding.emptyQueue.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        currentEntries = entries
        if (!scrolledToCurrent && entries.isNotEmpty()) {
            val position = entries.indexOfFirst { it.index == currentIndex }
            if (position >= 0) binding.queueList.scrollToPosition(position)
            scrolledToCurrent = true
        }
        binding.toolbar.menu.findItem(R.id.action_download_youtube)?.isVisible =
            entries.any { it.isYouTube }
    }

    private fun needsWritePermission(): Boolean =
        Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED

    private fun onQueueDownload(entry: QueueEntry) {
        if (entry.isCloudStreaming) {
            if (!remoteStatus.isCloudDownloadAllowed()) {
                Snackbar.make(
                    binding.root,
                    if (remoteStatus.online) R.string.cloud_download_requires_ready
                    else R.string.cloud_download_cancelled_offline,
                    Snackbar.LENGTH_SHORT,
                ).show()
                return
            }
            val songId = entry.mediaId
            if (songId == null) {
                Snackbar.make(binding.root, R.string.song_not_found, Snackbar.LENGTH_SHORT).show()
                return
            }
            CloudDownloadService.enqueueSong(this, songId)
            Snackbar.make(binding.root, R.string.cloud_download_started, Snackbar.LENGTH_SHORT)
                .show()
            return
        }
        if (needsWritePermission()) {
            pendingSingle = entry
            writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        showDownloadFor(entry)
    }

    private fun showDownloadFor(entry: QueueEntry) {
        val video = entry.toYouTubeVideo() ?: return
        DownloadRequestDialog.show(this, entry.title, appSettings) { format, bitrate ->
            lifecycleScope.launch {
                runCatching { downloadRepository.enqueue(video, format, bitrate) }
                    .onSuccess {
                        Snackbar.make(
                            binding.root,
                            R.string.download_enqueued,
                            Snackbar.LENGTH_SHORT,
                        ).show()
                    }
                    .onFailure { error ->
                        Snackbar.make(
                            binding.root,
                            getString(
                                R.string.download_prepare_error,
                                error.message ?: error.javaClass.simpleName,
                            ),
                            Snackbar.LENGTH_LONG,
                        ).show()
                    }
            }
        }
    }

    private fun downloadYouTubeQueue() {
        val videos = currentEntries
            .filter { it.isYouTube }
            .mapNotNull { it.toYouTubeVideo() }
        if (videos.isEmpty()) {
            Snackbar.make(binding.root, R.string.download_batch_empty, Snackbar.LENGTH_SHORT).show()
            return
        }
        if (needsWritePermission()) {
            pendingBatch = videos
            writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        showBatchDialog(videos)
    }

    private fun showBatchDialog(videos: List<YouTubeVideo>) {
        DownloadRequestDialog.show(
            this,
            getString(R.string.download_youtube_queue_count, videos.size),
            appSettings,
        ) { format, bitrate ->
            lifecycleScope.launch {
                val added = runCatching {
                    downloadRepository.enqueueAll(videos, format, bitrate)
                }.getOrDefault(0)
                Snackbar.make(
                    binding.root,
                    getString(R.string.download_batch_added, added),
                    Snackbar.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun QueueEntry.toYouTubeVideo(): YouTubeVideo? {
        val id = videoId ?: return null
        return YouTubeVideo(
            videoId = id,
            url = "https://www.youtube.com/watch?v=$id",
            title = title,
            uploader = artist,
            durationSeconds = durationSeconds,
            thumbnailUrl = thumbnailUrl,
        )
    }

    private fun refreshIndicator() {
        val player = controller ?: return
        adapter.setNowPlaying(player.currentMediaItemIndex, player.isPlaying)
    }

    private fun confirmClearQueue() {
        val player = controller ?: return
        val plan = QueueEditor.clearPlan(player)
        if (plan.indices.isEmpty()) {
            Snackbar.make(binding.root, R.string.queue_no_manual, Snackbar.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.clear_queue_title)
            .setMessage(
                if (plan.stopPlayback) R.string.clear_queue_message_stop
                else R.string.clear_queue_message,
            )
            .setPositiveButton(R.string.clear_queue_confirm) { _, _ ->
                if (plan.stopPlayback) {
                    player.stop()
                    player.clearMediaItems()
                } else {
                    plan.indices.sortedDescending().forEach { player.removeMediaItem(it) }
                }
                refreshQueue()
                miniPlayer.update()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSaveDialog() {
        val entries = queueAppendEntries(currentEntries)
        if (entries.isEmpty()) {
            Snackbar.make(binding.root, R.string.queue_empty, Snackbar.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val playlists = viewModel.playlistsOnce()
            if (playlists.isEmpty()) {
                showNewPlaylistDialog(entries)
            } else {
                showPlaylistChooser(entries, playlists)
            }
        }
    }

    private fun showPlaylistChooser(
        entries: List<PlaylistAppend>,
        playlists: List<PlaylistSummary>,
    ) {
        val names = playlists.map { it.playlist.name }.toTypedArray()
        val options = names + getString(R.string.new_playlist_action)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.save_queue_as_playlist)
            .setItems(options) { _, which ->
                if (which == names.size) {
                    showNewPlaylistDialog(entries)
                } else {
                    val target = playlists[which]
                    viewModel.saveToPlaylist(target.playlist.id, entries)
                    Snackbar.make(
                        binding.root,
                        getString(R.string.playlist_saved_in, target.playlist.name),
                        Snackbar.LENGTH_SHORT,
                    ).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showNewPlaylistDialog(entries: List<PlaylistAppend>) {
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.save_queue_as_playlist)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = dialogBinding.editText.text?.toString().orEmpty()
                if (name.isBlank()) return@setPositiveButton
                viewModel.createAndSave(name, entries)
                Snackbar.make(binding.root, R.string.playlist_saved, Snackbar.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Convierte la cola visible (actual + manuales pendientes) en entradas de lista. */
    private fun queueAppendEntries(entries: List<QueueEntry>): List<PlaylistAppend> =
        entries.mapNotNull { entry ->
            if (entry.isYouTube) {
                val videoId = entry.videoId ?: return@mapNotNull null
                PlaylistAppend.YouTube(
                    PlaylistYouTubeItem(
                        playlistId = 0,
                        videoId = videoId,
                        title = entry.title,
                        uploader = entry.artist,
                        thumbnailUrl = entry.thumbnailUrl,
                        durationSeconds = entry.durationSeconds,
                        position = 0,
                    ),
                )
            } else {
                entry.mediaId?.let(PlaylistAppend::Song)
            }
        }
}
