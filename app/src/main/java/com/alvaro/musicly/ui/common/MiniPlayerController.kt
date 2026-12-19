package com.alvaro.musicly.ui.common

import android.content.ComponentName
import android.content.Intent
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.alvaro.musicly.NowPlayingActivity
import com.alvaro.musicly.R
import com.alvaro.musicly.data.metadata.AlbumArtLoader
import com.alvaro.musicly.databinding.ViewMiniPlayerBinding
import com.alvaro.musicly.playback.PlaybackService
import com.google.common.util.concurrent.ListenableFuture

/**
 * Enlaza `view_mini_player.xml` con el [MediaController] de la sesión de
 * reproducción: carátula, título, play/pausa, anterior/siguiente y cerrar.
 * Reutilizable en Listas, detalle de lista y Cola.
 */
class MiniPlayerController(
    private val activity: AppCompatActivity,
    private val binding: ViewMiniPlayerBinding,
    private val onControllerReady: ((MediaController) -> Unit)? = null,
) {

    var controller: MediaController? = null
        private set

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val coverLoader = MiniPlayerCoverLoader(
        activity.lifecycleScope,
        AlbumArtLoader(activity),
        binding.miniCover,
        binding.miniCoverFallback,
    )

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = update()
        override fun onIsPlayingChanged(isPlaying: Boolean) = update()
        override fun onPlaybackStateChanged(playbackState: Int) = update()
        override fun onTimelineChanged(timeline: Timeline, reason: Int) = update()
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = update()
        override fun onRepeatModeChanged(repeatMode: Int) = update()
    }

    fun connect() {
        binding.miniPlayPause.setOnClickListener { playPause() }
        binding.miniPrevious.setOnClickListener { previous() }
        binding.miniNext.setOnClickListener { next() }
        binding.miniClose.setOnClickListener { close() }
        binding.root.setOnClickListener {
            activity.startActivity(Intent(activity, NowPlayingActivity::class.java))
        }

        val token = SessionToken(activity, ComponentName(activity, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(activity, token).buildAsync()
        controllerFuture?.addListener({
            val connected = controllerFuture?.get()
            controller = connected
            connected?.addListener(playerListener)
            connected?.let { onControllerReady?.invoke(it) }
            update()
        }, ContextCompat.getMainExecutor(activity))
    }

    /** Sincroniza la vista con el estado actual del reproductor. */
    fun update() {
        val player = controller
        val item = player?.currentMediaItem
        if (player == null || item == null) {
            binding.root.visibility = View.GONE
            coverLoader.clear()
            return
        }
        binding.root.visibility = View.VISIBLE
        binding.miniTitle.text = item.mediaMetadata.title
        binding.miniArtist.text = item.mediaMetadata.artist
        coverLoader.load(item)

        val playing = player.isPlaying
        binding.miniPlayPause.setImageResource(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play,
        )
        binding.miniPlayPause.contentDescription =
            activity.getString(if (playing) R.string.pause else R.string.play)
    }

    private fun playPause() {
        val player = controller ?: return
        when {
            player.isPlaying -> player.pause()
            player.playbackState == Player.STATE_IDLE -> {
                player.prepare()
                player.play()
            }
            else -> player.play()
        }
    }

    private fun previous() {
        val player = controller ?: return
        if (player.currentPosition > 3_000 || !player.hasPreviousMediaItem()) {
            player.seekTo(0)
        } else {
            player.seekToPreviousMediaItem()
        }
    }

    private fun next() {
        val player = controller ?: return
        if (player.hasNextMediaItem()) player.seekToNextMediaItem()
    }

    private fun close() {
        val player = controller ?: return
        player.pause()
        player.clearMediaItems()
        binding.root.visibility = View.GONE
        coverLoader.clear()
    }

    fun release() {
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        coverLoader.clear()
    }
}
