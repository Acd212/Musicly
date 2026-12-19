package com.alvaro.musicly.ui.common

import android.graphics.Bitmap

/**
 * Difuminado propio para API 24-30 (sin RenderScript, retirado).
 * Se reduce la imagen a ~128 px, se aplica un box blur y se deja que el
 * ImageView la escale: rápido incluso en el Huawei Y7.
 */
object BlurUtils {

    /** Reduce [source] manteniendo proporción; devuelve el original si ya es pequeño. */
    fun downscale(source: Bitmap, maxSize: Int = 128): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= maxSize) return source
        val scale = maxSize.toFloat() / longest
        return Bitmap.createScaledBitmap(
            source,
            (source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    }

    /** Devuelve un bitmap difuminado (pequeño) de [source]. */
    fun blur(source: Bitmap, radius: Int = 8, passes: Int = 2): Bitmap {
        var current = downscale(source)
        repeat(passes.coerceAtLeast(1)) {
            current = boxBlur(current, radius)
        }
        return current
    }

    private fun boxBlur(source: Bitmap, radius: Int): Bitmap {
        val width = source.width
        val height = source.height
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)
        val horizontal = IntArray(pixels.size)
        val vertical = IntArray(pixels.size)
        blurPass(pixels, horizontal, width, height, radius, horizontal = true)
        blurPass(horizontal, vertical, width, height, radius, horizontal = false)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(vertical, 0, width, 0, 0, width, height)
        }
    }

    private fun blurPass(
        src: IntArray,
        dst: IntArray,
        width: Int,
        height: Int,
        radius: Int,
        horizontal: Boolean,
    ) {
        val window = radius * 2 + 1
        for (y in 0 until height) {
            for (x in 0 until width) {
                var alpha = 0
                var red = 0
                var green = 0
                var blue = 0
                for (offset in -radius..radius) {
                    val px = if (horizontal) (x + offset).coerceIn(0, width - 1) else x
                    val py = if (horizontal) y else (y + offset).coerceIn(0, height - 1)
                    val color = src[py * width + px]
                    alpha += (color ushr 24) and 0xFF
                    red += (color shr 16) and 0xFF
                    green += (color shr 8) and 0xFF
                    blue += color and 0xFF
                }
                dst[y * width + x] =
                    ((alpha / window) shl 24) or
                    ((red / window) shl 16) or
                    ((green / window) shl 8) or
                    (blue / window)
            }
        }
    }
}
