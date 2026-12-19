package com.alvaro.musicly.data.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveLinksTest {

    @Test
    fun `extrae id de enlace de carpeta`() {
        assertEquals(
            "1AbCdEfGhIjKlMnOp",
            DriveLinks.folderIdFromUrl("https://drive.google.com/drive/folders/1AbCdEfGhIjKlMnOp"),
        )
    }

    @Test
    fun `extrae id con parametros y usuario`() {
        assertEquals(
            "1AbCdEfGhIjKlMnOp",
            DriveLinks.folderIdFromUrl(
                "https://drive.google.com/drive/u/1/folders/1AbCdEfGhIjKlMnOp?usp=sharing",
            ),
        )
    }

    @Test
    fun `extrae id de enlace con id en query`() {
        assertEquals(
            "1AbCdEfGhIjKlMnOp",
            DriveLinks.folderIdFromUrl("https://drive.google.com/open?id=1AbCdEfGhIjKlMnOp"),
        )
        assertEquals(
            "1AbCdEfGhIjKlMnOp",
            DriveLinks.folderIdFromUrl(
                "https://drive.google.com/file/d/ver?usp=drive_link&id=1AbCdEfGhIjKlMnOp",
            ),
        )
    }

    @Test
    fun `rechaza entradas invalidas`() {
        assertNull(DriveLinks.folderIdFromUrl(""))
        assertNull(DriveLinks.folderIdFromUrl("   "))
        assertNull(DriveLinks.folderIdFromUrl("https://example.com/carpeta"))
        assertNull(DriveLinks.folderIdFromUrl("https://drive.google.com/drive/folders/corto"))
    }

    @Test
    fun `construye url canonica`() {
        assertEquals(
            "https://drive.google.com/drive/folders/abc123",
            DriveLinks.canonicalUrl("abc123"),
        )
    }

    @Test
    fun `mediaId sintetico es negativo y determinista`() {
        val id = CloudIds.mediaIdFor("remote-1")
        assertTrue(id < 0)
        assertEquals(id, CloudIds.mediaIdFor("remote-1"))
        assertNotEquals(id, CloudIds.mediaIdFor("remote-2"))
    }

    @Test
    fun `uri de nube y remoteId se conservan`() {
        val uri = CloudIds.cloudUri("remote-1")
        assertEquals("musicly-cloud://gdrive/remote-1", uri)
        assertEquals("remote-1", CloudIds.remoteIdFromUri(uri))
        assertEquals("remote-1", CloudIds.remoteIdFromUri("gdrive:remote-1"))
        assertEquals("remote-1", CloudIds.remoteIdFromUri("musicly-cloud://gdrive/remote-1?alt=media"))
        assertNull(CloudIds.remoteIdFromUri("file:///tmp/a.mp3"))
    }

    @Test
    fun `id de reserva local es positivo`() {
        val id = CloudIds.localFallbackId("/tmp/a.mp3")
        assertTrue(id > 0)
        assertEquals(id, CloudIds.localFallbackId("/tmp/a.mp3"))
        assertNotEquals(id, CloudIds.localFallbackId("/tmp/b.mp3"))
    }
}
