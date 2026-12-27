package com.acd212.musicly.ui.youtube

import com.acd212.musicly.data.ytmusic.YtMusicCard
import com.acd212.musicly.data.ytmusic.YtMusicCardType
import com.acd212.musicly.data.ytmusic.YtMusicDownloaded
import com.acd212.musicly.data.ytmusic.YtMusicSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class YtMusicRowTest {

    private fun song(videoId: String, title: String = "T") = YtMusicSong(
        videoId = videoId,
        title = title,
        artists = "Artista",
        album = null,
        durationSeconds = 120,
        thumbnailUrl = null,
    )

    @Test
    fun `las canciones se identifican por videoId`() {
        assertEquals("song:abc", YtMusicRow.Song(song("abc")).stableKey)
        assertNotEquals(
            YtMusicRow.Song(song("abc")).stableKey,
            YtMusicRow.Song(song("def")).stableKey,
        )
    }

    @Test
    fun `cancion sin videoId usa titulo y artista como respaldo`() {
        val row = YtMusicRow.Song(song("", title = "Mi canción"))
        assertEquals("song:Mi canción|Artista", row.stableKey)
        assertEquals(row.stableKey, YtMusicRow.Song(song("", title = "Mi canción")).stableKey)
    }

    @Test
    fun `las tarjetas incluyen tipo y browseId`() {
        val album = YtMusicCard(
            browseId = "MPREb1",
            params = null,
            title = "Álbum",
            subtitle = "Artista",
            thumbnailUrl = null,
            type = YtMusicCardType.ALBUM,
        )
        val playlist = album.copy(type = YtMusicCardType.PLAYLIST)
        assertEquals("card:ALBUM:MPREb1", YtMusicRow.Card(album).stableKey)
        assertNotEquals(
            YtMusicRow.Card(album).stableKey,
            YtMusicRow.Card(playlist).stableKey,
        )
    }

    @Test
    fun `las descargadas se identifican por ruta de archivo con respaldo a videoId`() {
        val downloaded = YtMusicDownloaded(
            videoId = "vid1",
            title = "T",
            artist = "A",
            durationSeconds = 10,
            thumbnailUrl = null,
            filePath = "/storage/Musicly/vid1.mp3",
        )
        assertEquals("downloaded:/storage/Musicly/vid1.mp3", YtMusicRow.Downloaded(downloaded).stableKey)
        assertEquals(
            "downloaded:vid1",
            YtMusicRow.Downloaded(downloaded.copy(filePath = "")).stableKey,
        )
    }

    @Test
    fun `cabeceras y carruseles conservan su clave`() {
        assertEquals("h", YtMusicRow.Header("h", "Título").stableKey)
        assertEquals("c", YtMusicRow.Carousel("c", emptyList()).stableKey)
    }
}
