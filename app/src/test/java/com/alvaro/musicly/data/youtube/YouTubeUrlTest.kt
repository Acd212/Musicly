package com.alvaro.musicly.data.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeUrlTest {

    private val videoId = "dQw4w9WgXcQ"
    private val playlistId = "PLdQw4w9WgXcQ12345"

    @Test
    fun `acepta enlace watch normal`() {
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("https://www.youtube.com/watch?v=$videoId"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("https://youtube.com/watch?v=$videoId"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("https://m.youtube.com/watch?v=$videoId"),
        )
    }

    @Test
    fun `acepta enlace youtu be`() {
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("https://youtu.be/$videoId"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("https://youtu.be/$videoId?si=abc123"),
        )
    }

    @Test
    fun `acepta enlace de music youtube com`() {
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("https://music.youtube.com/watch?v=$videoId"),
        )
    }

    @Test
    fun `acepta enlace de shorts`() {
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("https://www.youtube.com/shorts/$videoId"),
        )
    }

    @Test
    fun `acepta enlace de live`() {
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("https://www.youtube.com/live/$videoId?si=abc123"),
        )
    }

    @Test
    fun `acepta enlace de embed`() {
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("https://www.youtube.com/embed/$videoId"),
        )
    }

    @Test
    fun `acepta enlace sin esquema`() {
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("youtube.com/watch?v=$videoId"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("www.youtube.com/watch?v=$videoId"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("youtu.be/$videoId"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = null, playlistId = playlistId),
            YouTubeUrl.parse("youtube.com/playlist?list=$playlistId"),
        )
    }

    @Test
    fun `acepta enlace con parametros extra`() {
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("https://www.youtube.com/watch?v=$videoId&t=42s&feature=shared"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("https://music.youtube.com/watch?v=$videoId&si=abc123"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = null, playlistId = playlistId),
            YouTubeUrl.parse("https://www.youtube.com/playlist?list=$playlistId&si=abc123"),
        )
    }

    @Test
    fun `acepta enlace de playlist`() {
        assertEquals(
            YouTubeQuery.Link(videoId = null, playlistId = playlistId),
            YouTubeUrl.parse("https://www.youtube.com/playlist?list=$playlistId"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = null, playlistId = playlistId),
            YouTubeUrl.parse("https://music.youtube.com/playlist?list=$playlistId"),
        )
    }

    @Test
    fun `acepta enlace de video con lista`() {
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = playlistId),
            YouTubeUrl.parse("https://www.youtube.com/watch?v=$videoId&list=$playlistId"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = playlistId),
            YouTubeUrl.parse("https://music.youtube.com/watch?list=$playlistId&v=$videoId"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = playlistId),
            YouTubeUrl.parse("https://youtu.be/$videoId?list=$playlistId"),
        )
    }

    @Test
    fun `texto normal no es un enlace`() {
        assertEquals(
            YouTubeQuery.Text("never gonna give you up"),
            YouTubeUrl.parse("never gonna give you up"),
        )
        assertEquals(
            YouTubeQuery.Text(videoId),
            YouTubeUrl.parse(videoId),
        )
        assertEquals(
            YouTubeQuery.Text("https://example.com/watch?v=$videoId"),
            YouTubeUrl.parse("https://example.com/watch?v=$videoId"),
        )
        assertEquals(
            YouTubeQuery.Text("mira youtube.com/watch?v=$videoId en el navegador"),
            YouTubeUrl.parse("mira youtube.com/watch?v=$videoId en el navegador"),
        )
    }

    @Test
    fun `enlace de youtube sin ID es invalido`() {
        assertEquals(
            YouTubeQuery.InvalidLink,
            YouTubeUrl.parse("https://www.youtube.com/watch"),
        )
        assertEquals(
            YouTubeQuery.InvalidLink,
            YouTubeUrl.parse("https://www.youtube.com/watch?v="),
        )
        assertEquals(
            YouTubeQuery.InvalidLink,
            YouTubeUrl.parse("https://www.youtube.com/"),
        )
        assertEquals(
            YouTubeQuery.InvalidLink,
            YouTubeUrl.parse("https://youtu.be/"),
        )
        assertEquals(
            YouTubeQuery.InvalidLink,
            YouTubeUrl.parse("https://www.youtube.com/playlist?list="),
        )
        assertEquals(
            YouTubeQuery.InvalidLink,
            YouTubeUrl.parse("https://www.youtube.com/results?search_query=rick+astley"),
        )
    }

    @Test
    fun `rechaza ID de video con longitud incorrecta`() {
        // Demasiado corto.
        assertEquals(
            YouTubeQuery.InvalidLink,
            YouTubeUrl.parse("https://www.youtube.com/watch?v=dQw4w9WgXc"),
        )
        assertEquals(
            YouTubeQuery.InvalidLink,
            YouTubeUrl.parse("https://youtu.be/abc"),
        )
        assertEquals(
            YouTubeQuery.InvalidLink,
            YouTubeUrl.parse("https://www.youtube.com/shorts/abc"),
        )
        // Demasiado largo.
        assertEquals(
            YouTubeQuery.InvalidLink,
            YouTubeUrl.parse("https://www.youtube.com/watch?v=${videoId}Q"),
        )
        // Caracteres no válidos en un ID de 11 caracteres.
        assertEquals(
            YouTubeQuery.InvalidLink,
            YouTubeUrl.parse("https://www.youtube.com/watch?v=dQw4w9WgXc!"),
        )
    }

    @Test
    fun `acepta mayusculas en el host y espacios alrededor`() {
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("  HTTPS://WWW.YouTube.COM/watch?v=$videoId  "),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = videoId, playlistId = null),
            YouTubeUrl.parse("\thttps://YOUTU.BE/$videoId\n"),
        )
    }

    @Test
    fun `reconoce mixes RD y deriva su video semilla`() {
        val seed = videoId
        val rdmm = "RDMM$seed"
        val rdamvm = "RDAMVM$seed"
        val rdclak = "RDCLAK$seed"
        val rd = "RD$seed"
        val rdgmem = "RDGMEM${seed}ABC"

        listOf(rdmm, rdamvm, rdclak, rd, rdgmem).forEach { mixId ->
            assertTrue(YouTubeUrl.isMixPlaylistId(mixId))
            assertEquals(
                YouTubeQuery.Link(videoId = null, playlistId = mixId),
                YouTubeUrl.parse("https://www.youtube.com/playlist?list=$mixId"),
            )
            assertEquals(
                YouTubeQuery.Link(videoId = null, playlistId = mixId),
                YouTubeUrl.parse("https://music.youtube.com/playlist?list=$mixId"),
            )
        }

        assertEquals(seed, YouTubeUrl.seedVideoIdFromMixId(rdmm))
        assertEquals(seed, YouTubeUrl.seedVideoIdFromMixId(rdamvm))
        assertEquals(seed, YouTubeUrl.seedVideoIdFromMixId(rdclak))
        assertEquals(seed, YouTubeUrl.seedVideoIdFromMixId(rd))
        assertNull(YouTubeUrl.seedVideoIdFromMixId(rdgmem))

        // Mix con vídeo semilla explícito (`v=`): se conservan ambos IDs.
        assertEquals(
            YouTubeQuery.Link(videoId = seed, playlistId = rdamvm),
            YouTubeUrl.parse("https://www.youtube.com/watch?v=$seed&list=$rdamvm"),
        )
        assertEquals(
            YouTubeQuery.Link(videoId = seed, playlistId = rdamvm),
            YouTubeUrl.parse("https://music.youtube.com/watch?list=$rdamvm&v=$seed"),
        )
    }

    @Test
    fun `no confunde listas normales con mixes`() {
        assertFalse(YouTubeUrl.isMixPlaylistId(playlistId))
        assertFalse(YouTubeUrl.isMixPlaylistId("RD"))
        assertFalse(YouTubeUrl.isMixPlaylistId("RDcorta"))
        assertNull(YouTubeUrl.seedVideoIdFromMixId(playlistId))
        assertNull(YouTubeUrl.seedVideoIdFromMixId("RD"))
        assertEquals("RDAMVM$videoId", YouTubeUrl.mixIdFromBrowseId("VLRDAMVM$videoId"))
        assertEquals("RDAMVM$videoId", YouTubeUrl.mixIdFromBrowseId("RDAMVM$videoId"))
    }

    @Test
    fun `video invalido pero lista valida conserva la lista`() {
        assertEquals(
            YouTubeQuery.Link(videoId = null, playlistId = playlistId),
            YouTubeUrl.parse("https://www.youtube.com/watch?v=abc&list=$playlistId"),
        )
    }
}
