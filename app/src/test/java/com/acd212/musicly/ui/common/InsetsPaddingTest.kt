package com.acd212.musicly.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class InsetsPaddingTest {

    @Test
    fun `from usa el mayor entre barras e IME en bottom`() {
        val padding = InsetsPadding.from(
            barsLeft = 0,
            barsTop = 24,
            barsRight = 0,
            barsBottom = 48,
            imeBottom = 800,
        )
        assertEquals(24, padding.top)
        assertEquals(800, padding.bottom)
    }

    @Test
    fun `from conserva la barra de navegacion si no hay IME`() {
        val padding = InsetsPadding.from(
            barsLeft = 10,
            barsTop = 24,
            barsRight = 10,
            barsBottom = 48,
            imeBottom = 0,
        )
        assertEquals(10, padding.left)
        assertEquals(24, padding.top)
        assertEquals(10, padding.right)
        assertEquals(48, padding.bottom)
    }

    @Test
    fun `root ignora el IME y solo aplica las barras del sistema`() {
        val padding = InsetsPadding.from(
            barsLeft = 0,
            barsTop = 24,
            barsRight = 0,
            barsBottom = 48,
            imeBottom = 0,
        )
        assertEquals(24, padding.top)
        assertEquals(48, padding.bottom)
    }

    @Test
    fun `applyTo suma al padding inicial`() {
        val padding = InsetsPadding.from(
            barsLeft = 0,
            barsTop = 24,
            barsRight = 0,
            barsBottom = 48,
            imeBottom = 0,
        ).applyTo(
            initialLeft = 4,
            initialTop = 8,
            initialRight = 4,
            initialBottom = 12,
        )
        assertEquals(4, padding.left)
        assertEquals(32, padding.top)
        assertEquals(4, padding.right)
        assertEquals(60, padding.bottom)
    }
}
