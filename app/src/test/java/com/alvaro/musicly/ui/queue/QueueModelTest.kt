package com.alvaro.musicly.ui.queue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun `la vista muestra la actual y todos los manuales`() {
        val flags = listOf(false, true, false, true, false, true)
        assertEquals(listOf(1, 2, 3, 5), QueueModel.visible(flags, currentIndex = 2))
    }

    @Test
    fun `la vista oculta el contexto no actual`() {
        val flags = listOf(false, false, false, false)
        assertEquals(listOf(1), QueueModel.visible(flags, currentIndex = 1))
    }

    @Test
    fun `la vista conserva los manuales ya reproducidos`() {
        val flags = listOf(false, true, true, false)
        assertEquals(listOf(1, 2, 3), QueueModel.visible(flags, currentIndex = 3))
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

    @Test
    fun `se puede reordenar dentro del bloque pendiente`() {
        assertTrue(QueueModel.canMove(from = 4, to = 6, currentIndex = 2))
    }

    @Test
    fun `se puede reordenar dentro del bloque reproducido`() {
        assertTrue(QueueModel.canMove(from = 0, to = 1, currentIndex = 2))
    }

    @Test
    fun `no se puede cruzar la cancion actual`() {
        assertFalse(QueueModel.canMove(from = 1, to = 4, currentIndex = 2))
        assertFalse(QueueModel.canMove(from = 4, to = 1, currentIndex = 2))
    }

    @Test
    fun `la cancion actual no se mueve`() {
        assertFalse(QueueModel.canMove(from = 2, to = 4, currentIndex = 2))
        assertFalse(QueueModel.canMove(from = 4, to = 2, currentIndex = 2))
    }

    @Test
    fun `vaciar cola solo manual reproduce pendientes y reproducidos`() {
        val flags = listOf(true, true, true)
        val plan = QueueModel.clearManual(flags, currentIndex = 2)
        assertEquals(listOf(0, 1, 2), plan.indices)
        assertTrue(plan.stopPlayback)
    }

    @Test
    fun `vaciar cola conserva la actual manual si hay contexto`() {
        val flags = listOf(false, true, true, false)
        val plan = QueueModel.clearManual(flags, currentIndex = 1)
        assertEquals(listOf(2), plan.indices)
        assertFalse(plan.stopPlayback)
    }

    @Test
    fun `vaciar cola con actual de contexto quita todos los manuales`() {
        val flags = listOf(true, false, true, false, true)
        val plan = QueueModel.clearManual(flags, currentIndex = 1)
        assertEquals(listOf(0, 2, 4), plan.indices)
        assertFalse(plan.stopPlayback)
    }

    @Test
    fun `vaciar cola sin manuales no hace nada`() {
        val plan = QueueModel.clearManual(contexto, currentIndex = 1)
        assertTrue(plan.indices.isEmpty())
        assertFalse(plan.stopPlayback)
    }

    @Test
    fun `la vista muestra los elementos explicitos de una lista`() {
        val manual = listOf(false, false, false, false)
        val explicit = listOf(true, true, true, true)
        assertEquals(listOf(0, 1, 2, 3), QueueModel.visible(manual, explicit, currentIndex = 1))
    }

    @Test
    fun `la vista combina manuales y explicitos en orden`() {
        val manual = listOf(false, true, false, false, true)
        val explicit = listOf(true, false, false, true, false)
        assertEquals(listOf(0, 1, 2, 3, 4), QueueModel.visible(manual, explicit, currentIndex = 2))
    }

    @Test
    fun `vaciar cola quita solo manuales y conserva explicitos`() {
        val manual = listOf(false, true, false, true)
        val plan = QueueModel.clearManual(manual, currentIndex = 2)
        assertEquals(listOf(1, 3), plan.indices)
        assertFalse(plan.stopPlayback)
    }

    @Test
    fun `la insercion salta el bloque explicito`() {
        val manual = listOf(false, false, false, false)
        val explicit = listOf(false, true, true, false)
        assertEquals(3, QueueModel.insertIndex(manual, explicit, currentIndex = 0, atFront = false))
    }

    @Test
    fun `la insercion al frente no salta explicitos`() {
        val manual = listOf(false, false, false)
        val explicit = listOf(false, true, false)
        assertEquals(1, QueueModel.insertIndex(manual, explicit, currentIndex = 0, atFront = true))
    }

    @Test
    fun `vaciar cola con una lista completa detiene la reproduccion`() {
        val manual = listOf(false, false, false, false)
        val explicit = listOf(true, true, true, true)
        val plan = QueueModel.clearManual(manual, explicit, currentIndex = 1)
        assertEquals(listOf(0, 1, 2, 3), plan.indices)
        assertTrue(plan.stopPlayback)
    }

    @Test
    fun `vaciar cola conserva la actual explicita si hay contexto`() {
        val manual = listOf(false, false, false, false)
        val explicit = listOf(true, false, true, false)
        val plan = QueueModel.clearManual(manual, explicit, currentIndex = 2)
        assertEquals(listOf(0), plan.indices)
        assertFalse(plan.stopPlayback)
    }

    @Test
    fun `vaciar cola mezcla manuales y explicitos sin contexto`() {
        val manual = listOf(false, true, false, false)
        val explicit = listOf(true, false, true, true)
        val plan = QueueModel.clearManual(manual, explicit, currentIndex = 0)
        assertEquals(listOf(0, 1, 2, 3), plan.indices)
        assertTrue(plan.stopPlayback)
    }

    @Test
    fun `la caja existe si hay manuales o explicitos`() {
        assertFalse(QueueModel.hasBox(contexto))
        assertTrue(QueueModel.hasBox(listOf(false, true, false)))
        assertTrue(QueueModel.hasBox(contexto, listOf(false, false, true, false)))
    }

    @Test
    fun `siguiente en caja manual no sale al contexto`() {
        val manual = listOf(false, false, true, true, false, false)
        val explicit = List(6) { false }
        assertEquals(2, QueueModel.nextInBox(manual, explicit, currentIndex = 1))
        assertEquals(3, QueueModel.nextInBox(manual, explicit, currentIndex = 2))
        assertNull(QueueModel.nextInBox(manual, explicit, currentIndex = 3))
    }

    @Test
    fun `anterior en caja manual no sale al contexto`() {
        val manual = listOf(false, false, true, true, false, false)
        val explicit = List(6) { false }
        assertNull(QueueModel.previousInBox(manual, explicit, currentIndex = 1))
        assertNull(QueueModel.previousInBox(manual, explicit, currentIndex = 2))
        assertEquals(2, QueueModel.previousInBox(manual, explicit, currentIndex = 3))
    }

    @Test
    fun `siguiente y anterior recorren una lista explicita`() {
        val manual = List(4) { false }
        val explicit = List(4) { true }
        assertEquals(2, QueueModel.nextInBox(manual, explicit, currentIndex = 1))
        assertNull(QueueModel.nextInBox(manual, explicit, currentIndex = 3))
        assertEquals(0, QueueModel.previousInBox(manual, explicit, currentIndex = 1))
        assertNull(QueueModel.previousInBox(manual, explicit, currentIndex = 0))
    }

    @Test
    fun `repeticion envuelve solo dentro de la caja visible`() {
        val manual = listOf(false, false, true, true, false, false)
        val explicit = List(6) { false }
        assertEquals(2, QueueModel.nextInBox(manual, explicit, currentIndex = 3, wrap = true))
        assertEquals(3, QueueModel.previousInBox(manual, explicit, currentIndex = 2, wrap = true))
    }

    @Test
    fun `pausa al final de manuales con contexto detras`() {
        val manual = listOf(false, false, true, true, false, false)
        val explicit = List(6) { false }
        assertFalse(QueueModel.pausesAtEndOfBox(manual, explicit, currentIndex = 1))
        assertFalse(QueueModel.pausesAtEndOfBox(manual, explicit, currentIndex = 2))
        assertTrue(QueueModel.pausesAtEndOfBox(manual, explicit, currentIndex = 3))
    }

    @Test
    fun `no pausa entre manual visible y lista visible`() {
        val manual = listOf(false, false, true, false)
        val explicit = List(4) { true }
        assertFalse(QueueModel.pausesAtEndOfBox(manual, explicit, currentIndex = 2))
    }

    @Test
    fun `no pausa en contexto puro ni en cola sin contexto detras`() {
        assertFalse(
            QueueModel.pausesAtEndOfBox(
                listOf(false, false, false),
                List(3) { false },
                currentIndex = 2,
            ),
        )
        assertFalse(
            QueueModel.pausesAtEndOfBox(List(4) { false }, List(4) { true }, currentIndex = 3),
        )
        assertFalse(
            QueueModel.pausesAtEndOfBox(List(4) { true }, List(4) { false }, currentIndex = 3),
        )
    }
}
