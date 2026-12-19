package com.alvaro.musicly.ui.queue

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueModelTest {

    private val contexto = listOf(false, false, false, false)

    @Test
    fun `pendientes son solo los manuales posteriores a la actual`() {
        val flags = listOf(false, true, false, true, true, false)
        assertEquals(listOf(3, 4), QueueModel.pendingManual(flags, currentIndex = 2))
    }

    @Test
    fun `los manuales ya reproducidos no son pendientes`() {
        val flags = listOf(false, true, true, false)
        assertEquals(emptyList<Int>(), QueueModel.pendingManual(flags, currentIndex = 2))
    }

    @Test
    fun `sin cancion actual no hay pendientes`() {
        assertEquals(emptyList<Int>(), QueueModel.pendingManual(listOf(true, true), currentIndex = -1))
    }

    @Test
    fun `la vista muestra la actual y los manuales pendientes`() {
        val flags = listOf(false, true, false, true, false, true)
        assertEquals(listOf(2, 3, 5), QueueModel.visible(flags, currentIndex = 2))
    }

    @Test
    fun `la vista oculta el contexto anterior y posterior`() {
        val flags = listOf(false, false, false, false)
        assertEquals(listOf(1), QueueModel.visible(flags, currentIndex = 1))
    }

    @Test
    fun `insercion al final del bloque manual`() {
        val flags = listOf(false, true, true, false)
        assertEquals(3, QueueModel.insertIndex(flags, currentIndex = 0, atFront = false))
    }

    @Test
    fun `insercion al inicio del bloque manual`() {
        val flags = listOf(false, true, true, false)
        assertEquals(1, QueueModel.insertIndex(flags, currentIndex = 0, atFront = true))
    }

    @Test
    fun `insercion al final de la cola sin manuales`() {
        assertEquals(3, QueueModel.insertIndex(contexto, currentIndex = 2, atFront = false))
    }

    @Test
    fun `cola vacia inserta en cero`() {
        assertEquals(0, QueueModel.insertIndex(emptyList(), currentIndex = -1, atFront = false))
    }
}
