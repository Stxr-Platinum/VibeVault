// Adapted from Obsidian Music (https://github.com/Varun7009/Obsidian-Music), GPL-3.0.
package com.vibevault.app.ui.screens.player

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns a cover into the pencil drawing the Sketch Wave shows. Only needed below API 33, where the
 * transition cannot compute its contours in an AGSL shader.
 */
internal object ArtworkContourExtractor {

    private const val INK_MAX_DIM = 480

    /** [bitmap] must be a software bitmap. */
    suspend fun inkSketch(bitmap: Bitmap): Bitmap = withContext(Dispatchers.Default) {
        val scale = (INK_MAX_DIM.toFloat() / max(bitmap.width, bitmap.height)).coerceAtMost(1f)
        val width = (bitmap.width * scale).toInt().coerceAtLeast(8)
        val height = (bitmap.height * scale).toInt().coerceAtLeast(8)
        val pixels = IntArray(width * height)
        Bitmap.createScaledBitmap(bitmap, width, height, true).getPixels(pixels, 0, width, 0, 0, width, height)
        Bitmap.createBitmap(renderInkSketch(pixels, width, height), width, height, Bitmap.Config.ARGB_8888)
    }

    /** Colour-dodge graphite tone, RGB Sobel contours and diagonal shadow hatching on warm paper. */
    fun renderInkSketch(pixels: IntArray, width: Int, height: Int): IntArray {
        val count = width * height
        val rIn = FloatArray(count) { ((pixels[it] ushr 16) and 0xFF).toFloat() }
        val gIn = FloatArray(count) { ((pixels[it] ushr 8) and 0xFF).toFloat() }
        val bIn = FloatArray(count) { (pixels[it] and 0xFF).toFloat() }
        val lum = FloatArray(count)
        for (i in 0 until count) {
            lum[i] = 0.299f * rIn[i] + 0.587f * gIn[i] + 0.114f * bIn[i]
        }

        // Separable blur passes (Fine sigma ~0.85, Coarse sigma ~1.85) for XDoG ink depth
        val fineH = FloatArray(count)
        val fine = FloatArray(count)
        val coarseH = FloatArray(count)
        val coarse = FloatArray(count)

        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val xm1 = row + (x - 1).coerceAtLeast(0)
                val x0 = row + x
                val xp1 = row + (x + 1).coerceAtMost(width - 1)
                fineH[x0] = 0.25f * lum[xm1] + 0.50f * lum[x0] + 0.25f * lum[xp1]

                val xm3 = row + (x - 3).coerceAtLeast(0)
                val xm2 = row + (x - 2).coerceAtLeast(0)
                val xp2 = row + (x + 2).coerceAtMost(width - 1)
                val xp3 = row + (x + 3).coerceAtMost(width - 1)
                coarseH[x0] = (
                    lum[xm3] + 6f * lum[xm2] + 15f * lum[xm1] + 20f * lum[x0] +
                        15f * lum[xp1] + 6f * lum[xp2] + lum[xp3]
                    ) * (1f / 64f)
            }
        }

        for (y in 0 until height) {
            val ym3 = (y - 3).coerceAtLeast(0) * width
            val ym2 = (y - 2).coerceAtLeast(0) * width
            val ym1 = (y - 1).coerceAtLeast(0) * width
            val y0 = y * width
            val yp1 = (y + 1).coerceAtMost(height - 1) * width
            val yp2 = (y + 2).coerceAtMost(height - 1) * width
            val yp3 = (y + 3).coerceAtMost(height - 1) * width
            for (x in 0 until width) {
                fine[y0 + x] = 0.25f * fineH[ym1 + x] + 0.50f * fineH[y0 + x] + 0.25f * fineH[yp1 + x]
                coarse[y0 + x] = (
                    coarseH[ym3 + x] + 6f * coarseH[ym2 + x] + 15f * coarseH[ym1 + x] + 20f * coarseH[y0 + x] +
                        15f * coarseH[yp1 + x] + 6f * coarseH[yp2 + x] + coarseH[yp3 + x]
                    ) * (1f / 64f)
            }
        }

        val outPixels = IntArray(count)
        for (y in 0 until height) {
            val ym1 = (y - 1).coerceAtLeast(0) * width
            val y0 = y * width
            val yp1 = (y + 1).coerceAtMost(height - 1) * width
            for (x in 0 until width) {
                val xm1 = (x - 1).coerceAtLeast(0)
                val xp1 = (x + 1).coerceAtMost(width - 1)
                val i = y0 + x

                val gxR = (-rIn[ym1 + xm1] + rIn[ym1 + xp1]) + (-2f * rIn[y0 + xm1] + 2f * rIn[y0 + xp1]) + (-rIn[yp1 + xm1] + rIn[yp1 + xp1])
                val gyR = (-rIn[ym1 + xm1] - 2f * rIn[ym1 + x] - rIn[ym1 + xp1]) + (rIn[yp1 + xm1] + 2f * rIn[yp1 + x] + rIn[yp1 + xp1])
                val gxG = (-gIn[ym1 + xm1] + gIn[ym1 + xp1]) + (-2f * gIn[y0 + xm1] + 2f * gIn[y0 + xp1]) + (-gIn[yp1 + xm1] + gIn[yp1 + xp1])
                val gyG = (-gIn[ym1 + xm1] - 2f * gIn[ym1 + x] - gIn[ym1 + xp1]) + (gIn[yp1 + xm1] + 2f * gIn[yp1 + x] + gIn[yp1 + xp1])
                val gxB = (-bIn[ym1 + xm1] + bIn[ym1 + xp1]) + (-2f * bIn[y0 + xm1] + 2f * bIn[y0 + xp1]) + (-bIn[yp1 + xm1] + bIn[yp1 + xp1])
                val gyB = (-bIn[ym1 + xm1] - 2f * bIn[ym1 + x] - bIn[ym1 + xp1]) + (bIn[yp1 + xm1] + 2f * bIn[yp1 + x] + bIn[yp1 + xp1])

                val maxSq = max(gxR * gxR + gyR * gyR, max(gxG * gxG + gyG * gyG, gxB * gxB + gyB * gyB))
                val sobelEdge = sqrt(maxSq)

                // Classic ColorDodge graphite tone + multi-weight RGB contour + diagonal shadow hatching
                val lNorm = (lum[i] / 255f).coerceIn(0f, 1f)
                val blurWideNorm = (coarse[i] / 255f).coerceIn(0f, 1f)
                val dodgeRaw = (lNorm / (blurWideNorm + 0.035f)).coerceIn(0f, 1.35f) / 1.05f
                val dodgeTone = sqrt(dodgeRaw.coerceIn(0f, 1f)) * dodgeRaw.coerceIn(0f, 1f)

                val dog = fine[i] - 0.965f * coarse[i]
                val fineEdge = ((sobelEdge - 14f) / 95f).coerceIn(0f, 0.90f)
                val dogEdge = if (dog < -1.0f) ((-dog - 1.0f) / 10f).coerceIn(0f, 0.85f) else 0f
                val strokeWeight = max(fineEdge, dogEdge)

                val shadowAmt = ((0.58f - lNorm) / 0.52f).coerceIn(0f, 1f)
                val deepShadow = ((0.32f - lNorm) / 0.30f).coerceIn(0f, 1f)
                val h1 = 0.5f + 0.5f * sin((x + y) * 1.15f + sin(x * 0.08f) * 1.4f)
                val h2 = 0.5f + 0.5f * sin((x - y) * 1.25f + cos(y * 0.08f) * 1.4f)
                val hatch1 = if (h1 < 0.68f) ((0.68f - h1) / 0.50f).coerceIn(0f, 1f) else 0f
                val hatch2 = if (h2 < 0.72f) ((0.72f - h2) / 0.50f).coerceIn(0f, 1f) else 0f
                val hatch = shadowAmt * hatch1 * 0.42f + deepShadow * hatch2 * 0.36f

                val graphite = (1f - dodgeTone * (1f - strokeWeight) + hatch).coerceIn(0f, 0.95f)
                val paper = (1f - graphite).coerceIn(0.04f, 0.97f)
                val rOut = (27 + (paper * 217f).toInt()).coerceIn(0, 255)
                val gOut = (29 + (paper * 214f).toInt()).coerceIn(0, 255)
                val bOut = (37 + (paper * 202f).toInt()).coerceIn(0, 255)
                outPixels[i] = (0xFF shl 24) or (rOut shl 16) or (gOut shl 8) or bOut
            }
        }
        return outPixels
    }
}
