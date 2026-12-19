package com.alvaro.musicly

import android.content.ComponentName
import android.os.Bundle
import android.view.View
import androidx.activity.viewModels
import com.alvaro.musicly.ui.common.BaseActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.alvaro.musicly.data.cloud.RemoteStatus
import com.alvaro.musicly.data.local.HistoryEntry
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.databinding.ActivityHistoryBinding
import com.alvaro.musicly.playback.PlaybackService
import com.alvaro.musicly.playback.SongMediaItems
import com.alvaro.musicly.ui.history.HistoryAdapter
import com.alvaro.musicly.ui.history.HistoryViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch

/** Historial completo de reproducciones: contador, última fecha, vaciado y reproducción. */
class HistoryActivity : BaseActivity() {

    private lateinit var binding: ActivityHistoryBinding
    private val viewModel: HistoryViewModel by viewModels()
    private lateinit var adapter: HistoryAdapter
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var remoteStatus: RemoteStatus = RemoteStatus.Empty
    private var historyEntries: List<HistoryEntry> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_history)
        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_clear_history) {
                confirmClear()
                true
            } else {
                false
            }
        }

        adapter = HistoryAdapter(::play)
        binding.historyList.adapter = adapter
        connectController()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.history.collect { entries ->
                        historyEntries = entries
                        renderHistory()
                    }
                }
                launch {
                    (application as MusiclyApp).remoteStatus.collect { status ->
                        remoteStatus = status
                        adapter.setRemoteStatus(status)
                        renderHistory()
                    }
                }
            }
        }
    }

    private fun renderHistory() {
        val visible = historyEntries.filter { remoteStatus.isVisibleInLibrary(it.song) }
        adapter.submitList(visible)
        binding.emptyHistory.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.clear_history_title)
            .setMessage(R.string.clear_history_message)
            .setPositiveButton(R.string.clear_history_confirm) { _, _ -> viewModel.clear() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener({
            controller = controllerFuture?.get()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun play(song: Song) {
        val reason = remoteStatus.reasonFor(song)
        if (reason != null) {
            Snackbar.make(binding.root, reason.messageRes, Snackbar.LENGTH_SHORT).show()
            return
        }
        val player = controller ?: return
        val item = SongMediaItems.mediaItem(song)
        player.setMediaItem(item)
        player.prepare()
        player.play()
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        super.onDestroy()
    }
}
