package com.acd212.musicly.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.PendingIntent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.acd212.musicly.MusiclyApp
import com.acd212.musicly.NowPlayingActivity
import com.acd212.musicly.R
import com.acd212.musicly.data.cloud.buildPlaybackDataSourceFactory
import com.acd212.musicly.data.local.Song
import com.acd212.musicly.data.youtube.YouTubeHttp
import com.acd212.musicly.ui.queue.QueueModel
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private lateinit var exoPlayer: ExoPlayer
    private lateinit var effects: PlaybackEffects
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sleepDeadlineMs = 0L

    private var skipping = false
    /** Último registro de YouTube (clave vídeo@índice) y cuándo: antiduplicados. */
    private var lastYouTubeRecordKey: String? = null
    private var lastYouTubeRecordAtMs = 0L
    /** Dirección pedida por el usuario (o inferida) para saltar pistas no disponibles. */
    private var requestedDirection: Int? = null
    private var lastTransitionIndex: Int = -1
    private var clearCloudItems = false

    private val app: MusiclyApp get() = application as MusiclyApp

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
            val item = mediaItem ?: return
            val index = exoPlayer.currentMediaItemIndex
            val direction = when (reason) {
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> 1
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ->
                    requestedDirection ?: if (index >= lastTransitionIndex) 1 else -1
                else -> 1
            }
            lastTransitionIndex = index
            recordYouTubePlay(item, reason, index)
            if (skipping || clearCloudItems) return
            if (isItemAvailable(item)) {
                requestedDirection = null
                return
            }
            handler.post { handleUnavailableCurrent(direction) }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            updatePauseAtEnd()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            // Al cambiar la salida de audio también se vuelve al 100 % de volumen.
            effects.resetBoost()
            effects.attach(audioSessionId)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                requestedDirection = null
                exoPlayer.currentMediaItem?.let { PlaybackAvailability.clearFailed(it.mediaId) }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady || skipping || clearCloudItems) return
            val item = exoPlayer.currentMediaItem ?: return
            if (!isItemAvailable(item)) {
                handler.post { handleUnavailableCurrent(requestedDirection ?: 1) }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val item = exoPlayer.currentMediaItem ?: return
            if (isRemoteItem(item)) {
                // Un fallo remoto no es fatal: se marca no disponible y se salta.
                PlaybackAvailability.markFailed(item.mediaId)
                val direction = requestedDirection ?: 1
                handler.post { handleUnavailableCurrent(direction) }
            } else {
                Toast.makeText(
                    this@PlaybackService,
                    R.string.youtube_error_playback,
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    /**
     * Registra una reproducción de YouTube (`yt:`/`ytlocal:`) en el historial
     * separado sin bloquear el hilo principal ni tocar el ecualizador: solo
     * lee los metadatos ya presentes en el [MediaItem] (los mismos que ponen
     * búsqueda, detalle, cola y descargas locales al construirlo) y lanza la
     * inserción en IO. Ignora repeticiones (REPEAT), saltos internos por
     * elementos no disponibles y duplicados del mismo vídeo en <2 s.
     * Cubre streaming, descargas locales, cola e historial propio porque
     * todos reproducen con esos `mediaId`.
     */
    private fun recordYouTubePlay(item: MediaItem, reason: Int, index: Int) {
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) return
        if (skipping || clearCloudItems) return
        val videoId = when {
            item.mediaId.startsWith("ytlocal:") -> item.mediaId.removePrefix("ytlocal:")
            item.mediaId.startsWith("yt:") -> item.mediaId.removePrefix("yt:")
            else -> return
        }.takeIf { it.isNotBlank() } ?: return
        if (!isItemAvailable(item)) return

        val nowElapsed = SystemClock.elapsedRealtime()
        val key = "$videoId@$index"
        val lastAt = lastYouTubeRecordAtMs
        if (key == lastYouTubeRecordKey && lastAt > 0L && nowElapsed - lastAt in 0 until 2_000L) {
            return
        }
        lastYouTubeRecordKey = key
        lastYouTubeRecordAtMs = nowElapsed

        val metadata = item.mediaMetadata
        val title = metadata.title?.toString()?.takeIf { it.isNotBlank() } ?: videoId
        val artist = metadata.artist?.toString()?.takeIf { it.isNotBlank() }.orEmpty()
        val durationMs = metadata.durationMs?.takeIf { it > 0L }
            ?: exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L }
            ?: 0L
        val thumbnailUrl = metadata.artworkUri?.toString()
        val playedAt = System.currentTimeMillis()

        scope.launch(Dispatchers.IO) {
            runCatching {
                app.youTubeHistoryRepository.recordPlay(
                    videoId = videoId,
                    title = title,
                    artist = artist,
                    thumbnailUrl = thumbnailUrl,
                    durationMs = durationMs,
                    playedAt = playedAt,
                )
            }.onFailure {
                Log.w(TAG, "No se pudo registrar la reproducción de YouTube $videoId", it)
            }
        }
    }

    private fun flags(player: Player): Pair<List<Boolean>, List<Boolean>> {
        val count = player.mediaItemCount
        val manual = (0 until count).map { QueueMarkers.isManual(player.getMediaItemAt(it)) }
        val explicit = (0 until count).map { QueueMarkers.isExplicit(player.getMediaItemAt(it)) }
        return manual to explicit
    }

    /**
     * Al terminar el último elemento visible de la caja (manuales o lista
     * reproducida), la reproducción se detiene ahí en vez de continuar con el
     * contexto invisible de la biblioteca.
     */
    private fun updatePauseAtEnd() {
        if (!::exoPlayer.isInitialized) return
        val count = exoPlayer.mediaItemCount
        val current = exoPlayer.currentMediaItemIndex
        if (current !in 0 until count) {
            exoPlayer.pauseAtEndOfMediaItems = false
            return
        }
        val (manual, explicit) = flags(exoPlayer)
        exoPlayer.pauseAtEndOfMediaItems =
            QueueModel.pausesAtEndOfBox(manual, explicit, current)
    }

    private fun isRemoteItem(item: MediaItem): Boolean {
        val uri = item.localConfiguration?.uri?.toString().orEmpty()
        val isLocalFile = uri.startsWith("file://") || uri.startsWith("content://")
        if (isLocalFile) return false
        return uri.startsWith(Song.CLOUD_URI_PREFIX) ||
            item.mediaId.startsWith("yt:") ||
            item.mediaId in PlaybackAvailability.failedKeys.value
    }

    /** Disponibilidad actual de un elemento remoto; los locales siempre lo están. */
    private fun isItemAvailable(item: MediaItem): Boolean {
        val uri = item.localConfiguration?.uri?.toString().orEmpty()
        val isLocalFile = uri.startsWith("file://") || uri.startsWith("content://")
        if (item.mediaId in PlaybackAvailability.failedKeys.value && !isLocalFile) return false
        return when {
            uri.startsWith(Song.CLOUD_URI_PREFIX) -> {
                val settings = app.cloudSettings
                settings.isReady && app.networkMonitor.isOnlineNow &&
                    (settings.apiKey.isNotBlank()) && SongMediaItems.isCloudAvailable(item)
            }
            item.mediaId.startsWith("yt:") -> isLocalFile || app.networkMonitor.isOnlineNow
            else -> true
        }
    }

    private fun nextCandidate(index: Int, count: Int, direction: Int): Int {
        val repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL
        val (manual, explicit) = flags(exoPlayer)
        if (QueueModel.hasBox(manual, explicit)) {
            val visible = QueueModel.visible(manual, explicit, index)
            // Si toda la línea es visible (lista/manuales solos), se conserva el
            // comportamiento nativo con aleatorio y repetición.
            if (visible.size < count) {
                val target = QueueModel.stepInBox(
                    manual,
                    explicit,
                    index,
                    direction,
                    wrap = repeatAll,
                )
                return target ?: PlaybackPlanner.NO_INDEX
            }
        }
        if (exoPlayer.shuffleModeEnabled) {
            val nav = if (direction > 0) exoPlayer.nextMediaItemIndex
            else exoPlayer.previousMediaItemIndex
            if (nav in 0 until count && nav != index) return nav
        }
        return PlaybackPlanner.adjacentIndex(index, count, direction, repeatAll)
    }

    private fun findAvailableTarget(current: Int, direction: Int): Int? {
        val count = exoPlayer.mediaItemCount
        if (count <= 0) return null
        return PlaybackPlanner.findAvailable(
            startIndex = current,
            count = count,
            next = { index -> nextCandidate(index, count, direction) },
            available = { index -> isItemAvailable(exoPlayer.getMediaItemAt(index)) },
        )
    }

    /** Salta en una dirección la pista actual no disponible; nunca altera el orden. */
    private fun handleUnavailableCurrent(direction: Int) {
        if (skipping || clearCloudItems) return
        val count = exoPlayer.mediaItemCount
        val current = exoPlayer.currentMediaItemIndex
        if (current !in 0 until count) return
        val item = exoPlayer.getMediaItemAt(current)
        if (isItemAvailable(item)) {
            requestedDirection = null
            return
        }
        requestedDirection = direction

        skipping = true
        try {
            val target = findAvailableTarget(current, direction)
            if (target == null) {
                exoPlayer.pause()
                val offline = !app.networkMonitor.isOnlineNow
                val message = when {
                    offline -> R.string.playback_no_available_offline
                    !app.cloudSettings.isReady &&
                        item.localConfiguration?.uri?.toString()
                            ?.startsWith(Song.CLOUD_URI_PREFIX) == true ->
                        R.string.cloud_unavailable_disabled
                    else -> R.string.playback_no_available
                }
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                return
            }
            exoPlayer.seekTo(target, 0L)
            exoPlayer.prepare()
            exoPlayer.play()
        } finally {
            skipping = false
        }
    }

    /**
     * El servicio sigue exportado para controles del sistema, Bluetooth y
     * Android Auto, pero solo esos controladores pueden conectarse.
     */
    private val closeCommand = SessionCommand(ACTION_CLOSE, Bundle.EMPTY)

    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult =
            if (isTrustedController(controller.packageName)) {
                val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                    .buildUpon()
                    .add(closeCommand)
                    .build()
                MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(sessionCommands)
                    .build()
            } else {
                Log.w(TAG, "Controlador rechazado: ${controller.packageName}")
                MediaSession.ConnectionResult.reject()
            }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == ACTION_CLOSE) {
                closePlayback()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this

        // Cabeceras para el streaming de audio de YouTube y resolución de
        // URIs musicly-cloud:// a HTTPS de Google Drive con la clave personal.
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(YouTubeHttp.USER_AGENT)
            .setDefaultRequestProperties(mapOf("Referer" to YouTubeHttp.REFERER))
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)
        val dataSourceFactory = buildPlaybackDataSourceFactory(
            context = this,
            settings = app.cloudSettings,
            network = app.networkMonitor,
            client = app.googleDriveClient,
            youtubeHttpFactory = httpDataSourceFactory,
        )

        // Los efectos se crean antes que el reproductor: el ecualizador DSP
        // propio (MusiclyEqAudioProcessor) va en la cadena del DefaultAudioSink
        // que construye MusiclyRenderersFactory, para todo el audio (offline,
        // YouTube y streaming). DefaultAudioProcessorChain añade además los
        // procesadores de silencio y velocidad, así que el ajuste de velocidad
        // de NowPlaying sigue funcionando.
        effects = PlaybackEffects(this)

        val player = ExoPlayer.Builder(this)
            .setRenderersFactory(MusiclyRenderersFactory(this, effects.audioProcessor))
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

        effects.attach(player.audioSessionId)
        player.addListener(playerListener)

        registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, NowPlayingActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val closeButton = CommandButton.Builder()
            .setSessionCommand(closeCommand)
            .setDisplayName(getString(R.string.close_player))
            .setIconResId(R.drawable.ic_close)
            .build()
        mediaSession = MediaSession.Builder(this, boxAwarePlayer(player))
            .setCallback(sessionCallback)
            .setSessionActivity(openAppIntent)
            .setCustomLayout(listOf(closeButton))
            .build()

        observeCloudEnvironment()
    }

    /**
     * Sin Nube activada no se reproduce nada que venga solo de streaming: se
     * detiene y se retiran esos elementos de la cola activa (la BD no cambia).
     * Al perder la red, las pistas no disponibles se saltan solas.
     */
    private fun observeCloudEnvironment() {
        scope.launch {
            combine(
                app.cloudSettings.enabled,
                app.cloudSettings.apiKeyFlow,
                app.networkMonitor.isOnline,
            ) { enabled, key, online -> Triple(enabled, key.isNotBlank(), online) }
                .distinctUntilChanged()
                .collect { (enabled, hasKey, online) ->
                    if (!::exoPlayer.isInitialized) return@collect
                    if (!enabled) {
                        stopAndRemoveCloudOnly()
                        PlaybackAvailability.clearAll()
                        requestedDirection = null
                        return@collect
                    }
                    if (online) PlaybackAvailability.clearAll()
                    val item = exoPlayer.currentMediaItem ?: return@collect
                    if (exoPlayer.playWhenReady && !isItemAvailable(item)) {
                        handler.post {
                            handleUnavailableCurrent(requestedDirection ?: 1)
                        }
                    }
                }
        }
    }

    private fun stopAndRemoveCloudOnly() {
        if (exoPlayer.mediaItemCount == 0) return
        val current = exoPlayer.currentMediaItem
        val currentIsCloud = current?.let(SongMediaItems::isCloudStreaming) == true
        clearCloudItems = true
        try {
            if (currentIsCloud) exoPlayer.pause()
            for (index in exoPlayer.mediaItemCount - 1 downTo 0) {
                if (SongMediaItems.isCloudStreaming(exoPlayer.getMediaItemAt(index))) {
                    exoPlayer.removeMediaItem(index)
                }
            }
            if (currentIsCloud) exoPlayer.stop()
        } finally {
            clearCloudItems = false
        }
        updatePauseAtEnd()
    }

    /**
     * La cola visible (manuales y listas reproducidas) manda sobre la invisible
     * (biblioteca): cuando una caja convive con contexto invisible, "anterior" y
     * "siguiente" recorren solo esa caja y nunca entran en la biblioteca. Al
     * terminar la caja, "siguiente" no hace nada y "anterior" reinicia.
     * Si toda la línea es visible o es solo contexto, se delega en el reproductor.
     */
    private fun boxAwarePlayer(delegate: Player): Player = object : ForwardingPlayer(delegate) {
        override fun seekToPrevious() {
            requestedDirection = -1
            if (!moveInBox(-1)) super.seekToPrevious()
        }

        override fun seekToPreviousMediaItem() {
            requestedDirection = -1
            if (!moveInBox(-1)) super.seekToPreviousMediaItem()
        }

        override fun seekToNext() {
            requestedDirection = 1
            if (!moveInBox(1)) super.seekToNext()
        }

        override fun seekToNextMediaItem() {
            requestedDirection = 1
            if (!moveInBox(1)) super.seekToNextMediaItem()
        }

        override fun play() {
            // Tras pausar al final de la caja, reanudar no debe entrar en el
            // contexto invisible que queda detrás: se repite la pista actual.
            if (restartAtBoxEnd()) return
            super.play()
        }

        private fun restartAtBoxEnd(): Boolean {
            val count = mediaItemCount
            val current = currentMediaItemIndex
            if (count <= 0 || current !in 0 until count) return false
            val duration = duration
            if (duration == C.TIME_UNSET || duration <= 0L) return false
            if (currentPosition < duration - 250L) return false
            val manualFlags = (0 until count).map { QueueMarkers.isManual(getMediaItemAt(it)) }
            val explicitFlags = (0 until count).map { QueueMarkers.isExplicit(getMediaItemAt(it)) }
            if (!QueueModel.hasBox(manualFlags, explicitFlags)) return false
            val visible = QueueModel.visible(manualFlags, explicitFlags, current)
            if (visible.size >= count) return false
            val last = visible.lastOrNull() ?: return false
            if (current != last || last >= count - 1) return false
            seekTo(0L)
            super.play()
            return true
        }

        /** Devuelve true si la caja gestionó el salto (incluido el no-op al final). */
        private fun moveInBox(direction: Int): Boolean {
            val count = mediaItemCount
            if (count <= 0) return false
            val current = currentMediaItemIndex
            if (current !in 0 until count) return false
            val manualFlags = (0 until count).map { QueueMarkers.isManual(getMediaItemAt(it)) }
            val explicitFlags = (0 until count).map { QueueMarkers.isExplicit(getMediaItemAt(it)) }
            if (!QueueModel.hasBox(manualFlags, explicitFlags)) return false
            val visible = QueueModel.visible(manualFlags, explicitFlags, current)
            // Toda la línea es visible: aleatorio y repetición nativos siguen mandando.
            if (visible.size >= count) return false
            val target = QueueModel.stepInBox(
                manualFlags,
                explicitFlags,
                current,
                direction,
                wrap = repeatMode == Player.REPEAT_MODE_ALL,
            )
            if (target == null) {
                if (direction < 0) seekTo(0L)
                return true
            }
            if (target == current) {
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

    /** Cierra la reproducción como la X del mini-reproductor: pausa y vacía la cola. */
    private fun closePlayback() {
        val player = mediaSession?.player ?: return
        player.pause()
        player.clearMediaItems()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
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
        scope.cancel()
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
        private const val ACTION_CLOSE = "com.acd212.musicly.action.CLOSE_PLAYBACK"

        /** Controladores del sistema que deben seguir funcionando. */
        private val TRUSTED_CONTROLLERS = setOf(
            "com.android.systemui",
            "com.android.bluetooth",
            "com.android.projection.gearhead",
            "com.google.android.googlequicksearchbox",
        )

        @Volatile
        var instance: PlaybackService? = null
            private set
    }
}

/**
 * Factoría de renderers que inyecta el ecualizador DSP propio en la cadena
 * de procesadores del `DefaultAudioSink` (Media3 1.9.2:
 * `DefaultAudioSink.Builder.setAudioProcessorChain` con
 * `DefaultAudioSink.DefaultAudioProcessorChain`, que conserva los
 * procesadores de silencio y de velocidad de Sonic además del ecualizador).
 * La única instancia del procesador vive en [PlaybackEffects], así que la UI
 * puede ajustar bandas/preamp en tiempo real sin tocar el reproductor.
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class MusiclyRenderersFactory(
    context: Context,
    private val eqProcessor: AudioProcessor,
) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean,
    ): AudioSink? = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
        .setAudioProcessorChain(
            DefaultAudioSink.DefaultAudioProcessorChain(eqProcessor),
        )
        .build()
}
