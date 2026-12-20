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
     * Índices visibles en la pantalla Cola: la actual, todos los manuales y los
     * elementos explícitos de una lista reproducida (reproducidos y pendientes),
     * en orden de la línea de tiempo.
     */
    fun visible(
        manualFlags: List<Boolean>,
        explicitFlags: List<Boolean> = emptyList(),
        currentIndex: Int,
    ): List<Int> =
        manualFlags.indices.filter { index ->
            index == currentIndex || manualFlags[index] ||
                explicitFlags.getOrElse(index) { false }
        }

    /** Posición donde insertar nuevos manuales: al inicio o al final del bloque manual. */
    fun insertIndex(
        manualFlags: List<Boolean>,
        explicitFlags: List<Boolean> = emptyList(),
        currentIndex: Int,
        atFront: Boolean,
    ): Int {
        if (manualFlags.isEmpty()) return 0
        var index = (currentIndex + 1).coerceIn(0, manualFlags.size)
        if (!atFront) {
            while (index < manualFlags.size &&
                (manualFlags[index] || explicitFlags.getOrElse(index) { false })
            ) {
                index++
            }
        }
        return index
    }

    /** Un elemento se puede arrastrar si no cruza la canción actual. */
    fun canMove(from: Int, to: Int, currentIndex: Int): Boolean {
        if (from == to || from < 0 || to < 0) return false
        if (from == currentIndex || to == currentIndex) return false
        return (from < currentIndex) == (to < currentIndex)
    }

    /** Plan para «Vaciar cola»: qué índices quitar y si hay que detener la reproducción. */
    data class ClearPlan(
        val indices: List<Int>,
        val stopPlayback: Boolean,
    )

    /**
     * Considera manuales todos los elementos marcados (reproducidos, actual y
     * pendientes). Si toda la cola es manual se vacía y se detiene; si la
     * actual es manual pero hay contexto, se conserva sonando y se quitan los
     * demás manuales.
     */
    fun clearManual(manualFlags: List<Boolean>, currentIndex: Int): ClearPlan {
        val manual = manualFlags.indices.filter { manualFlags[it] }
        if (manual.isEmpty()) return ClearPlan(emptyList(), false)
        if (manual.size == manualFlags.size) {
            return ClearPlan(manualFlags.indices.toList(), stopPlayback = true)
        }
        val currentIsManual = currentIndex in manualFlags.indices && manualFlags[currentIndex]
        val remove = if (currentIsManual) manual.filter { it != currentIndex } else manual
        return ClearPlan(remove, stopPlayback = false)
    }
}
