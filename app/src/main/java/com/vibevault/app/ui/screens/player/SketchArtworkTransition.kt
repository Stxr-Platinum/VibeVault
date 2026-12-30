// Adapted from Obsidian Music (https://github.com/Varun7009/Obsidian-Music), GPL-3.0.
package com.vibevault.app.ui.screens.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing

/**
 * Sketch Wave: a curved wave turns the old cover into a graphite drawing and wipes it away, then
 * draws the new cover and floods it with colour. Ported from Obsidian-Music.
 */
internal object SketchWave {
    const val DURATION_MS = 2900
    const val RAPID_DURATION_MS = 1750

    private const val TO_PENCIL_END = 680f
    private const val ERASE_END = 1220f
    private const val DRAW_END = 1980f
    private const val HOLD_END = 2160f

    enum class Stage { TO_PENCIL, ERASE, DRAW, COLOUR }

    fun stageAt(progress: Float): Stage {
        val ms = progress * DURATION_MS
        return when {
            ms < TO_PENCIL_END -> Stage.TO_PENCIL
            ms < ERASE_END -> Stage.ERASE
            ms < HOLD_END -> Stage.DRAW
            else -> Stage.COLOUR
        }
    }

    /** Linear progress inside the current stage; [Stage.DRAW] finishes early to hold the drawing. */
    fun stageProgress(progress: Float): Float {
        val ms = progress * DURATION_MS
        val (start, end) = when (stageAt(progress)) {
            Stage.TO_PENCIL -> 0f to TO_PENCIL_END
            Stage.ERASE -> TO_PENCIL_END to ERASE_END
            Stage.DRAW -> ERASE_END to DRAW_END
            Stage.COLOUR -> HOLD_END to DURATION_MS.toFloat()
        }
        return ((ms - start) / (end - start)).coerceIn(0f, 1f)
    }
}

private val SweepEase = CubicBezierEasing(0.28f, 0.0f, 0.18f, 1.0f)

private const val PENCIL_WAVE_AGSL = """
uniform shader uArt;
uniform float2 uSize;
uniform float uProgress;
uniform float uMode;
uniform float uDir;
uniform float uBand;
uniform float uGlow;

float lumOf(half3 c) {
    return dot(float3(c), float3(0.299, 0.587, 0.114));
}

half4 main(float2 fragCoord) {
    float u = clamp(fragCoord.x / max(uSize.x, 1.0), 0.0, 1.0);
    float v = clamp(fragCoord.y / max(uSize.y, 1.0), 0.0, 1.0);
    float axis = (uDir > 0.0) ? u : (1.0 - u);

    // Sculpted calligraphic diagonal + parabolic arc frontier with organic multi-harmonic ripples
    float band = max(uBand, 0.04);
    float vCentered = v - 0.5;
    float diag = vCentered * 0.16;
    float bow = (vCentered * vCentered) * 0.44;
    float silk = sin(v * 7.2 + uProgress * 6.0) * 0.030
               + sin(v * 17.0 - uProgress * 8.5) * 0.012
               + cos(axis * 9.0 + v * 11.0) * 0.012;
    float frontPos = clamp(axis + diag + bow + silk, 0.0, 1.24);
    float mWave = smoothstep(0.0, 1.0, (uProgress * (1.28 + band) - frontPos) / band);
    float zWave = clamp(sin(mWave * 3.14159265), 0.0, 1.0);

    // Optical refraction + subtle chromatic prism split ONLY along active wave crest (0 at m=0 & m=1)
    float refractAmt = (uMode < 2.5) ? (zWave * zWave) : 0.0;
    float2 refractDelta = float2(
        -uDir * refractAmt * 13.0,
        cos(v * 12.0 + uProgress * 6.0) * refractAmt * 5.5
    );
    float2 sampleCoord = fragCoord + refractDelta;

    half4 center = uArt.eval(sampleCoord);
    half4 rawCenter = uArt.eval(fragCoord);

    // Subtle RGB dispersion shimmer on the lens crest; blends cleanly to exact center when zWave==0
    float splitPx = refractAmt * 4.2;
    half rSplit = uArt.eval(sampleCoord + float2(uDir * splitPx, 0.0)).r;
    half bSplit = uArt.eval(sampleCoord - float2(uDir * splitPx, 0.0)).b;
    half4 lensCenter = half4(
        mix(center.r, rSplit, half(refractAmt * 0.65)),
        center.g,
        mix(center.b, bSplit, half(refractAmt * 0.65)),
        center.a
    );

    float l0 = lumOf(center.rgb);

    // Three-ring anisotropic sampling for ColorDodge graphite tone & multi-weight contours
    float r1 = 1.4;
    float r2 = 3.8;
    float r3 = 7.5;
    float d2 = 2.7;
    float d3 = 5.3;

    half3 cN1  = uArt.eval(sampleCoord + float2( 0.0, -r1)).rgb;
    half3 cS1  = uArt.eval(sampleCoord + float2( 0.0,  r1)).rgb;
    half3 cW1  = uArt.eval(sampleCoord + float2(-r1,  0.0)).rgb;
    half3 cE1  = uArt.eval(sampleCoord + float2( r1,  0.0)).rgb;

    half3 cNW2 = uArt.eval(sampleCoord + float2(-d2, -d2)).rgb;
    half3 cNE2 = uArt.eval(sampleCoord + float2( d2, -d2)).rgb;
    half3 cSW2 = uArt.eval(sampleCoord + float2(-d2,  d2)).rgb;
    half3 cSE2 = uArt.eval(sampleCoord + float2( d2,  d2)).rgb;

    half3 cN3  = uArt.eval(sampleCoord + float2( 0.0, -r3)).rgb;
    half3 cS3  = uArt.eval(sampleCoord + float2( 0.0,  r3)).rgb;
    half3 cW3  = uArt.eval(sampleCoord + float2(-r3,  0.0)).rgb;
    half3 cE3  = uArt.eval(sampleCoord + float2( r3,  0.0)).rgb;
    half3 cNW3 = uArt.eval(sampleCoord + float2(-d3, -d3)).rgb;
    half3 cNE3 = uArt.eval(sampleCoord + float2( d3, -d3)).rgb;
    half3 cSW3 = uArt.eval(sampleCoord + float2(-d3,  d3)).rgb;
    half3 cSE3 = uArt.eval(sampleCoord + float2( d3,  d3)).rgb;

    float blurWide = (
        l0 + lumOf(cN1) + lumOf(cS1) + lumOf(cW1) + lumOf(cE1) +
        lumOf(cNW2) + lumOf(cNE2) + lumOf(cSW2) + lumOf(cSE2) +
        lumOf(cN3) + lumOf(cS3) + lumOf(cW3) + lumOf(cE3) +
        lumOf(cNW3) + lumOf(cNE3) + lumOf(cSW3) + lumOf(cSE3)
    ) / 17.0;

    float dRaw = clamp(l0 / max(blurWide + 0.03, 0.03), 0.0, 1.25) * 0.96;
    float dodgeTone = clamp(dRaw * dRaw * (1.28 - 0.28 * dRaw), 0.0, 1.0);

    half3 gxFine = cE1 - cW1;
    half3 gyFine = cS1 - cN1;
    float edgeFine = max(
        length(float2(gxFine.r, gyFine.r)),
        max(length(float2(gxFine.g, gyFine.g)), length(float2(gxFine.b, gyFine.b)))
    );

    half3 gxBroad = (cNE2 + cSE2 - cNW2 - cSW2) * 0.7 + (cE3 - cW3) * 0.5;
    half3 gyBroad = (cSW2 + cSE2 - cNW2 - cNE2) * 0.7 + (cS3 - cN3) * 0.5;
    float edgeBroad = max(
        length(float2(gxBroad.r, gyBroad.r)),
        max(length(float2(gxBroad.g, gyBroad.g)), length(float2(gxBroad.b, gyBroad.b)))
    );

    float strokeWeight = clamp((edgeFine - 0.035) * 1.65 + (edgeBroad - 0.09) * 0.95, 0.0, 0.94);

    float shadowAmt = 1.0 - smoothstep(0.06, 0.54, l0);
    float deepShadow = 1.0 - smoothstep(0.02, 0.28, l0);
    float hatch1 = 0.5 + 0.5 * sin((fragCoord.x + fragCoord.y) * 0.88 + sin(fragCoord.x * 0.055) * 1.15);
    float hatch2 = 0.5 + 0.5 * sin((fragCoord.x - fragCoord.y) * 0.96 + cos(fragCoord.y * 0.055) * 1.15);

    float hatchStroke = shadowAmt * (1.0 - smoothstep(0.18, 0.68, hatch1)) * 0.28
                      + deepShadow * (1.0 - smoothstep(0.22, 0.72, hatch2)) * 0.25;

    float graphite = clamp(1.0 - dodgeTone * (1.0 - strokeWeight) + hatchStroke, 0.0, 0.95);
    float val = clamp(1.0 - graphite, 0.04, 0.98);
    float paperGrain = (sin(fragCoord.x * 1.37 + fragCoord.y * 0.91) * cos(fragCoord.x * 0.53 - fragCoord.y * 1.61)) * 0.020;
    half3 paperRgb = clamp(half3(0.958, 0.953, 0.934) + half3(half(paperGrain)), half3(0.0), half3(1.0));
    half3 leadRgb = half3(0.092, 0.102, 0.132);
    half4 pencilPx = half4(mix(leadRgb, paperRgb, half(val)) * center.a, center.a);

    // Stage 4: Directional-Radial Watercolor & Light Bloom -> Exact Vivid Music Image
    if (uMode > 2.5) {
        float p = clamp(uProgress, 0.0, 1.0);
        float originX = (uDir > 0.0) ? 0.20 : 0.80;
        float radDist = length(float2(u - originX, (v - 0.46) * 0.86));
        float skLum = clamp(dot(pencilPx.rgb, half3(0.299, 0.587, 0.114)), 0.0, 1.0);
        float micro = sin(u * 19.0 + cos(v * 17.0) * 1.5) * 0.026;

        // Pigment watercolor washes outward across midtones/shadows -> highlights
        float threshold = clamp(radDist * 0.55 + skLum * 0.24 + micro, 0.0, 0.86);
        float startP = threshold * (1.0 - p);
        float f = clamp(smoothstep(startP, startP + 0.28, p) * 0.74 + smoothstep(0.0, 1.0, p) * 0.26, 0.0, 1.0);

        float rim = sin(clamp(f, 0.0, 1.0) * 3.14159265);
        float bloomSheen = (rim * rim * rim) * 0.20 * (1.0 - smoothstep(0.84, 1.0, p));

        half4 mixed = mix(pencilPx, rawCenter, half(f));
        mixed.rgb = clamp(mixed.rgb + half3(1.0, 0.96, 0.90) * half(bloomSheen * rawCenter.a), half3(0.0), half3(rawCenter.a));
        return mixed;
    }

    half4 fromPx;
    half4 toPx;
    if (uMode < 0.5) {
        fromPx = lensCenter;
        toPx = pencilPx;
    } else if (uMode < 1.5) {
        fromPx = pencilPx;
        toPx = half4(0.0);
    } else {
        fromPx = half4(0.0);
        toPx = pencilPx;
    }

    half4 outPx = mix(fromPx, toPx, half(mWave));
    float alphaOut = outPx.a;

    // Dual-tint optical prism glow along the sculpted curved wave frontier
    float gCore = (zWave * zWave * zWave) * uGlow * smoothstep(0.03, 0.38, alphaOut);
    float gTrail = (zWave * zWave) * uGlow * 0.50 * smoothstep(0.03, 0.38, alphaOut);
    half3 prismGlow = half3(1.0, 0.98, 0.94) * half(gCore * alphaOut)
                    + half3(0.72, 0.90, 1.0) * half(gTrail * alphaOut * 0.45);
    outPx.rgb = clamp(outPx.rgb + prismGlow, half3(0.0), half3(alphaOut));
    return outPx;
}
"""

/** Draws one sketch transition. The ink bitmaps are only used below API 33. */
internal class SketchRenderer(
    private val outgoing: Bitmap,
    private val incoming: Bitmap,
    outgoingInk: Bitmap?,
    incomingInk: Bitmap?,
) {
    private val outgoingShader = artworkShader(outgoing)
    private val incomingShader = artworkShader(incoming)
    private val outgoingSketch = outgoingInk ?: outgoing
    private val incomingSketch = incomingInk ?: incoming
    private val outgoingSketchShader = artworkShader(outgoingSketch)
    private val incomingSketchShader = artworkShader(incomingSketch)
    private val matrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val maskPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }

    // A driver that rejects the shader falls back to the bitmap version instead of crashing.
    private val pencilShader: Shader? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(PENCIL_WAVE_AGSL) }.getOrNull()
        } else {
            null
        }

    fun draw(canvas: Canvas, width: Float, height: Float, progress: Float, direction: Int) {
        val stage = SketchWave.stageAt(progress)
        val linear = SketchWave.stageProgress(progress)
        val p = if (stage == SketchWave.Stage.COLOUR) FastOutSlowInEasing.transform(linear) else SweepEase.transform(linear)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && pencilShader is RuntimeShader) {
            drawPencilWave(canvas, pencilShader, width, height, stage, p, direction)
        } else {
            drawInkWave(canvas, width, height, stage, p, direction)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun drawPencilWave(
        canvas: Canvas,
        shader: RuntimeShader,
        width: Float,
        height: Float,
        stage: SketchWave.Stage,
        p: Float,
        direction: Int,
    ) {
        val leaving = stage == SketchWave.Stage.TO_PENCIL || stage == SketchWave.Stage.ERASE
        // Zoom never drops below 1, which would smear the clamped border pixels.
        val scale: Float
        val shift: Float
        val glow: Float
        when (stage) {
            SketchWave.Stage.TO_PENCIL -> { scale = 1f + 0.032f * p; shift = -0.012f * p; glow = 0.26f }
            SketchWave.Stage.ERASE -> { scale = 1.032f; shift = -0.012f; glow = 0.22f }
            SketchWave.Stage.DRAW -> { scale = 1.03f - 0.02f * p; shift = 0.01f * (1f - p); glow = 0.28f }
            SketchWave.Stage.COLOUR -> { scale = 1.01f - 0.01f * p; shift = 0f; glow = 0f }
        }
        val art = if (leaving) outgoingShader else incomingShader
        matrix.cropTo(if (leaving) outgoing else incoming, width, height, scale, direction * width * shift)
        art.setLocalMatrix(matrix)
        shader.setInputShader("uArt", art)
        shader.setFloatUniform("uSize", width, height)
        shader.setFloatUniform("uProgress", p)
        shader.setFloatUniform("uMode", stage.ordinal.toFloat())
        shader.setFloatUniform("uDir", if (stage == SketchWave.Stage.ERASE) -direction.toFloat() else direction.toFloat())
        shader.setFloatUniform("uBand", 0.22f)
        shader.setFloatUniform("uGlow", glow)
        paint.shader = shader
        canvas.drawRect(0f, 0f, width, height, paint)
    }

    private fun drawInkWave(canvas: Canvas, width: Float, height: Float, stage: SketchWave.Stage, p: Float, direction: Int) {
        when (stage) {
            SketchWave.Stage.TO_PENCIL -> {
                drawCover(canvas, outgoing, outgoingShader, width, height)
                drawWiped(canvas, outgoingSketch, outgoingSketchShader, width, height, p, direction)
            }
            SketchWave.Stage.ERASE ->
                drawWiped(canvas, outgoingSketch, outgoingSketchShader, width, height, 1f - p, direction)
            SketchWave.Stage.DRAW ->
                drawWiped(canvas, incomingSketch, incomingSketchShader, width, height, p, direction)
            SketchWave.Stage.COLOUR -> {
                drawCover(canvas, incomingSketch, incomingSketchShader, width, height)
                drawCover(canvas, incoming, incomingShader, width, height, alpha = p)
            }
        }
    }

    private fun drawCover(canvas: Canvas, bitmap: Bitmap, shader: Shader, width: Float, height: Float, alpha: Float = 1f) {
        matrix.cropTo(bitmap, width, height)
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        paint.alpha = (alpha * 255f).toInt()
        canvas.drawRect(0f, 0f, width, height, paint)
        paint.alpha = 255
    }

    private fun drawWiped(
        canvas: Canvas,
        bitmap: Bitmap,
        shader: Shader,
        width: Float,
        height: Float,
        visible: Float,
        direction: Int,
    ) {
        if (visible <= 0.005f) return
        val save = canvas.saveLayer(0f, 0f, width, height, null)
        drawCover(canvas, bitmap, shader, width, height)
        val feather = width * 0.14f
        val travelled = (width + feather) * visible
        val start = if (direction > 0) travelled - feather else width + feather - travelled
        maskPaint.shader = LinearGradient(
            start, 0f, start + feather * direction, 0f,
            0xFFFFFFFF.toInt(), 0x00FFFFFF,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, width, height, maskPaint)
        canvas.restoreToCount(save)
    }
}
