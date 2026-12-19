package com.alvaro.musicly.ui.queue

/**
 * Operaciones puras sobre la línea de tiempo del reproductor:
 * [contexto automático] + [elementos manuales].
 */
object QueueModel {

    /** Índices de los elementos manuales pendientes (posteriores a la actual). */
    fun pendingManual(manualFlags: List<Boolean>, currentIndex: Int): List<Int> {
        if (currentIndex < 0) return emptyList()
        return ((currentIndex + 1) until manualFlags.size).filter { manualFlags[it] }
    }

    /**
     * Índices visibles en la pantalla Cola: la actual y todos los manuales
     * (reproducidos y pendientes), en orden de la línea de tiempo.
     */
    fun visible(manualFlags: List<Boolean>, currentIndex: Int): List<Int> =
        manualFlags.indices.filter { index ->
            index == currentIndex || manualFlags[index]
        }

    /** Posición donde insertar nuevos manuales: al inicio o al final del bloque manual. */
    fun insertIndex(manualFlags: List<Boolean>, currentIndex: Int, atFront: Boolean): Int {
        if (manualFlags.isEmpty()) return 0
        var index = (currentIndex + 1).coerceIn(0, manualFlags.size)
        if (!atFront) {
            while (index < manualFlags.size && manualFlags[index]) index++
        }
        return index
    }

    /** Un elemento se puede arrastrar si no cruza la canción actual. */
    fun canMove(from: Int, to: Int, currentIndex: Int): Boolean {
        if (from == to || from < 0 || to < 0) return false
        if (from == currentIndex || to == currentIndex) return false
        return (from < currentIndex) == (to < currentIndex)
    }
}
