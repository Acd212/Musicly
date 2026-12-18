package com.alvaro.musicly

import android.content.ComponentName
import android.os.Bundle
import android.view.View
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.alvaro.musicly.databinding.ActivityQueueBinding
import com.alvaro.musicly.databinding.DialogEditTextBinding
import com.alvaro.musicly.data.local.PlaylistYouTubeItem
import com.alvaro.musicly.playback.PlaybackService
import com.alvaro.musicly.ui.queue.QueueAdapter
import com.alvaro.musicly.ui.queue.QueueEntry
import com.alvaro.musicly.ui.queue.QueueViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture

class QueueActivity : AppCompatActivity() {

    private lateinit var binding: ActivityQueueBinding
    private val viewModel: QueueViewModel by viewModels()
    private lateinit var adapter: QueueAdapter

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val playerListener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) = refreshQueue()
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) =
            refreshQueue()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityQueueBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_queue)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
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

        lateinit var touchHelper: ItemTouchHelper
        adapter = QueueAdapter(
            onRemove = { index ->
                controller?.removeMediaItem(index)
                refreshQueue()
            },
            onStartDrag = { holder -> touchHelper.startDrag(holder) },
        )
        binding.queueList.layoutManager = LinearLayoutManager(this)
        binding.queueList.adapter = adapter
        touchHelper = attachDragAndDrop()

        connectController()
    }

    override fun onDestroy() {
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
            refreshQueue()
        }, ContextCompat.getMainExecutor(this))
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
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                adapter.move(from, to)
                controller?.moveMediaItem(from, to)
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
        val entries = (0 until player.mediaItemCount).map { index ->
            val item = player.getMediaItemAt(index)
            QueueEntry(
                index = index,
                mediaId = item.mediaId.toLongOrNull() ?: 0L,
                title = item.mediaMetadata.title?.toString().orEmpty(),
                artist = item.mediaMetadata.artist?.toString().orEmpty(),
            )
        }
        adapter.submit(entries)
        binding.emptyQueue.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun confirmClearQueue() {
        val player = controller ?: return
        if (player.mediaItemCount == 0) {
            Snackbar.make(binding.root, R.string.queue_empty, Snackbar.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.clear_queue_title)
            .setMessage(R.string.clear_queue_message)
            .setPositiveButton(R.string.clear_queue_confirm) { _, _ ->
                controller?.clearMediaItems()
                refreshQueue()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSaveDialog() {
        val player = controller ?: return
        if (player.mediaItemCount == 0) {
            Snackbar.make(binding.root, R.string.queue_empty, Snackbar.LENGTH_SHORT).show()
            return
        }
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.save_queue_as_playlist)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = dialogBinding.editText.text?.toString().orEmpty()
                val ids = (0 until player.mediaItemCount).mapNotNull { index ->
                    player.getMediaItemAt(index).mediaId.toLongOrNull()
                }
                val youTubeItems = (0 until player.mediaItemCount).mapNotNull { index ->
                    val mediaItem = player.getMediaItemAt(index)
                    if (!mediaItem.mediaId.startsWith("yt:")) return@mapNotNull null
                    val metadata = mediaItem.mediaMetadata
                    PlaylistYouTubeItem(
                        playlistId = 0,
                        videoId = mediaItem.mediaId.removePrefix("yt:"),
                        title = metadata.title?.toString().orEmpty(),
                        uploader = metadata.artist?.toString().orEmpty(),
                        thumbnailUrl = metadata.artworkUri?.toString(),
                        durationSeconds = (metadata.durationMs ?: 0L) / 1000,
                        position = 0,
                    )
                }
                viewModel.saveAsPlaylist(name, ids, youTubeItems)
                Snackbar.make(binding.root, R.string.playlist_saved, Snackbar.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
