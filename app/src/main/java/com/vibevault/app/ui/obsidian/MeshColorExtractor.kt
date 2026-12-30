package com.vibevault.app.ui.obsidian

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.min

private val paletteCache = object : LruCache<String, Array<Color>>(128) {}

val MONO_MESH = arrayOf(
    Color(0xFF2E2E36), Color(0xFF50505A), Color(0xFF1E1E24), Color(0xFF121216)
)

private fun extractAccurateMeshColors(bitmap: Bitmap): Array<Color> {
    val palette = Palette.from(bitmap)
        .maximumColorCount(32)
        .clearFilters()
        .generate()

    val swatches = palette.swatches
    if (swatches.isEmpty()) return MONO_MESH

    val totalPopulation = swatches.sumOf { it.population.toLong() }.coerceAtLeast(1L)
    val weightedSaturation = swatches.sumOf { (it.hsl[1] * it.population).toDouble() } / totalPopulation
    val maxSaturation = swatches.maxOfOrNull { it.hsl[1] } ?: 0f

    val isMonochrome = weightedSaturation < 0.08 && maxSaturation < 0.14
    if (isMonochrome) {
        val sortedByL = swatches.sortedBy { it.hsl[2] }
        val minL = sortedByL.first().hsl[2]
        val maxL = sortedByL.last().hsl[2]

        fun findClosestSwatch(targetL: Float): Int {
            return sortedByL.minByOrNull { abs(it.hsl[2] - targetL) }?.rgb
                ?: ColorUtils.HSLToColor(floatArrayOf(0f, 0f, targetL))
        }

        val targetL1 = (maxL * 0.90f).coerceIn(0.55f, 0.82f)
        val targetL2 = (minL + (maxL - minL) * 0.60f).coerceIn(0.38f, 0.54f)
        val targetL3 = (minL + (maxL - minL) * 0.30f).coerceIn(0.20f, 0.35f)
        val targetL4 = (minL * 1.10f).coerceIn(0.08f, 0.18f)

        return arrayOf(
            Color(findClosestSwatch(targetL1)),
            Color(findClosestSwatch(targetL2)),
            Color(findClosestSwatch(targetL3)),
            Color(findClosestSwatch(targetL4))
        )
    }

    val sortedSwatches = swatches.sortedByDescending { swatch ->
        val sat = swatch.hsl[1]
        val light = swatch.hsl[2]
        val lightnessScore = when {
            light < 0.08f -> 0.15f
            light > 0.92f -> 0.20f
            light in 0.25f..0.75f -> 1.0f
            else -> 0.65f
        }
        swatch.population * (sat * sat + 0.15f) * lightnessScore
    }

    fun isDistinct(rgb1: Int, rgb2: Int): Boolean {
        val hsl1 = FloatArray(3).also { ColorUtils.colorToHSL(rgb1, it) }
        val hsl2 = FloatArray(3).also { ColorUtils.colorToHSL(rgb2, it) }
        val hueDiff = abs(hsl1[0] - hsl2[0]).let { min(it, 360f - it) }
        val lightDiff = abs(hsl1[2] - hsl2[2])
        return hueDiff >= 26f || (hueDiff >= 14f && lightDiff >= 0.22f) || lightDiff >= 0.32f
    }

    val chosenRgbs = mutableListOf<Int>()
    val heroRgb = palette.vibrantSwatch?.rgb
        ?: palette.dominantSwatch?.rgb
        ?: sortedSwatches.firstOrNull()?.rgb
        ?: 0xFF2B1B54.toInt()
    chosenRgbs.add(heroRgb)

    for (swatch in sortedSwatches) {
        if (chosenRgbs.all { isDistinct(it, swatch.rgb) }) {
            chosenRgbs.add(swatch.rgb)
            if (chosenRgbs.size == 4) break
        }
    }

    val baseHsl = FloatArray(3).also { ColorUtils.colorToHSL(heroRgb, it) }
    while (chosenRgbs.size < 4) {
        when (chosenRgbs.size) {
            1 -> {
                chosenRgbs.add(
                    ColorUtils.HSLToColor(
                        floatArrayOf(
                            baseHsl[0],
                            baseHsl[1].coerceAtLeast(0.40f),
                            (baseHsl[2] + 0.25f).coerceIn(0.45f, 0.75f)
                        )
                    )
                )
            }
            2 -> {
                val secondaryHsl = FloatArray(3).also { ColorUtils.colorToHSL(chosenRgbs[1], it) }
                chosenRgbs.add(
                    ColorUtils.HSLToColor(
                        floatArrayOf(
                            (secondaryHsl[0] + 18f) % 360f,
                            secondaryHsl[1].coerceIn(0.35f, 0.85f),
                            (secondaryHsl[2] * 0.75f).coerceIn(0.20f, 0.45f)
                        )
                    )
                )
            }
            3 -> {
                chosenRgbs.add(
                    ColorUtils.HSLToColor(
                        floatArrayOf(
                            baseHsl[0],
                            baseHsl[1].coerceIn(0.25f, 0.65f),
                            0.12f
                        )
                    )
                )
            }
        }
    }

    return Array(4) { Color(chosenRgbs[it]) }
}

suspend fun extractMeshColors(context: Context, artworkUri: String): Array<Color>? {
    paletteCache[artworkUri]?.let { return it }
    return withContext(Dispatchers.IO) {
        try {
            val request = ImageRequest.Builder(context)
                .data(artworkUri)
                .allowHardware(false)
                .size(300)
                .build()
            val result = context.imageLoader.execute(request)
            if (result is SuccessResult) {
                val bitmap = (result.drawable as? BitmapDrawable)?.bitmap
                    ?: result.drawable.toBitmap()
                val colors = extractAccurateMeshColors(bitmap)
                paletteCache.put(artworkUri, colors)
                colors
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}
