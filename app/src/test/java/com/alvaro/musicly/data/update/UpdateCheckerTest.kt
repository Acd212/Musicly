package com.alvaro.musicly.data.update

import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateCheckerTest {

    private val checker = UpdateChecker()

    @Test
    fun `2_0 es mayor que 0_1_2`() {
        assertTrue(checker.compareVersions("2.0", "0.1.2") > 0)
    }

    @Test
    fun `versiones iguales con distinto numero de partes`() {
        assertEquals(0, checker.compareVersions("2.0", "2.0.0"))
    }

    @Test
    fun `version anterior es menor`() {
        assertTrue(checker.compareVersions("1.9", "2.0") < 0)
    }
}
