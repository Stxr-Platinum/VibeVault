// Adapted from Obsidian Music (https://github.com/Varun7009/Obsidian-Music), GPL-3.0.
package com.vibevault.app.ui.screens.player

import android.graphics.Matrix
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.vibevault.app.constants.PlayerBackgroundStyle
import com.vibevault.app.ui.obsidian.MONO_MESH
import com.vibevault.app.ui.obsidian.extractMeshColors
import com.vibevault.app.ui.theme.LocalSolidColorScheme
import com.vibevault.app.ui.theme.rememberReduceMotion
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

private const val FRAME_INTERVAL_NS = 32_000_000L
private const val PAUSED_SPEED = 0.1f
private val MeshColorEasing = CubicBezierEasing(0.35f, 0f, 0.25f, 1f)

/**
 * Everything behind the player's artwork and controls: the chosen style, the blurred cover of the
 * Apple Music artwork mode on top of it ([backdrop] is its opacity), and the dimming under lyrics.
 */
@Composable
internal fun PlayerBackground(
    style: PlayerBackgroundStyle,
    artworkUrl: String,
    isPlaying: Boolean,
    showLyrics: Boolean,
    backdrop: () -> Float,
) {
    val cover = rememberCoverBlend(rememberArtworkBlurBitmap(artworkUrl))
    Box(Modifier.fillMaxSize().background(Color(0xFF0A0A0A))) {
        when (style) {
            PlayerBackgroundStyle.DEFAULT -> {
                // The player's text and controls are always white, so a light theme is darkened.
                val surface = LocalSolidColorScheme.current.surfaceContainer
                val color = if (surface.luminance() > 0.1f) lerp(surface, Color.Black, 0.85f) else surface
                Box(Modifier.fillMaxSize().background(color))
            }
            PlayerBackgroundStyle.GLOW_ANIMATED -> GlowBackground(artworkUrl, isPlaying, backdrop)
            PlayerBackgroundStyle.LIVE_MESH -> LiveMeshBackground(cover, isPlaying, backdrop)
        }
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = backdrop().coerceIn(0f, 1f) }) {
            drawRect(Color(0xFF0A0A0A))
            cover.from?.let { drawCover(it, size.width, size.height) }
            cover.to?.let { drawCover(it, size.width, size.height, alpha = cover.blend) }
            drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.10f), Color.Black.copy(alpha = 0.45f))))
        }
        val lyricsDim = animateFloatAsState(if (showLyrics) 0.50f else 0f, tween(500), label = "lyricsDim")
        Canvas(Modifier.fillMaxSize()) { if (lyricsDim.value > 0f) drawRect(Color.Black, alpha = lyricsDim.value) }
    }
}

/** Exponential approach, so pausing glides to a slow drift and playing picks the speed up again. */
internal fun easeVelocity(current: Float, target: Float, deltaSeconds: Float): Float =
    target + (current - target) * exp(-3f * deltaSeconds)

/** Background time in seconds at about 30 fps. Compose stops the frame clock while the app is hidden. */
@Composable
private fun rememberBackgroundTime(isPlaying: Boolean): FloatState {
    val time = remember { mutableFloatStateOf(0f) }
    val reduceMotion = rememberReduceMotion()
    val playing by rememberUpdatedState(isPlaying)
    LaunchedEffect(reduceMotion) {
        if (reduceMotion) return@LaunchedEffect
        var speed = if (playing) 1f else PAUSED_SPEED
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                if (now - last >= FRAME_INTERVAL_NS) {
                    val delta = ((now - last) / 1_000_000_000f).coerceAtMost(0.1f)
                    speed = easeVelocity(speed, if (playing) 1f else PAUSED_SPEED, delta)
                    time.floatValue += delta * speed
                    last = now
                }
            }
        }
    }
    return time
}

/** The blurred covers of the previous and the current track, and how far their crossfade is. */
@Stable
private class CoverBlend {
    var from by mutableStateOf<ImageBitmap?>(null)
    var to by mutableStateOf<ImageBitmap?>(null)
    val animation = Animatable(1f)
    val blend: Float get() = animation.value
}

@Composable
private fun rememberCoverBlend(cover: ImageBitmap?): CoverBlend {
    val state = remember { CoverBlend() }
    LaunchedEffect(cover) {
        if (cover == null || cover === state.to) return@LaunchedEffect
        state.animation.snapTo(0f)
        state.from = state.to
        state.to = cover
        state.animation.animateTo(1f, tween(1000))
    }
    return state
}

private fun DrawScope.drawCover(
    image: ImageBitmap,
    width: Float,
    height: Float,
    alpha: Float = 1f,
    colorFilter: ColorFilter? = null,
) {
    val scale = max(width / image.width, height / image.height)
    val w = image.width * scale
    val h = image.height * scale
    drawImage(
        image = image,
        dstOffset = IntOffset(((size.width - w) / 2f).roundToInt(), ((size.height - h) / 2f).roundToInt()),
        dstSize = IntSize(w.roundToInt(), h.roundToInt()),
        alpha = alpha,
        colorFilter = colorFilter,
    )
}

@Composable
private fun GlowBackground(artworkUrl: String, isPlaying: Boolean, backdrop: () -> Float) {
    val context = LocalContext.current
    var target by remember { mutableStateOf(MONO_MESH) }
    LaunchedEffect(artworkUrl) {
        extractMeshColors(context, artworkUrl)?.let { target = it }
    }
    val colors = List(4) {
        animateColorAsState(target[it], tween(1400, easing = MeshColorEasing), label = "glowColor$it")
    }
    val time = rememberBackgroundTime(isPlaying)
    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(FLUID_GLOW_AGSL) }.getOrNull()
        } else {
            null
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        if (backdrop() >= 1f) return@Canvas
        val t = time.floatValue
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
            shader.setFloatUniform("resolution", size.width, size.height)
            shader.setFloatUniform("time", t)
            colors.forEachIndexed { i, color -> shader.setColorUniform("color${i + 1}", color.value.toArgb()) }
            drawRect(ShaderBrush(shader))
        } else {
            drawGlow(colors[0].value, 0.72f, 0.28f + 0.14f * sin(t * 0.35f), 0.25f + 0.12f * cos(t * 0.28f))
            drawGlow(colors[1].value, 0.65f, 0.76f + 0.12f * cos(t * 0.42f), 0.34f + 0.14f * sin(t * 0.31f))
            drawGlow(colors[2].value, 0.68f, 0.32f + 0.13f * cos(t * 0.30f), 0.78f + 0.11f * sin(t * 0.38f))
            drawGlow(colors[3].value, 0.62f, 0.75f + 0.10f * sin(t * 0.27f), 0.80f + 0.12f * cos(t * 0.34f))
        }
        drawRect(Color.Black, alpha = 0.24f)
    }
}

private fun DrawScope.drawGlow(color: Color, alpha: Float, x: Float, y: Float) {
    drawRect(
        Brush.radialGradient(
            colors = listOf(color.copy(alpha = alpha), Color.Transparent),
            center = Offset(size.width * x, size.height * y),
            radius = size.maxDimension * 0.78f,
        )
    )
}

@Composable
private fun LiveMeshBackground(cover: CoverBlend, isPlaying: Boolean, backdrop: () -> Float) {
    val time = rememberBackgroundTime(isPlaying)
    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(LIVE_MESH_AGSL) }.getOrNull()
        } else {
            null
        }
    }
    val from = cover.from
    val to = cover.to ?: return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
        remember(shader, from, to) {
            shader.setInputShader("texCur", meshTexture(from ?: to))
            shader.setInputShader("texNext", meshTexture(to))
            to
        }
        Canvas(Modifier.fillMaxSize()) {
            if (backdrop() >= 1f) return@Canvas
            shader.setFloatUniform("uResolution", size.width, size.height)
            shader.setFloatUniform("uTime", time.floatValue)
            shader.setFloatUniform("uBlend", cover.blend)
            drawRect(ShaderBrush(shader))
        }
    } else {
        val saturation = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.65f) }) }
        Canvas(Modifier.fillMaxSize()) {
            if (backdrop() >= 1f) return@Canvas
            // Large enough to cover the screen at every angle.
            val side = hypot(size.width, size.height)
            val t = time.floatValue
            rotate(-4.5f * t) {
                from?.let { drawCover(it, side, side, colorFilter = saturation) }
                drawCover(to, side, side, alpha = cover.blend, colorFilter = saturation)
            }
            rotate(9f * t) { drawCover(to, side, side, alpha = 0.55f * cover.blend, colorFilter = saturation) }
            drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.50f))))
        }
    }
}

/** The shader addresses its textures in a fixed [MESH_TEXTURE_SIZE] square. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun meshTexture(image: ImageBitmap) = artworkShader(image.asAndroidBitmap()).apply {
    setLocalMatrix(Matrix().apply { setScale(MESH_TEXTURE_SIZE / image.width, MESH_TEXTURE_SIZE / image.height) })
}

private const val MESH_TEXTURE_SIZE = 128f

/** Four drifting colour wells, identical to Obsidian-Music's animated glow. */
private const val FLUID_GLOW_AGSL = """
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

/** Obsidian-Music's fluid warp: simplex noise bends the blurred covers while they crossfade. */
private const val LIVE_MESH_AGSL = """
uniform float2 uResolution;
uniform float uTime;
uniform float uBlend;
uniform shader texCur;
uniform shader texNext;

const float BLUR_SIZE = 128.0;

float3 mod289v3(float3 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
float2 mod289v2(float2 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
float3 permute(float3 x) { return mod289v3(((x * 34.0) + 1.0) * x); }

float snoise(float2 v) {
    const float4 C = float4(0.211324865405187, 0.366025403784439,
                            -0.577350269189626, 0.024390243902439);
    float2 i  = floor(v + dot(v, C.yy));
    float2 x0 = v - i + dot(i, C.xx);
    float2 i1 = (x0.x > x0.y) ? float2(1.0, 0.0) : float2(0.0, 1.0);
    float4 x12 = x0.xyxy + C.xxzz;
    x12.xy -= i1;
    i = mod289v2(i);
    float3 p = permute(permute(i.y + float3(0.0, i1.y, 1.0)) + i.x + float3(0.0, i1.x, 1.0));
    float3 m = max(0.5 - float3(dot(x0, x0), dot(x12.xy, x12.xy), dot(x12.zw, x12.zw)), 0.0);
    m = m * m; m = m * m;
    float3 x = 2.0 * fract(p * C.www) - 1.0;
    float3 h = abs(x) - 0.5;
    float3 ox = floor(x + 0.5);
    float3 a0 = x - ox;
    m *= 1.79284291400159 - 0.85373472095314 * (a0 * a0 + h * h);
    float3 g;
    g.x = a0.x * x0.x + h.x * x0.y;
    g.y = a0.y * x12.x + h.y * x12.y;
    g.z = a0.z * x12.z + h.z * x12.w;
    return 130.0 * dot(m, g);
}

float hash(float3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.zyx + 31.32);
    return fract((p.x + p.y) * p.z);
}

half4 main(float2 fragCoord) {
    float2 vTexCoord = fragCoord / uResolution;

    float2 uv = clamp(vTexCoord, 0.0, 1.0);

    // DOMAIN_WARP pass
    float t = uTime * 0.05;
    float2 center = uv - 0.5;
    float centerWeight = 1.0 - smoothstep(0.0, 0.7, length(center));
    float n1 = snoise(uv * 0.35 + float2(t, t * 0.7));
    float n2 = snoise(uv * 0.35 + float2(-t * 0.8, t * 0.5) + float2(50.0, 50.0));
    float n3 = snoise(uv * 0.9 + float2(t * 1.2, -t) + float2(100.0, 0.0));
    float n4 = snoise(uv * 0.9 + float2(-t, t * 1.1) + float2(0.0, 100.0));
    float2 warp = float2(n1 * 0.65 + n3 * 0.35, n2 * 0.65 + n4 * 0.35) * centerWeight;
    float2 warpedUV = clamp(uv + warp, 0.0, 1.0);

    // BLEND pass, fused: sample both album textures at the warped coordinate.
    // GL texel centers are at (i+0.5)/N; eval coords map [0,1] -> [0,BLUR_SIZE].
    float2 texPos = warpedUV * BLUR_SIZE;
    half4 c1 = texCur.eval(texPos);
    half4 c2 = texNext.eval(texPos);
    half4 color = mix(c1, c2, half(uBlend));

    // Vignette, saturation, dithering
    float2 vc = vTexCoord - 0.5;
    float vignette = 1.0 - dot(vc, vc) * 0.3;
    color.rgb *= half(vignette);
    half gray = dot(color.rgb, half3(0.299, 0.587, 0.114));
    color.rgb = mix(half3(gray), color.rgb, half(1.5));
    float2 pixelPos = floor(vTexCoord * uResolution);
    float noise = hash(float3(pixelPos, floor(uTime * 60.0)));
    color.rgb += half3(half((noise - 0.5) * 0.008));
    color.rgb = clamp(color.rgb, half3(0.0), half3(1.0));

    // Strong saturation, then dimmed so white text stays readable; clamping in between is essential
    half cssGray = dot(color.rgb, half3(0.213, 0.715, 0.072));
    color.rgb = mix(half3(cssGray), color.rgb, half(2.5));
    color.rgb = clamp(color.rgb, half3(0.0), half3(1.0));
    color.rgb *= half(0.65);

    return color;
}
"""
