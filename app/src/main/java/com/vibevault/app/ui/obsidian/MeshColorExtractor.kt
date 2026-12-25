package com.vibevault.app.ui.obsidian

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RuntimeShader
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.toArgb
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
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private val paletteCache = object : LruCache<String, Array<Color>>(128) {}

val MONO_MESH = arrayOf(
    Color(0xFF2E2E36), Color(0xFF50505A), Color(0xFF1E1E24), Color(0xFF121216)
)

fun extractAccurateMeshColors(bitmap: Bitmap): Array<Color> {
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

private const val FLUID_SHADER = """
    uniform float2 resolution;
    uniform float time;
    layout(color) uniform half4 color1;
    layout(color) uniform half4 color2;
    layout(color) uniform half4 color3;
    layout(color) uniform half4 color4;

    half4 main(float2 fragCoord) {
        float2 uv = fragCoord / resolution.xy;
        float2 p = uv * 2.0 - 1.0;

        p.x += sin(time * 0.3 + p.y * 2.0) * 0.4;
        p.y += cos(time * 0.4 + p.x * 2.5) * 0.4;
        p.x += cos(time * 0.2 + p.y * 1.5) * 0.2;

        float d1 = length(p - float2(-0.8 + sin(time*0.5)*0.3, -0.8 + cos(time*0.4)*0.3));
        float d2 = length(p - float2(0.8 + cos(time*0.6)*0.3, -0.8 + sin(time*0.5)*0.3));
        float d3 = length(p - float2(-0.8 + cos(time*0.7)*0.3, 0.8 + sin(time*0.6)*0.3));
        float d4 = length(p - float2(0.8 + sin(time*0.4)*0.3, 0.8 + cos(time*0.7)*0.3));

        float w1 = 1.0 / pow(d1 + 0.1, 2.0);
        float w2 = 1.0 / pow(d2 + 0.1, 2.0);
        float w3 = 1.0 / pow(d3 + 0.1, 2.0);
        float w4 = 1.0 / pow(d4 + 0.1, 2.0);

        float sum = w1 + w2 + w3 + w4;
        return (color1 * w1 + color2 * w2 + color3 * w3 + color4 * w4) / sum;
    }
"""

@Composable
fun ObsidianMeshBackground(
    colors: Array<Color>,
    isPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    val c1 by animateColorAsState(colors.getOrElse(0) { MONO_MESH[0] }, tween(800), label = "mesh1")
    val c2 by animateColorAsState(colors.getOrElse(1) { MONO_MESH[1] }, tween(800), label = "mesh2")
    val c3 by animateColorAsState(colors.getOrElse(2) { MONO_MESH[2] }, tween(800), label = "mesh3")
    val c4 by animateColorAsState(colors.getOrElse(3) { MONO_MESH[3] }, tween(800), label = "mesh4")

    val timeState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var lastFrameMs = -1L
        while (true) {
            withInfiniteAnimationFrameMillis { frameMs ->
                if (lastFrameMs < 0L) lastFrameMs = frameMs
                val elapsed = frameMs - lastFrameMs
                if (elapsed >= 32L) {
                    timeState.floatValue += elapsed.coerceAtMost(100L) / 1000f
                    lastFrameMs = frameMs
                }
            }
        }
    }

    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(FLUID_SHADER) }.getOrNull()
        } else null
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val t = timeState.floatValue
        if (shader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shader.setFloatUniform("resolution", size.width, size.height)
            shader.setFloatUniform("time", t)
            shader.setColorUniform("color1", c1.toArgb())
            shader.setColorUniform("color2", c2.toArgb())
            shader.setColorUniform("color3", c3.toArgb())
            shader.setColorUniform("color4", c4.toArgb())
            drawRect(brush = ShaderBrush(shader))
        } else {
            drawRect(color = Color(0xFF0A0A0E))
            val radius = size.maxDimension * 0.78f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(c1.copy(alpha = 0.72f), Color.Transparent),
                    center = Offset(size.width * (0.28f + 0.14f * sin(t * 0.35f)), size.height * (0.25f + 0.12f * cos(t * 0.28f))),
                    radius = radius
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(c2.copy(alpha = 0.65f), Color.Transparent),
                    center = Offset(size.width * (0.76f + 0.12f * cos(t * 0.42f)), size.height * (0.34f + 0.14f * sin(t * 0.31f))),
                    radius = radius
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(c3.copy(alpha = 0.68f), Color.Transparent),
                    center = Offset(size.width * (0.32f + 0.13f * cos(t * 0.30f)), size.height * (0.78f + 0.11f * sin(t * 0.38f))),
                    radius = radius
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(c4.copy(alpha = 0.62f), Color.Transparent),
                    center = Offset(size.width * (0.75f + 0.10f * sin(t * 0.27f)), size.height * (0.80f + 0.12f * cos(t * 0.34f))),
                    radius = radius
                )
            )
        }
        drawRect(color = Color.Black.copy(alpha = 0.24f))
    }
}
