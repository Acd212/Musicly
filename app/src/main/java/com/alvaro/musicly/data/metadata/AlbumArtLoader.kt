package com.alvaro.musicly.data.metadata

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Extrae la carátula incrustada del audio y la cachea en memoria y disco.
 * La decodifica con muestreo para no cargar bitmaps grandes en el Huawei Y7.
 */
class AlbumArtLoader(private val context: Context) {

    companion object {
        private val memoryCache = object : LruCache<Long, Bitmap>(6) {}
        private const val MAX_EMBEDDED_COVER_BYTES = 20 * 1024 * 1024

        fun invalidate(context: Context, mediaId: Long) {
            memoryCache.remove(mediaId)
            runCatching { File(context.cacheDir, "covers/$mediaId.jpg").delete() }
        }
    }

    private val diskDir: File by lazy {
        File(context.cacheDir, "covers").apply { mkdirs() }
    }

    suspend fun load(mediaId: Long, contentUri: String): Bitmap? = withContext(Dispatchers.IO) {
        memoryCache.get(mediaId)?.let { return@withContext it }

        val file = File(diskDir, "$mediaId.jpg")
        val bitmap = if (file.exists()) {
            decodeFile(file)
        } else {
            extract(contentUri)?.also { bmp ->
                runCatching {
                    file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                }
            }
        }

        if (bitmap != null) memoryCache.put(mediaId, bitmap)
        bitmap
    }

    private fun decodeFile(file: File): Bitmap? =
        runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()

    private fun extract(contentUri: String): Bitmap? {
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
