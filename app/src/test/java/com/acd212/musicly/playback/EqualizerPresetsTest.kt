package com.acd212.musicly.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizerPresetsTest {

    @Test
    fun `todos los preajustes integrados tienen 10 bandas en rango y nombres unicos`() {
        val names = EqualizerPresets.BUILT_IN.map { it.name.lowercase() }
        assertEquals(names.size, names.toSet().size)
        EqualizerPresets.BUILT_IN.forEach { preset ->
            assertEquals(EqualizerPresets.BAND_COUNT, preset.bandsDb.size)
            assertTrue(preset.builtIn)
            assertTrue(preset.preampDb in EqualizerPresets.MIN_PREAMPS_DB..EqualizerPresets.MAX_PREAMPS_DB)
            preset.bandsDb.forEach { db ->
                assertTrue(db in EqualizerPresets.MIN_GAIN_DB..EqualizerPresets.MAX_GAIN_DB)
            }
        }
    }

    @Test
    fun `sanitizeBands rellena, recorta y acota a 10 bandas`() {
        val bands = EqualizerPresets.sanitizeBands(listOf(-30f, 0f, 30f))
        assertEquals(10, bands.size)
        assertEquals(EqualizerPresets.MIN_GAIN_DB, bands[0])
        assertEquals(0f, bands[1])
        assertEquals(EqualizerPresets.MAX_GAIN_DB, bands[2])
        assertTrue(bands.drop(3).all { it == 0f })

        val array = EqualizerPresets.sanitizeBands(floatArrayOf(99f, -99f))
        assertEquals(10, array.size)
        assertEquals(EqualizerPresets.MAX_GAIN_DB, array[0])
        assertEquals(EqualizerPresets.MIN_GAIN_DB, array[1])
    }

    @Test
    fun `sanitizePreamp acota al rango permitido`() {
        assertEquals(EqualizerPresets.MIN_PREAMPS_DB, EqualizerPresets.sanitizePreamp(-50f))
        assertEquals(EqualizerPresets.MAX_PREAMPS_DB, EqualizerPresets.sanitizePreamp(50f))
        assertEquals(3.5f, EqualizerPresets.sanitizePreamp(3.5f))
    }

    @Test
    fun `matchingPreset reconoce Flat con valores a cero y Rock con su curva`() {
        val flat = EqualizerPresets.matchingPreset(
            FloatArray(EqualizerPresets.BAND_COUNT),
            0f,
            EqualizerPresets.BUILT_IN,
        )
        assertEquals(EqualizerPresets.FLAT.name, flat?.name)

        val rock = EqualizerPresets.BUILT_IN.first { it.name == "Rock" }
        val match = EqualizerPresets.matchingPreset(
            rock.bandsDb.toFloatArray(),
            rock.preampDb,
            EqualizerPresets.BUILT_IN,
        )
        assertEquals("Rock", match?.name)
    }

    @Test
    fun `matchingPreset devuelve null si cambia una banda o el preamp`() {
        val rock = EqualizerPresets.BUILT_IN.first { it.name == "Rock" }
        val changedBand = rock.bandsDb.toFloatArray().also { it[3] += 0.2f }
        assertNull(
            EqualizerPresets.matchingPreset(changedBand, rock.preampDb, EqualizerPresets.BUILT_IN),
        )
        assertNull(
            EqualizerPresets.matchingPreset(
                rock.bandsDb.toFloatArray(),
                rock.preampDb + 0.5f,
                EqualizerPresets.BUILT_IN,
            ),
        )
        assertNotNull(
            EqualizerPresets.matchingPreset(
                rock.bandsDb.toFloatArray(),
                rock.preampDb,
                EqualizerPresets.BUILT_IN,
            ),
        )
    }

    @Test
    fun `CUSTOM_NAME no coincide con ningun preajuste integrado`() {
        assertTrue(
            EqualizerPresets.BUILT_IN.none {
                it.name.equals(EqualizerPresets.CUSTOM_NAME, ignoreCase = true)
            },
        )
    }
}
