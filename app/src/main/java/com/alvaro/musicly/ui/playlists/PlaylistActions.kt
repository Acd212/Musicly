package com.alvaro.musicly.ui.playlists

import androidx.media3.session.MediaController
import com.alvaro.musicly.data.local.PlaylistEntry
import com.alvaro.musicly.data.youtube.YouTubeRepository
import com.alvaro.musicly.ui.queue.QueueEditor
import com.alvaro.musicly.playback.QueueMarkers

/** Reproducir una lista o añadirla a la cola actual, resolviendo YouTube. */
object PlaylistActions {

    data class Outcome(val added: Int, val skipped: Int, val nothing: Boolean)

    suspend fun play(
        player: MediaController?,
        entries: List<PlaylistEntry>,
        youTubeRepository: YouTubeRepository,
    ): Outcome {
        if (entries.isEmpty()) return Outcome(0, 0, true)
        if (player == null) return Outcome(0, 0, true)
        val result = PlaylistMediaItems.build(entries, youTubeRepository)
        if (result.items.isEmpty()) return Outcome(0, result.skipped, true)
        // La lista completa queda visible en la pantalla Cola.
        player.setMediaItems(result.items.map(QueueMarkers::markExplicit), 0, 0L)
        player.prepare()
        player.play()
        return Outcome(result.items.size, result.skipped, false)
    }

    suspend fun addToQueue(
        player: MediaController?,
        entries: List<PlaylistEntry>,
        youTubeRepository: YouTubeRepository,
    ): Outcome {
        if (entries.isEmpty()) return Outcome(0, 0, true)
        if (player == null) return Outcome(0, 0, true)
        val result = PlaylistMediaItems.build(entries, youTubeRepository)
        if (result.items.isEmpty()) return Outcome(0, result.skipped, true)
        QueueEditor.addManual(player, result.items.map(QueueMarkers::markManual))
        return Outcome(result.items.size, result.skipped, false)
    }
}
