package com.alvaro.musicly.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeAccentTest {

    @Test
    fun `from devuelve el acento pedido`() {
        assertEquals(ThemeAccent.BLUE, ThemeAccent.from("blue"))
        assertEquals(ThemeAccent.TEAL, ThemeAccent.from("teal"))
    }

    @Test
    fun `from cae a violeta si no existe`() {
        assertEquals(ThemeAccent.VIOLET, ThemeAccent.from("desconocido"))
        assertEquals(ThemeAccent.VIOLET, ThemeAccent.from(null))
    }
}
