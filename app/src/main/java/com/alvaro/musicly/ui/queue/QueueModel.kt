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

    /**
     * Hay una cola visible propia (manuales o lista reproducida) que debe tener
     * prioridad sobre el contexto invisible de la biblioteca.
     */
    fun hasBox(
        manualFlags: List<Boolean>,
        explicitFlags: List<Boolean> = emptyList(),
    ): Boolean =
        manualFlags.any { it } || explicitFlags.any { it }

    /** Índice visible anterior o posterior a [currentIndex], sin salir de la caja. */
    fun stepInBox(
        manualFlags: List<Boolean>,
        explicitFlags: List<Boolean> = emptyList(),
        currentIndex: Int,
        direction: Int,
        wrap: Boolean = false,
    ): Int? {
        if (direction == 0) return null
        val visible = visible(manualFlags, explicitFlags, currentIndex)
        val position = visible.indexOf(currentIndex)
        if (position < 0) return null
        val raw = position + direction
        if (raw in visible.indices) return visible[raw]
        if (!wrap || visible.isEmpty()) return null
        val wrapped = ((raw % visible.size) + visible.size) % visible.size
        return visible[wrapped]
    }

    fun nextInBox(
        manualFlags: List<Boolean>,
        explicitFlags: List<Boolean> = emptyList(),
        currentIndex: Int,
        wrap: Boolean = false,
    ): Int? = stepInBox(manualFlags, explicitFlags, currentIndex, 1, wrap)

    fun previousInBox(
        manualFlags: List<Boolean>,
        explicitFlags: List<Boolean> = emptyList(),
        currentIndex: Int,
        wrap: Boolean = false,
    ): Int? = stepInBox(manualFlags, explicitFlags, currentIndex, -1, wrap)

    /**
     * Al terminar el último elemento visible de una caja que tiene contexto
     * invisible detrás, la reproducción automática debe parar ahí.
     */
    fun pausesAtEndOfBox(
        manualFlags: List<Boolean>,
        explicitFlags: List<Boolean> = emptyList(),
        currentIndex: Int,
    ): Boolean {
        if (!hasBox(manualFlags, explicitFlags)) return false
        val last = visible(manualFlags, explicitFlags, currentIndex).lastOrNull() ?: return false
        return currentIndex == last && last < manualFlags.lastIndex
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
     * Plan para «Vaciar cola»: qué índices quitar y si hay que detener la reproducción.
     * Cuenta como vaciable lo manual y lo explícito (lista reproducida).
     */
    fun clearManual(
        manualFlags: List<Boolean>,
        explicitFlags: List<Boolean> = emptyList(),
        currentIndex: Int,
    ): ClearPlan {
        val clearable = manualFlags.indices.filter { index ->
            manualFlags[index] || explicitFlags.getOrElse(index) { false }
        }
        if (clearable.isEmpty()) return ClearPlan(emptyList(), false)
        if (clearable.size == manualFlags.size) {
            return ClearPlan(manualFlags.indices.toList(), stopPlayback = true)
        }
        val currentIsClearable = currentIndex in manualFlags.indices &&
            (manualFlags[currentIndex] || explicitFlags.getOrElse(currentIndex) { false })
        val remove = if (currentIsClearable) clearable.filter { it != currentIndex } else clearable
        return ClearPlan(remove, stopPlayback = false)
    }
}
