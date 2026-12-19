package com.alvaro.musicly.data.metadata

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.network.SafeUrls
import com.alvaro.musicly.util.readLimited
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Extrae la carátula incrustada del audio (o la miniatura remota de una pista
 * en streaming de Drive) y la cachea en memoria y disco.
 */
class AlbumArtLoader(private val context: Context) {

    companion object {
        private val memoryCache = object : LruCache<Long, Bitmap>(6) {}
        private const val MAX_EMBEDDED_COVER_BYTES = 20 * 1024 * 1024
        private const val MAX_REMOTE_COVER_BYTES = 10 * 1024 * 1024L

        fun invalidate(context: Context, mediaId: Long) {
            memoryCache.remove(mediaId)
            runCatching { File(context.cacheDir, "covers/$mediaId.jpg").delete() }
        }
    }

    private val diskDir: File by lazy {
        File(context.cacheDir, "covers").apply { mkdirs() }
    }

    private val coverClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .addNetworkInterceptor(SafeUrls.validatingInterceptor(SafeUrls.COVER_HOSTS))
            .build()
    }

    suspend fun load(song: Song): Bitmap? = load(
        mediaId = song.mediaId,
        contentUri = song.contentUri,
        thumbnailUrl = song.thumbnailUrl.takeIf { song.isCloudStreaming },
    )

    suspend fun load(
        mediaId: Long,
        contentUri: String,
        thumbnailUrl: String? = null,
    ): Bitmap? = withContext(Dispatchers.IO) {
        memoryCache.get(mediaId)?.let { return@withContext it }

        val file = File(diskDir, "$mediaId.jpg")
        val bitmap = if (file.exists()) {
            decodeFile(file)
        } else {
            val fetched = if (thumbnailUrl != null) {
                fetchRemoteCover(thumbnailUrl)
            } else {
                extract(contentUri)
            }
            fetched?.also { bmp ->
                runCatching {
                    file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                }
            }
        }

        if (bitmap != null) memoryCache.put(mediaId, bitmap)
        bitmap
    }

    private fun fetchRemoteCover(url: String): Bitmap? {
        val safe = SafeUrls.safeOrNull(url, SafeUrls.COVER_HOSTS) ?: return null
        return runCatching {
            val request = Request.Builder()
                .url(safe)
                .header("User-Agent", com.alvaro.musicly.data.youtube.YouTubeHttp.USER_AGENT)
                .build()
            coverClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body ?: return@use null
                val bytes = body.byteStream().readLimited(MAX_REMOTE_COVER_BYTES)
                CoverProcessor.decodePreview(bytes, 512)
            }
        }.getOrNull()
    }

    private fun decodeFile(file: File): Bitmap? =
        runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()

    private fun extract(contentUri: String): Bitmap? {
        if (contentUri.startsWith(Song.CLOUD_URI_PREFIX)) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, Uri.parse(contentUri))
            retriever.embeddedPicture
                ?.takeIf { it.size <= MAX_EMBEDDED_COVER_BYTES }
                ?.let { decodeSampled(it) }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeSampled(bytes: ByteArray, targetSize: Int = 512): Bitmap? {
        if (bytes.size > MAX_EMBEDDED_COVER_BYTES) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            while (bounds.outWidth / (sampleSize * 2) >= targetSize &&
                bounds.outHeight / (sampleSize * 2) >= targetSize
            ) {
                sampleSize *= 2
            }

            val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}
