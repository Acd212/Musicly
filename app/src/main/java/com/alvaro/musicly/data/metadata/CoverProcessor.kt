package com.alvaro.musicly.data.metadata

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.max

/** Redimensiona y comprime carátulas para no inflar los archivos ni la RAM. */
object CoverProcessor {

    private const val MAX_TARGET_BYTES = 900_000
    private const val MAX_INPUT_DIMENSION = 32_768

    fun process(bytes: ByteArray, maxSize: Int = 1000, startQuality: Int = 85): ByteArray? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (!validBounds(bounds)) {
            null
        } else {
            var sampleSize = 1
            while (bounds.outWidth / (sampleSize * 2) >= maxSize &&
                bounds.outHeight / (sampleSize * 2) >= maxSize
            ) {
                sampleSize *= 2
            }
            val decoded = BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sampleSize },
            ) ?: return null

            val longest = max(decoded.width, decoded.height)
            val bitmap = if (longest > maxSize) {
                val scale = maxSize.toFloat() / longest
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                decoded
            }

            var quality = startQuality
            var result: ByteArray
            do {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                result = out.toByteArray()
                quality -= 10
            } while (result.size > MAX_TARGET_BYTES && quality >= 55)
            if (bitmap !== decoded) bitmap.recycle()
            result
        }
    } catch (_: OutOfMemoryError) {
        null
    }

    fun decodePreview(bytes: ByteArray, maxSize: Int = 400): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (!validBounds(bounds)) {
            null
        } else {
            var sampleSize = 1
            while (bounds.outWidth / (sampleSize * 2) >= maxSize &&
                bounds.outHeight / (sampleSize * 2) >= maxSize
            ) {
                sampleSize *= 2
            }
            BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sampleSize },
            )
        }
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun validBounds(bounds: BitmapFactory.Options): Boolean =
        bounds.outWidth in 1..MAX_INPUT_DIMENSION && bounds.outHeight in 1..MAX_INPUT_DIMENSION
}
