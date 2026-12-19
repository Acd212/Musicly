package com.alvaro.musicly.ui.common

import androidx.media3.common.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackUiStateTest {

    @Test
    fun `clave local es el mediaId`() {
        val item = MediaItem.Builder().setMediaId("42").build()
        assertEquals("42", item.playbackKey())
    }

    @Test
    fun `clave youtube conserva el prefijo`() {
        val item = MediaItem.Builder().setMediaId("yt:abc123").build()
        assertEquals("yt:abc123", item.playbackKey())
    }
}
