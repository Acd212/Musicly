package com.acd212.musicly

import android.content.ComponentName
import android.os.Bundle
import android.view.View
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.acd212.musicly.data.local.YouTubeHistoryEntry
import com.acd212.musicly.data.youtube.YouTubeRepository
import com.acd212.musicly.data.youtube.YouTubeVideo
import com.acd212.musicly.databinding.ActivityYoutubeHistoryBinding
import com.acd212.musicly.playback.PlaybackService
import com.acd212.musicly.ui.common.BaseActivity
import com.acd212.musicly.ui.youtube.YouTubeHistoryAdapter
import com.acd212.musicly.ui.youtube.YouTubeHistoryMode
import com.acd212.musicly.ui.youtube.YouTubeHistoryViewModel
import com.acd212.musicly.ui.youtube.YouTubePlayback
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Historial completo de reproducciones de YouTube: recientes o más
 * reproducidos, reproducción al tocar, borrado por elemento y vaciado.
 * Separado del historial offline de [HistoryActivity], que no cambia.
 */
class YouTubeHistoryActivity : BaseActivity() {

    private lateinit var binding: ActivityYoutubeHistoryBinding
    private val viewModel: YouTubeHistoryViewModel by viewModels()
    private lateinit var adapter: YouTubeHistoryAdapter
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var resolveJob: Job? = null

    private val youTubeRepository: YouTubeRepository by lazy {
        (application as MusiclyApp).youTubeRepository
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityYoutubeHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_youtube_history)
        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_clear_youtube_history) {
                confirmClear()
                true
            } else {
                false
            }
        }

        binding.filterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val mode = when (checkedIds.firstOrNull()) {
                R.id.chipMostPlayed -> YouTubeHistoryMode.MOST_PLAYED
                R.id.chipRecent -> YouTubeHistoryMode.RECENT
                else -> return@setOnCheckedStateChangeListener
            }
            viewModel.setMode(mode)
        }

        adapter = YouTubeHistoryAdapter(
            onPlay = ::play,
            onRemove = { viewModel.remove(it.videoId) },
        )
        binding.historyList.adapter = adapter
        connectController()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.history.collect { entries ->
                        adapter.submitList(entries)
                        binding.emptyHistory.visibility =
                            if (entries.isEmpty()) View.VISIBLE else View.GONE
                    }
                }
            }
        }
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.youtube_history_clear_title)
            .setMessage(R.string.youtube_history_clear_message)
            .setPositiveButton(R.string.youtube_history_clear_confirm) { _, _ -> viewModel.clear() }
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

    /**
     * Reproduce el vídeo del historial por streaming, igual que desde
     * búsqueda/detalle: [YouTubePlayback.play] resuelve el audio y, al
     * sonar, `PlaybackService` lo vuelve a registrar (sube el contador).
     */
    private fun play(entry: YouTubeHistoryEntry) {
        val player = controller ?: return
        val video = YouTubeVideo(
            videoId = entry.videoId,
            url = "https://www.youtube.com/watch?v=${entry.videoId}",
            title = entry.title,
            uploader = entry.artist,
            durationSeconds = entry.durationMs / 1000,
            thumbnailUrl = entry.thumbnailUrl,
        )
        resolveJob?.cancel()
        resolveJob = lifecycleScope.launch {
            try {
                val started = YouTubePlayback.play(player, youTubeRepository, video)
                if (!started) {
                    Snackbar.make(
                        binding.root,
                        R.string.youtube_error_playback,
                        Snackbar.LENGTH_LONG,
                    ).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Snackbar.make(
                    binding.root,
                    getString(R.string.youtube_play_error, e.message ?: e.javaClass.simpleName),
                    Snackbar.LENGTH_LONG,
                ).show()
            }
        }
    }

    override fun onDestroy() {
        resolveJob?.cancel()
        resolveJob = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        super.onDestroy()
    }
}
