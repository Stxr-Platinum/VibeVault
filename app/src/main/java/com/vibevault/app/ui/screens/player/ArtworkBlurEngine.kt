/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */
package com.vibevault.app.ui.screens.player

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private const val BLUR_TARGET_SIZE_PX = 128
private const val BLUR_RADIUS = 10
private const val BLUR_PASSES = 3

private val blurCache = ConcurrentHashMap<String, ImageBitmap>()

/**
 * Loads, downsamples, and box-blurs the artwork off the main thread.
 * Caches by URL to avoid re-blurring on recompositions and eliminates expensive
 * per-frame Modifier.blur RenderEffects on the UI/GPU thread.
 */
@Composable
fun rememberArtworkBlurBitmap(artworkUrl: String?): ImageBitmap? {
    val context = LocalContext.current
    val url = artworkUrl?.takeIf { it.isNotBlank() }

    var blurredBitmap by remember {
        mutableStateOf(url?.let(blurCache::get))
    }

    LaunchedEffect(url) {
        if (url == null) {
            blurredBitmap = null
            return@LaunchedEffect
        }

        blurCache[url]?.let {
            blurredBitmap = it
            return@LaunchedEffect
        }

        withContext(Dispatchers.IO) {
            val request = ImageRequest.Builder(context)
                .data(url)
                .size(BLUR_TARGET_SIZE_PX, BLUR_TARGET_SIZE_PX)
                .scale(Scale.FILL)
                .allowHardware(false)
                .build()

            val drawable = runCatching {
                (context.imageLoader.execute(request) as? SuccessResult)?.drawable
            }.getOrNull() ?: return@withContext

            val sourceBitmap = (drawable as? BitmapDrawable)?.bitmap ?: return@withContext

            val blurred = withContext(Dispatchers.Default) {
                applyBoxBlur(sourceBitmap, BLUR_PASSES, BLUR_RADIUS)
            }

            if (blurred != null) {
                if (blurCache.size > 64) {
                    blurCache.clear()
                }
                blurCache[url] = blurred
                blurredBitmap = blurred
            }
        }
    }

    return blurredBitmap
}

private fun applyBoxBlur(src: Bitmap, passes: Int, radius: Int): ImageBitmap? {
    val width = src.width
    val height = src.height
    if (width < 2 || height < 2) return src.asImageBitmap()

    val softwareBitmap = if (src.config == Bitmap.Config.HARDWARE) {
        src.copy(Bitmap.Config.ARGB_8888, false)
    } else {
        src
    }

    val scaledWidth = minOf(width, BLUR_TARGET_SIZE_PX)
    val scaledHeight = (height * scaledWidth / width.toFloat()).toInt().coerceAtLeast(4)
    val small = Bitmap.createScaledBitmap(softwareBitmap, scaledWidth, scaledHeight, true)

    val pixels = IntArray(scaledWidth * scaledHeight)
    small.getPixels(pixels, 0, scaledWidth, 0, 0, scaledWidth, scaledHeight)

    repeat(passes) {
        boxBlurPass(pixels, scaledWidth, scaledHeight, radius, horizontal = true)
        boxBlurPass(pixels, scaledWidth, scaledHeight, radius, horizontal = false)
    }

    val output = Bitmap.createBitmap(pixels, scaledWidth, scaledHeight, Bitmap.Config.ARGB_8888)
    return output.asImageBitmap()
}

private fun boxBlurPass(
    pixels: IntArray,
    width: Int,
    height: Int,
    radius: Int,
    horizontal: Boolean
) {
    val lines = if (horizontal) height else width
    val length = if (horizontal) width else height
    val line = IntArray(length)
    val window = 2 * radius + 1

    for (lineIdx in 0 until lines) {
        val baseOffset = if (horizontal) lineIdx * width else lineIdx
        val step = if (horizontal) 1 else width

        var rSum = 0
        var gSum = 0
        var bSum = 0
        var aSum = 0

        for (offset in -radius..radius) {
            val clamped = offset.coerceIn(0, length - 1)
            val pixel = pixels[baseOffset + clamped * step]
            aSum += (pixel ushr 24) and 0xFF
            rSum += (pixel ushr 16) and 0xFF
            gSum += (pixel ushr 8) and 0xFF
            bSum += pixel and 0xFF
        }

        for (i in 0 until length) {
            val a = (aSum / window).coerceIn(0, 255)
            val r = (rSum / window).coerceIn(0, 255)
            val g = (gSum / window).coerceIn(0, 255)
            val b = (bSum / window).coerceIn(0, 255)
            line[i] = (a shl 24) or (r shl 16) or (g shl 8) or b

            val outIdx = (i - radius).coerceIn(0, length - 1)
            val inIdx = (i + radius + 1).coerceIn(0, length - 1)
            val outPixel = pixels[baseOffset + outIdx * step]
            val inPixel = pixels[baseOffset + inIdx * step]

            aSum += ((inPixel ushr 24) and 0xFF) - ((outPixel ushr 24) and 0xFF)
            rSum += ((inPixel ushr 16) and 0xFF) - ((outPixel ushr 16) and 0xFF)
            gSum += ((inPixel ushr 8) and 0xFF) - ((outPixel ushr 8) and 0xFF)
            bSum += (inPixel and 0xFF) - (outPixel and 0xFF)
        }

        for (i in 0 until length) {
            pixels[baseOffset + i * step] = line[i]
        }
    }
}
