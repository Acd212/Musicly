package com.alvaro.musicly.data.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import java.io.IOException
import java.net.InetAddress

/**
 * Validación centralizada de URLs externas: solo HTTPS, sin credenciales,
 * sin hosts privados/locales y, opcionalmente, limitadas a una lista blanca.
 *
 * Se usa en MetadataRepository, EditTagsActivity, UpdateChecker, descargas y Coil.
 */
object SafeUrls {

    /** Proveedores de metadatos y carátulas automáticas. */
    val COVER_HOSTS = setOf(
        "musicbrainz.org",
        "coverartarchive.org",
        "itunes.apple.com",
        "mzstatic.com",
        "api.deezer.com",
        "dzcdn.net",
        "i.ytimg.com",
        "img.youtube.com",
        "ytimg.com",
        // Miniaturas de YouTube Music (yt3.ggpht.com).
        "ggpht.com",
        // Cover Art Archive redirige las imágenes a su almacenamiento en archive.org.
        "archive.org",
        // Miniaturas de Google Drive (lh3.googleusercontent.com…).
        "googleusercontent.com",
    )

    /** Releases y descarga del APK de actualización. */
    val GITHUB_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        // Los assets de release redirigen a este host desde 2024.
        "release-assets.githubusercontent.com",
    )

    /** Streaming de audio de YouTube. */
    val STREAM_HOSTS = setOf("googlevideo.com")

    /** API y miniaturas públicas de Google Drive. */
    val DRIVE_HOSTS = setOf(
        "googleapis.com",
        "googleusercontent.com",
        "drive.google.com",
    )

    /**
     * Valida [url] y la devuelve como [HttpUrl]. Lanza [IllegalArgumentException]
     * con un motivo legible si no es segura.
     */
    fun requireSafe(url: String, allowedHosts: Set<String>? = null): HttpUrl {
        val parsed = url.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("URL no válida")
        require(parsed.scheme == "https") { "Solo se permite HTTPS" }
        require(parsed.username.isEmpty() && parsed.password.isEmpty()) {
            "La URL no puede llevar credenciales"
        }
        require(parsed.port == 443) { "Puerto no permitido" }
        require(!isPrivateHost(parsed.host)) { "Host privado o local no permitido" }
        if (allowedHosts != null) {
            require(hostMatches(parsed.host, allowedHosts)) {
                "Host no permitido: ${parsed.host}"
            }
        }
        return parsed
    }

    /** Igual que [requireSafe] pero devuelve null en lugar de lanzar. */
    fun safeOrNull(url: String, allowedHosts: Set<String>? = null): HttpUrl? =
        runCatching { requireSafe(url, allowedHosts) }.getOrNull()

    fun isSafe(url: String, allowedHosts: Set<String>? = null): Boolean =
        safeOrNull(url, allowedHosts) != null

    /** true si [host] es igual a alguna entrada o subdominio de ella. */
    fun hostMatches(host: String, allowedHosts: Set<String>): Boolean {
        val normalized = host.lowercase().trimEnd('.')
        return allowedHosts.any { allowed ->
            val entry = allowed.lowercase()
            normalized == entry || normalized.endsWith(".$entry")
        }
    }

    /** Rechaza localhost, dominios locales y literales de IP privadas/reservadas. */
    fun isPrivateHost(host: String): Boolean {
        val normalized = host.lowercase().trim().trim('[', ']').trimEnd('.')
        if (normalized.isEmpty()) return true
        if (normalized == "localhost" ||
            normalized.endsWith(".localhost") ||
            normalized.endsWith(".local") ||
            normalized.endsWith(".internal")
        ) {
            return true
        }
        val address = literalAddress(normalized) ?: return false
        return address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
    }

    /**
     * Interceptor para OkHttp que valida cada petición de red, incluidas las
     * redirecciones (OkHttp vuelve a pasar por los network interceptors en cada salto),
     * y corta las cadenas de más de [MAX_REDIRECTS] saltos.
     */
    fun validatingInterceptor(allowedHosts: Set<String>? = null): Interceptor =
        Interceptor { chain ->
            var request = chain.request()
            val counter = request.tag(RedirectCounter::class.java)
                ?: RedirectCounter().also { counter ->
                    request = request.newBuilder()
                        .tag(RedirectCounter::class.java, counter)
                        .build()
                }
            counter.count++
            if (counter.count > MAX_REDIRECTS + 1) {
                throw IOException("Demasiadas redirecciones")
            }
            try {
                requireSafe(request.url.toString(), allowedHosts)
            } catch (e: IllegalArgumentException) {
                throw IOException(e.message ?: "URL no permitida", e)
            }
            chain.proceed(request)
        }

    /** Contador por llamada HTTP, conservado entre redirecciones mediante un tag. */
    private class RedirectCounter {
        var count = 0
    }

    /** Resuelve un literal IP sin hacer DNS; null si el host es un nombre. */
    private fun literalAddress(host: String): InetAddress? {
        val isIpv4 = IPV4.matches(host)
        val isIpv6 = host.contains(':')
        if (!isIpv4 && !isIpv6) return null
        return runCatching { InetAddress.getByName(host) }.getOrNull()
    }

    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private const val MAX_REDIRECTS = 3
}
