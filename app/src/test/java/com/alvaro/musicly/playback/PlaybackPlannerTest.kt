package com.alvaro.musicly.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackPlannerTest {

    @Test
    fun `encuentra la siguiente disponible`() {
        val available = setOf(2, 4)
        val result = PlaybackPlanner.findAvailable(
            startIndex = 0,
            count = 5,
            next = { it + 1 },
            available = { it in available },
        )
        assertEquals(2, result)
    }

    @Test
    fun `retrocede a la anterior disponible`() {
        val available = setOf(1)
        val result = PlaybackPlanner.findAvailable(
            startIndex = 4,
            count = 5,
            next = { it - 1 },
            available = { it in available },
        )
        assertEquals(1, result)
    }

    @Test
    fun `sin disponibles devuelve null tras un ciclo`() {
        var calls = 0
        val result = PlaybackPlanner.findAvailable(
            startIndex = 0,
            count = 3,
            next = {
                calls++
                (it + 1) % 3
            },
            available = { false },
        )
        assertNull(result)
        assertEquals(3, calls)
    }

    @Test
    fun `tras dar la vuelta puede devolver la actual y el llamador la descarta`() {
        val result = PlaybackPlanner.findAvailable(
            startIndex = 2,
            count = 3,
            next = { (it + 1) % 3 },
            available = { it == 2 },
        )
        assertEquals(2, result)
    }

    @Test
    fun `sin repeat no cruza el limite`() {
        assertNull(
            PlaybackPlanner.findAvailable(
                startIndex = 2,
                count = 3,
                next = { it + 1 },
                available = { true },
            ),
        )
    }

    @Test
    fun `indice adyacente avanza y retrocede`() {
        assertEquals(
            2,
            PlaybackPlanner.adjacentIndex(1, 3, direction = 1, repeatAll = false),
        )
        assertEquals(
            0,
            PlaybackPlanner.adjacentIndex(1, 3, direction = -1, repeatAll = false),
        )
        assertEquals(
            PlaybackPlanner.NO_INDEX,
            PlaybackPlanner.adjacentIndex(2, 3, direction = 1, repeatAll = false),
        )
    }

    @Test
    fun `indice adyacente da la vuelta con repeat`() {
        assertEquals(0, PlaybackPlanner.adjacentIndex(2, 3, direction = 1, repeatAll = true))
        assertEquals(2, PlaybackPlanner.adjacentIndex(0, 3, direction = -1, repeatAll = true))
    }

    @Test
    fun `indice adyacente respeta el orden shuffle`() {
        val order = listOf(2, 0, 1)
        assertEquals(
            0,
            PlaybackPlanner.adjacentIndex(2, 3, direction = 1, repeatAll = false, shuffleOrder = order),
        )
        assertEquals(
            2,
            PlaybackPlanner.adjacentIndex(0, 3, direction = -1, repeatAll = false, shuffleOrder = order),
        )
        assertEquals(
            2,
            PlaybackPlanner.adjacentIndex(1, 3, direction = 1, repeatAll = true, shuffleOrder = order),
        )
    }
}
