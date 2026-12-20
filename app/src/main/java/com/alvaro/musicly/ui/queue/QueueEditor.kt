package com.alvaro.musicly.ui.queue

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.alvaro.musicly.playback.QueueMarkers

/** Edición de la cola respetando la separación entre contexto y manuales. */
object QueueEditor {

    /** Manuales pendientes de reproducir (posteriores a la canción actual). */
    fun pendingManual(player: Player): List<MediaItem> =
        QueueModel.pendingManual(manualFlags(player), player.currentMediaItemIndex)
            .map { player.getMediaItemAt(it) }

    /** Índices reales de los manuales pendientes. */
    fun pendingManualIndices(player: Player): List<Int> =
        QueueModel.pendingManual(manualFlags(player), player.currentMediaItemIndex)

    /** Índices manuales o explícitos (lista reproducida) a quitar al vaciar. */
    fun clearPlan(player: Player): QueueModel.ClearPlan =
        QueueModel.clearManual(
            manualFlags(player),
            explicitFlags(player),
            player.currentMediaItemIndex,
        )

    /**
     * Añade elementos manuales tras la canción actual.
     * Con la cola vacía empieza a reproducir el primero y devuelve true.
     */
    fun addManual(player: Player, items: List<MediaItem>, atFront: Boolean = false): Boolean {
        if (items.isEmpty()) return false
        if (player.mediaItemCount == 0) {
            player.setMediaItems(items, 0, 0L)
            player.prepare()
            player.play()
            return true
        }
        val index = QueueModel.insertIndex(
            manualFlags(player),
            explicitFlags(player),
            player.currentMediaItemIndex,
            atFront,
        )
        player.addMediaItems(index, items)
        return false
    }

    private fun manualFlags(player: Player): List<Boolean> =
        (0 until player.mediaItemCount).map { QueueMarkers.isManual(player.getMediaItemAt(it)) }

    private fun explicitFlags(player: Player): List<Boolean> =
        (0 until player.mediaItemCount).map { QueueMarkers.isExplicit(player.getMediaItemAt(it)) }
}
