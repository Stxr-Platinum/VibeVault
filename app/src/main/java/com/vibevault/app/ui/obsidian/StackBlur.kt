package com.vibevault.app.ui.obsidian

import android.graphics.Bitmap

/**
 * Iterative box blur for pre-blurring small downsampled bitmaps (3 passes approximate Gaussian).
 */
object StackBlur {
    fun blur(source: Bitmap, radius: Int, iterations: Int = 3): Bitmap {
        if (radius <= 0) return source.copy(Bitmap.Config.ARGB_8888, true)

        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        val copy = source.copy(Bitmap.Config.ARGB_8888, true)
        copy.getPixels(pixels, 0, w, 0, 0, w, h)

        val buffer = IntArray(w * h)

        repeat(iterations) {
            for (y in 0 until h) {
                val rowOffset = y * w
                var rSum = 0L; var gSum = 0L; var bSum = 0L; var aSum = 0L
                val windowSize = (2 * radius + 1)

                for (ix in -radius..radius) {
                    val px = pixels[rowOffset + ix.coerceIn(0, w - 1)]
                    aSum += (px ushr 24) and 0xFF
                    rSum += (px shr 16) and 0xFF
                    gSum += (px shr 8) and 0xFF
                    bSum += px and 0xFF
                }

                for (x in 0 until w) {
                    buffer[rowOffset + x] = (
                        ((aSum / windowSize).toInt().coerceIn(0, 255) shl 24) or
                            ((rSum / windowSize).toInt().coerceIn(0, 255) shl 16) or
                            ((gSum / windowSize).toInt().coerceIn(0, 255) shl 8) or
                            (bSum / windowSize).toInt().coerceIn(0, 255)
                        )

                    val removeX = (x - radius).coerceIn(0, w - 1)
                    val removePx = pixels[rowOffset + removeX]
                    aSum -= (removePx ushr 24) and 0xFF
                    rSum -= (removePx shr 16) and 0xFF
                    gSum -= (removePx shr 8) and 0xFF
                    bSum -= removePx and 0xFF

                    val addX = (x + radius + 1).coerceIn(0, w - 1)
                    val addPx = pixels[rowOffset + addX]
                    aSum += (addPx ushr 24) and 0xFF
                    rSum += (addPx shr 16) and 0xFF
                    gSum += (addPx shr 8) and 0xFF
                    bSum += addPx and 0xFF
                }
            }

            for (x in 0 until w) {
                var rSum = 0L; var gSum = 0L; var bSum = 0L; var aSum = 0L
                val windowSize = (2 * radius + 1)

                for (iy in -radius..radius) {
                    val px = buffer[iy.coerceIn(0, h - 1) * w + x]
                    aSum += (px ushr 24) and 0xFF
                    rSum += (px shr 16) and 0xFF
                    gSum += (px shr 8) and 0xFF
                    bSum += px and 0xFF
                }

                for (y in 0 until h) {
                    pixels[y * w + x] = (
                        ((aSum / windowSize).toInt().coerceIn(0, 255) shl 24) or
                            ((rSum / windowSize).toInt().coerceIn(0, 255) shl 16) or
                            ((gSum / windowSize).toInt().coerceIn(0, 255) shl 8) or
                            (bSum / windowSize).toInt().coerceIn(0, 255)
                        )

                    val removeY = (y - radius).coerceIn(0, h - 1)
                    val removePx = buffer[removeY * w + x]
                    aSum -= (removePx ushr 24) and 0xFF
                    rSum -= (removePx shr 16) and 0xFF
                    gSum -= (removePx shr 8) and 0xFF
                    bSum -= removePx and 0xFF

                    val addY = (y + radius + 1).coerceIn(0, h - 1)
                    val addPx = buffer[addY * w + x]
                    aSum += (addPx ushr 24) and 0xFF
                    rSum += (addPx shr 16) and 0xFF
                    gSum += (addPx shr 8) and 0xFF
                    bSum += addPx and 0xFF
                }
            }
        }

        copy.setPixels(pixels, 0, w, 0, 0, w, h)
        return copy
    }
}
