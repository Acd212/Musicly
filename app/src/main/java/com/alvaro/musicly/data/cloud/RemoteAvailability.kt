package com.alvaro.musicly.data.cloud

import androidx.annotation.StringRes
import com.alvaro.musicly.R
import com.alvaro.musicly.data.local.Song

/** Motivo por el que una pista remota no se puede reproducir ahora mismo. */
enum class UnavailableReason(@StringRes val messageRes: Int) {
    OFFLINE(R.string.cloud_unavailable_offline),
    CLOUD_DISABLED(R.string.cloud_unavailable_disabled),
    REMOVED(R.string.cloud_unavailable_removed),
    ERROR(R.string.cloud_unavailable_error),
}

/**
 * Disponibilidad de pistas remotas (Google Drive y YouTube). Los archivos
 * locales, incluidas las copias descargadas de Drive, siempre están disponibles.
 */
object RemoteAvailability {

    fun isCloudUri(mediaKey: String): Boolean =
        mediaKey.startsWith(Song.CLOUD_URI_PREFIX) || mediaKey.startsWith("gdrive:")

    fun isRemoteKey(mediaKey: String): Boolean =
        isCloudUri(mediaKey) || mediaKey.startsWith("yt:")

    fun reasonForSong(
        song: Song,
        cloudReady: Boolean,
        online: Boolean,
        failedKeys: Set<String> = emptySet(),
    ): UnavailableReason? {
        if (!song.isCloudStreaming) return null
        if (song.mediaId.toString() in failedKeys) return UnavailableReason.ERROR
        if (!cloudReady) return UnavailableReason.CLOUD_DISABLED
        if (!song.cloudAvailable) return UnavailableReason.REMOVED
        if (!online) return UnavailableReason.OFFLINE
        return null
    }

    fun reasonForKey(
        mediaKey: String,
        cloudReady: Boolean,
        online: Boolean,
        song: Song? = null,
        failedKeys: Set<String> = emptySet(),
    ): UnavailableReason? {
        if (mediaKey in failedKeys) return UnavailableReason.ERROR
        val cloud = isCloudUri(mediaKey) || song?.isCloudStreaming == true
        if (cloud) {
            if (!cloudReady) return UnavailableReason.CLOUD_DISABLED
            if (song != null && !song.cloudAvailable) return UnavailableReason.REMOVED
            if (!online) return UnavailableReason.OFFLINE
            return null
        }
        if (mediaKey.startsWith("yt:")) {
            return if (online) null else UnavailableReason.OFFLINE
        }
        return null
    }

    /** Motivo para elementos de cola/reproducción donde solo hay mediaId y tipo. */
    fun reasonForItem(
        mediaKey: String,
        isCloudStreaming: Boolean,
        isYouTube: Boolean,
        cloudReady: Boolean,
        cloudAvailable: Boolean,
        online: Boolean,
        failedKeys: Set<String> = emptySet(),
    ): UnavailableReason? {
        if (mediaKey in failedKeys) return UnavailableReason.ERROR
        if (isCloudStreaming) {
            if (!cloudReady) return UnavailableReason.CLOUD_DISABLED
            if (!cloudAvailable) return UnavailableReason.REMOVED
            if (!online) return UnavailableReason.OFFLINE
            return null
        }
        if (isYouTube) return if (online) null else UnavailableReason.OFFLINE
        return null
    }
}


/** Estado reactivo de conectividad y nube para atenuar/filtrar pistas remotas. */
data class RemoteStatus(
    val online: Boolean,
    val cloudEnabled: Boolean,
    val hasKey: Boolean,
    val failedKeys: Set<String> = emptySet(),
) {
    val cloudReady: Boolean get() = cloudEnabled && hasKey

    fun reasonFor(song: Song): UnavailableReason? =
        RemoteAvailability.reasonForSong(song, cloudReady, online, failedKeys)

    fun reasonForKey(mediaKey: String, song: Song? = null): UnavailableReason? =
        RemoteAvailability.reasonForKey(mediaKey, cloudReady, online, song, failedKeys)

    fun reasonForQueue(
        mediaKey: String,
        isCloudStreaming: Boolean,
        isYouTube: Boolean,
        cloudAvailable: Boolean = true,
    ): UnavailableReason? = RemoteAvailability.reasonForItem(
        mediaKey = mediaKey,
        isCloudStreaming = isCloudStreaming,
        isYouTube = isYouTube,
        cloudReady = cloudReady,
        cloudAvailable = cloudAvailable,
        online = online,
        failedKeys = failedKeys,
    )

    /** Las pistas solo en streaming se ocultan cuando Nube no está lista. */
    fun isVisibleInLibrary(song: Song): Boolean = !song.isCloudStreaming || cloudReady

    fun isCloudDownloadAllowed(): Boolean = cloudReady && online

    companion object {
        val Empty = RemoteStatus(online = false, cloudEnabled = false, hasKey = false)
    }
}
