package com.alvaro.musicly.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pistas remotas que fallaron al reproducir en esta sesión. Se muestran
 * atenuadas hasta que cambie la red o se reintente.
 */
object PlaybackAvailability {
    private val _failedKeys = MutableStateFlow<Set<String>>(emptySet())
    val failedKeys: StateFlow<Set<String>> = _failedKeys.asStateFlow()

    fun markFailed(mediaKey: String) {
        if (mediaKey.isNotBlank()) _failedKeys.value = _failedKeys.value + mediaKey
    }

    fun clearFailed(mediaKey: String) {
        if (mediaKey in _failedKeys.value) _failedKeys.value = _failedKeys.value - mediaKey
    }

    fun clearAll() {
        if (_failedKeys.value.isNotEmpty()) _failedKeys.value = emptySet()
    }
}

/** Búsqueda acotada de la siguiente pista reproducible en una dirección. */
object PlaybackPlanner {

    const val NO_INDEX = -1

    /**
     * Recorre como máximo [count] elementos desde [startIndex] usando [next]
     * (sin modificar el orden) y devuelve el primer índice disponible.
     */
    fun findAvailable(
        startIndex: Int,
        count: Int,
        next: (Int) -> Int,
        available: (Int) -> Boolean,
    ): Int? {
        if (count <= 0 || startIndex !in 0 until count) return null
        var current = startIndex
        repeat(count) {
            val candidate = next(current)
            if (candidate !in 0 until count) return null
            if (available(candidate)) return candidate
            current = candidate
        }
        return null
    }

    /** Próximo índice secuencial respetando repetición; -1 si no hay salto. */
    fun adjacentIndex(
        index: Int,
        count: Int,
        direction: Int,
        repeatAll: Boolean,
        shuffleOrder: List<Int>? = null,
    ): Int {
        if (count <= 0) return NO_INDEX
        if (shuffleOrder != null && shuffleOrder.size == count) {
            val position = shuffleOrder.indexOf(index)
            if (position >= 0) {
                val nextPos = position + direction
                return when {
                    nextPos in 0 until count -> shuffleOrder[nextPos]
                    repeatAll -> shuffleOrder[(nextPos + count) % count]
                    else -> NO_INDEX
                }
            }
        }
        val raw = index + direction
        return when {
            raw in 0 until count -> raw
            repeatAll -> if (direction > 0) 0 else count - 1
            else -> NO_INDEX
        }
    }
}
