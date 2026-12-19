package com.alvaro.musicly.data.cloud

import com.alvaro.musicly.data.local.Song

/** Enlaces públicos de carpetas de Google Drive y utilidades de ids. */
object DriveLinks {

    private val FOLDER_PATTERNS = listOf(
        Regex("""drive\.google\.com/drive/(?:u/\d+/)?folders/([A-Za-z0-9_-]{10,})"""),
        Regex("""drive\.google\.com/open\?id=([A-Za-z0-9_-]{10,})"""),
        Regex("""drive\.google\.com/.*[?&]id=([A-Za-z0-9_-]{10,})"""),
    )

    /** Extrae el id de carpeta de un enlace público de Drive; null si no es válido. */
    fun folderIdFromUrl(input: String): String? {
        val text = input.trim()
        if (text.isEmpty()) return null
        for (pattern in FOLDER_PATTERNS) {
            val match = pattern.find(text) ?: continue
            return match.groupValues[1]
        }
        return null
    }

    fun canonicalUrl(folderId: String): String =
        "https://drive.google.com/drive/folders/$folderId"
}

object CloudIds {

    /**
     * mediaId sintético negativo y estable para una pista en streaming.
     * Queda fuera del rango de MediaStore positivo y del rango bajo de Opus
     * sin indexar.
     */
    fun mediaIdFor(remoteId: String): Long {
        var hash = -3750763034362895579L // FNV-1a 64 offset basis
        for (byte in remoteId.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toLong() and 0xffL)
            hash *= 1099511628211L
        }
        val magnitude = (hash and Long.MAX_VALUE) % 9_000_000_000_000_000L
        return -(magnitude + 1_000_000_000L)
    }

    /** Id local de reserva cuando el sistema no devuelve un id de MediaStore. */
    fun localFallbackId(path: String): Long {
        var hash = -3750763034362895579L
        for (byte in path.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toLong() and 0xffL)
            hash *= 1099511628211L
        }
        return ((hash and Long.MAX_VALUE) % 9_000_000_000_000_000L) + 1_000_000_000L
    }

    fun cloudUri(remoteId: String): String = Song.CLOUD_URI_PREFIX + remoteId

    fun remoteIdFromUri(uri: String): String? {
        val text = uri.trim()
        return when {
            text.startsWith(Song.CLOUD_URI_PREFIX) ->
                text.removePrefix(Song.CLOUD_URI_PREFIX).substringBefore('?').takeIf { it.isNotBlank() }
            text.startsWith("gdrive:") ->
                text.removePrefix("gdrive:").substringBefore('?').takeIf { it.isNotBlank() }
            else -> null
        }
    }
}
