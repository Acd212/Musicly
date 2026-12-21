package com.alvaro.musicly.data.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeUrlsTest {

    @Test
    fun `acepta https publico`() {
        assertTrue(SafeUrls.isSafe("https://musicbrainz.org/ws/2/recording/?query=x"))
        assertTrue(SafeUrls.isSafe("https://i.ytimg.com/vi/abc/mqdefault.jpg"))
    }

    @Test
    fun `acepta subdominios de la lista blanca`() {
        assertTrue(SafeUrls.isSafe("https://is1-ssl.mzstatic.com/image/thumb/x.jpg", SafeUrls.COVER_HOSTS))
        assertTrue(SafeUrls.isSafe("https://rr1---sn-abc.googlevideo.com/videoplayback?id=1", SafeUrls.STREAM_HOSTS))
        assertTrue(SafeUrls.isSafe("https://objects.githubusercontent.com/x.apk", SafeUrls.GITHUB_HOSTS))
        // Host al que redirige la descarga de un asset de release.
        assertTrue(
            SafeUrls.isSafe(
                "https://release-assets.githubusercontent.com/github-production-release-asset/x.apk?sig=1",
                SafeUrls.GITHUB_HOSTS,
            ),
        )
    }

    @Test
    fun `acepta miniaturas de yt3 ggpht`() {
        assertTrue(SafeUrls.isSafe("https://yt3.ggpht.com/abc", SafeUrls.COVER_HOSTS))
    }

    @Test
    fun `rechaza http y esquemas locales`() {
        assertFalse(SafeUrls.isSafe("http://musicbrainz.org/x"))
        assertFalse(SafeUrls.isSafe("file:///data/data/x"))
        assertFalse(SafeUrls.isSafe("content://com.android.providers/x"))
        assertFalse(SafeUrls.isSafe("javascript:alert(1)"))
    }

    @Test
    fun `rechaza hosts privados y locales`() {
        assertFalse(SafeUrls.isSafe("https://localhost/x"))
        assertFalse(SafeUrls.isSafe("https://127.0.0.1/x"))
        assertFalse(SafeUrls.isSafe("https://192.168.1.10/x"))
        assertFalse(SafeUrls.isSafe("https://10.0.0.5/x"))
        assertFalse(SafeUrls.isSafe("https://169.254.1.1/x"))
        assertFalse(SafeUrls.isSafe("https://[::1]/x"))
        assertFalse(SafeUrls.isSafe("https://router.local/x"))
    }

    @Test
    fun `rechaza credenciales embebidas`() {
        assertFalse(SafeUrls.isSafe("https://user:pass@musicbrainz.org/x"))
    }

    @Test
    fun `rechaza host fuera de la lista blanca`() {
        assertFalse(SafeUrls.isSafe("https://evil.example.com/x", SafeUrls.COVER_HOSTS))
        assertFalse(SafeUrls.isSafe("https://musicbrainz.org.evil.com/x", SafeUrls.COVER_HOSTS))
    }

    @Test
    fun `rechaza puertos no estandar`() {
        assertFalse(SafeUrls.isSafe("https://musicbrainz.org:8443/x"))
    }
}
