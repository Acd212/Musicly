package com.alvaro.musicly.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.alvaro.musicly.R
import com.alvaro.musicly.data.youtube.YouTubeHttp

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private lateinit var exoPlayer: ExoPlayer
    private lateinit var effects: PlaybackEffects
    private val handler = Handler(Looper.getMainLooper())
    private var sleepDeadlineMs = 0L

    private val sleepRunnable = Runnable {
        sleepDeadlineMs = 0L
        mediaSession?.player?.pause()
        Toast.makeText(this, R.string.timer_finished, Toast.LENGTH_SHORT).show()
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                effects.resetBoost()
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // El volumen extra vuelve al 100 % al cambiar de pista.
            effects.resetBoost()
            updatePauseAtEnd()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            updatePauseAtEnd()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            // Al cambiar la salida de audio también se vuelve al 100 % de volumen.
            effects.resetBoost()
            effects.attach(audioSessionId)
        }
    }

    /**
     * Al terminar el último elemento añadido a mano, la reproducción se detiene
     * ahí en vez de continuar con el contexto de la biblioteca.
     */
    private fun updatePauseAtEnd() {
        if (!::exoPlayer.isInitialized) return
        val count = exoPlayer.mediaItemCount
        val current = exoPlayer.currentMediaItemIndex
        if (current !in 0 until count) {
            exoPlayer.pauseAtEndOfMediaItems = false
            return
        }
        val currentIsManual = QueueMarkers.isManual(exoPlayer.getMediaItemAt(current))
        val hasNext = current < count - 1
        val manualAfter = ((current + 1) until count)
            .any { QueueMarkers.isManual(exoPlayer.getMediaItemAt(it)) }
        exoPlayer.pauseAtEndOfMediaItems = currentIsManual && hasNext && !manualAfter
    }

    /**
     * El servicio sigue exportado para controles del sistema, Bluetooth y
     * Android Auto, pero solo esos controladores pueden conectarse.
     */
    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult =
            if (isTrustedController(controller.packageName)) {
                MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
            } else {
                Log.w(TAG, "Controlador rechazado: ${controller.packageName}")
                MediaSession.ConnectionResult.reject()
            }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this

        // Cabeceras para el streaming de audio de YouTube (F3). Los content://
        // locales siguen funcionando a través de DefaultDataSource.
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(YouTubeHttp.USER_AGENT)
            .setDefaultRequestProperties(mapOf("Referer" to YouTubeHttp.REFERER))
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)
        val dataSourceFactory = DefaultDataSource.Factory(this, httpDataSourceFactory)

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        exoPlayer = player

        effects = PlaybackEffects(this)
        effects.attach(player.audioSessionId)
        player.addListener(playerListener)

        registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))

        mediaSession = MediaSession.Builder(this, boxAwarePlayer(player))
            .setCallback(sessionCallback)
            .build()
    }

    /**
     * La cola visible (manuales) manda sobre la invisible (biblioteca): con
     * manuales presentes, "anterior" recorre el orden visible (manuales +
     * actual) y nunca salta a la canción previa de la biblioteca; en la primera
     * reinicia.
     */
    private fun boxAwarePlayer(delegate: Player): Player = object : ForwardingPlayer(delegate) {
        override fun seekToPrevious() {
            if (!previousInBox()) super.seekToPrevious()
        }

        override fun seekToPreviousMediaItem() {
            if (!previousInBox()) super.seekToPreviousMediaItem()
        }

        private fun previousInBox(): Boolean {
            val manuals = (0 until mediaItemCount)
                .filter { QueueMarkers.isManual(getMediaItemAt(it)) }
            if (manuals.isEmpty()) return false
            val current = currentMediaItemIndex
            val visible = (manuals + current).distinct().sorted()
            val position = visible.indexOf(current)
            val target = visible.getOrNull(position - 1)
            if (target == null) {
                seekTo(0L)
            } else {
                seekTo(target, 0L)
            }
            return true
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession?.takeIf { isTrustedController(controllerInfo.packageName) }

    private fun isTrustedController(packageName: String?): Boolean {
        val name = packageName ?: return false
        return name == this.packageName || name in TRUSTED_CONTROLLERS
    }

    // --- Efectos de sonido ---------------------------------------------------

    fun effects(): PlaybackEffects = effects

    fun isAudioSessionReady(): Boolean =
        (mediaSession?.player?.audioSessionId ?: 0) > 0

    // --- Temporizador de apagado ---------------------------------------------

    fun setSleepTimer(minutes: Int) {
        cancelSleepTimer()
        if (minutes <= 0) return
        val delayMs = minutes * 60_000L
        sleepDeadlineMs = SystemClock.elapsedRealtime() + delayMs
        handler.postDelayed(sleepRunnable, delayMs)
    }

    fun cancelSleepTimer() {
        handler.removeCallbacks(sleepRunnable)
        sleepDeadlineMs = 0L
    }

    fun sleepTimerRemainingMs(): Long {
        if (sleepDeadlineMs <= 0L) return 0L
        return (sleepDeadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
    }

    /** mediaId de la canción actual (null si no hay nada cargado o es de YouTube). */
    fun currentSongId(): Long? =
        mediaSession?.player?.currentMediaItem?.mediaId?.toLongOrNull()

    override fun onDestroy() {
        if (instance === this) instance = null
        handler.removeCallbacks(sleepRunnable)
        runCatching { unregisterReceiver(noisyReceiver) }
        mediaSession?.run {
            player.removeListener(playerListener)
            effects.release()
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MusiclySession"

        /** Controladores del sistema que deben seguir funcionando. */
        private val TRUSTED_CONTROLLERS = setOf(
            "com.android.systemui",
            "com.android.bluetooth",
            "com.google.android.projection.gearhead",
            "com.google.android.googlequicksearchbox",
        )

        @Volatile
        var instance: PlaybackService? = null
            private set
    }
}
