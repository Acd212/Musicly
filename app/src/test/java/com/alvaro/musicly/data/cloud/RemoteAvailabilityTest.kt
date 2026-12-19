package com.alvaro.musicly.data.cloud

import com.alvaro.musicly.data.local.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteAvailabilityTest {

    private fun song(
        id: Long = 1L,
        source: String = Song.SOURCE_LOCAL,
        cloudAvailable: Boolean = true,
        remoteId: String? = null,
        cloudLinkId: String? = null,
        contentUri: String = "file:///tmp/$id.mp3",
    ) = Song(
        mediaId = id,
        title = "Título",
        artist = "Artista",
        album = "Álbum",
        albumId = 0L,
        durationMs = 1_000L,
        trackNumber = 0,
        year = 0,
        dateAdded = 0L,
        contentUri = contentUri,
        source = source,
        remoteId = remoteId,
        cloudLinkId = cloudLinkId,
        cloudAvailable = cloudAvailable,
    )

    private fun streaming(cloudAvailable: Boolean = true) = song(
        id = -123L,
        source = Song.SOURCE_CLOUD,
        cloudAvailable = cloudAvailable,
        remoteId = "remote-1",
        cloudLinkId = "link-1",
        contentUri = "musicly-cloud://gdrive/remote-1",
    )

    @Test
    fun `cancion local siempre disponible aunque no haya red`() {
        assertNull(
            RemoteAvailability.reasonForSong(song(), cloudReady = false, online = false),
        )
    }

    @Test
    fun `copia descargada disponible offline`() {
        val copy = song(remoteId = "remote-1", cloudLinkId = "link-1")
        assertNull(RemoteAvailability.reasonForSong(copy, cloudReady = false, online = false))
    }

    @Test
    fun `streaming sin red no disponible`() {
        assertEquals(
            UnavailableReason.OFFLINE,
            RemoteAvailability.reasonForSong(streaming(), cloudReady = true, online = false),
        )
    }

    @Test
    fun `streaming con nube desactivada no disponible`() {
        assertEquals(
            UnavailableReason.CLOUD_DISABLED,
            RemoteAvailability.reasonForSong(streaming(), cloudReady = false, online = true),
        )
    }

    @Test
    fun `streaming eliminada en Drive no disponible`() {
        assertEquals(
            UnavailableReason.REMOVED,
            RemoteAvailability.reasonForSong(
                streaming(cloudAvailable = false),
                cloudReady = true,
                online = true,
            ),
        )
    }

    @Test
    fun `clave fallida marca error`() {
        assertEquals(
            UnavailableReason.ERROR,
            RemoteAvailability.reasonForSong(
                streaming(),
                cloudReady = true,
                online = true,
                failedKeys = setOf("-123"),
            ),
        )
    }

    @Test
    fun `streaming disponible con red nube y clave`() {
        assertNull(RemoteAvailability.reasonForSong(streaming(), cloudReady = true, online = true))
    }

    @Test
    fun `youtube solo necesita red`() {
        assertEquals(
            UnavailableReason.OFFLINE,
            RemoteAvailability.reasonForKey("yt:abc", cloudReady = true, online = false),
        )
        assertNull(RemoteAvailability.reasonForKey("yt:abc", cloudReady = true, online = true))
    }

    @Test
    fun `motivo en cola para nube y youtube`() {
        assertNull(
            RemoteAvailability.reasonForItem(
                mediaKey = "file:///tmp/1.mp3",
                isCloudStreaming = false,
                isYouTube = false,
                cloudReady = false,
                cloudAvailable = true,
                online = false,
            ),
        )
        assertEquals(
            UnavailableReason.CLOUD_DISABLED,
            RemoteAvailability.reasonForItem(
                mediaKey = "musicly-cloud://gdrive/r",
                isCloudStreaming = true,
                isYouTube = false,
                cloudReady = false,
                cloudAvailable = true,
                online = true,
            ),
        )
        assertEquals(
            UnavailableReason.REMOVED,
            RemoteAvailability.reasonForItem(
                mediaKey = "musicly-cloud://gdrive/r",
                isCloudStreaming = true,
                isYouTube = false,
                cloudReady = true,
                cloudAvailable = false,
                online = true,
            ),
        )
        assertEquals(
            UnavailableReason.OFFLINE,
            RemoteAvailability.reasonForItem(
                mediaKey = "yt:abc",
                isCloudStreaming = false,
                isYouTube = true,
                cloudReady = true,
                cloudAvailable = true,
                online = false,
            ),
        )
    }

    @Test
    fun `estado remoto deriva nube lista y visibilidad`() {
        val ready = RemoteStatus(online = true, cloudEnabled = true, hasKey = true)
        assertTrue(ready.cloudReady)
        assertTrue(ready.isCloudDownloadAllowed())
        assertTrue(ready.isVisibleInLibrary(streaming()))

        val disabled = RemoteStatus(online = true, cloudEnabled = false, hasKey = true)
        assertFalse(disabled.cloudReady)
        assertFalse(disabled.isCloudDownloadAllowed())
        assertFalse(disabled.isVisibleInLibrary(streaming()))

        val offline = RemoteStatus(online = false, cloudEnabled = true, hasKey = true)
        assertFalse(offline.isCloudDownloadAllowed())
        assertTrue(offline.isVisibleInLibrary(streaming()))
    }
}
