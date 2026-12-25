package com.vibevault.app.ui.components

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibevault.app.ui.obsidian.BlurMaskFilterCache
import com.vibevault.app.ui.obsidian.ObsidianDisplayFontFamily
import java.util.Locale

@Composable
fun ObsidianSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    activeColor: Color = Color.White,
    inactiveColor: Color = Color.White.copy(alpha = 0.2f),
    thumbColor: Color = Color.White,
    transitionWindow: ClosedFloatingPointRange<Float>? = null,
    enabled: Boolean = true,
    onScrubbingChange: ((isDragging: Boolean, progress: Float) -> Unit)? = null,
) {
    var isDragging by remember { mutableStateOf(false) }
    var dragProgress by remember { mutableFloatStateOf(value.coerceIn(0f, 1f)) }
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnScrubbingChange by rememberUpdatedState(onScrubbingChange)
    val haptic = LocalHapticFeedback.current

    val currentProgress = (if (isDragging) dragProgress else value).coerceIn(0f, 1f)

    // Spring animations matching Obsidian's fluid feel
    val trackHeight by animateFloatAsState(
        targetValue = if (isDragging) 8f else 3.5f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "obsidian_trackHeight"
    )

    val thumbRadius by animateFloatAsState(
        targetValue = if (isDragging) 9f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "obsidian_thumbRadius"
    )

    val blurRadius by animateFloatAsState(
        targetValue = if (isDragging) 24f else 12f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "obsidian_blurRadius"
    )

    val glowAlpha by animateFloatAsState(
        targetValue = if (isDragging) 0.8f else 0.4f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "obsidian_glowAlpha"
    )

    val glowPaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            strokeCap = android.graphics.Paint.Cap.ROUND
            style = android.graphics.Paint.Style.STROKE
        }
    }

    Canvas(
        modifier = modifier
            .height(48.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    val newProgress = (offset.x / size.width).coerceIn(0f, 1f)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentOnValueChange(newProgress)
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        dragProgress = (offset.x / size.width).coerceIn(0f, 1f)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnScrubbingChange?.invoke(true, dragProgress)
                    },
                    onDrag = { change, _ ->
                        dragProgress = (change.position.x / size.width).coerceIn(0f, 1f)
                        currentOnScrubbingChange?.invoke(true, dragProgress)
                    },
                    onDragEnd = {
                        isDragging = false
                        currentOnScrubbingChange?.invoke(false, dragProgress)
                        currentOnValueChange(dragProgress)
                    },
                    onDragCancel = {
                        isDragging = false
                        currentOnScrubbingChange?.invoke(false, dragProgress)
                        currentOnValueChange(dragProgress)
                    }
                )
            }
    ) {
        val width = size.width
        val height = size.height
        val centerY = height / 2f
        val trackHeightPx = trackHeight.dp.toPx()

        val maxTrackPadding = 12f.dp.toPx() / 2f
        val startX = maxTrackPadding
        val endX = width - maxTrackPadding
        val trackWidth = (endX - startX).coerceAtLeast(1f)
        val activeX = startX + (trackWidth * currentProgress)

        // 1. Inactive Track
        drawLine(
            color = inactiveColor,
            start = Offset(startX, centerY),
            end = Offset(endX, centerY),
            strokeWidth = trackHeightPx,
            cap = StrokeCap.Round
        )

        // 1b. Optional Transition Window Cue
        transitionWindow?.let { window ->
            val winStartX = startX + (trackWidth * window.start.coerceIn(0f, 1f))
            val winEndX = startX + (trackWidth * window.endInclusive.coerceIn(0f, 1f))
            if (winEndX > winStartX) {
                val radius = CornerRadius(trackHeightPx / 2f)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.5f),
                    topLeft = Offset(winStartX, centerY - trackHeightPx / 2f),
                    size = Size(winEndX - winStartX, trackHeightPx),
                    cornerRadius = radius
                )
            }
        }

        if (activeX > startX) {
            // 2. Optical Blur Glow (3-pass SCREEN bloom)
            drawIntoCanvas { canvas ->
                val baseRadius = blurRadius.coerceAtLeast(1f)
                glowPaint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SCREEN)

                // Pass 1: Wide faint bloom
                glowPaint.strokeWidth = trackHeightPx * 3f
                glowPaint.color = activeColor.copy(alpha = glowAlpha * 0.2f).toArgb()
                glowPaint.maskFilter = BlurMaskFilterCache.get(baseRadius * 2.5f, BlurMaskFilter.Blur.NORMAL)
                canvas.nativeCanvas.drawLine(startX, centerY, activeX, centerY, glowPaint)

                // Pass 2: Medium bloom
                glowPaint.strokeWidth = trackHeightPx * 2f
                glowPaint.color = activeColor.copy(alpha = glowAlpha * 0.5f).toArgb()
                glowPaint.maskFilter = BlurMaskFilterCache.get(baseRadius, BlurMaskFilter.Blur.NORMAL)
                canvas.nativeCanvas.drawLine(startX, centerY, activeX, centerY, glowPaint)

                // Pass 3: Tight core bloom
                glowPaint.strokeWidth = trackHeightPx * 1.2f
                glowPaint.color = activeColor.copy(alpha = if (isDragging) 1f else glowAlpha * 0.9f).toArgb()
                glowPaint.maskFilter = BlurMaskFilterCache.get(baseRadius * 0.3f, BlurMaskFilter.Blur.NORMAL)
                canvas.nativeCanvas.drawLine(startX, centerY, activeX, centerY, glowPaint)

                glowPaint.xfermode = null
            }

            // 3. Solid Core Active Track
            drawLine(
                color = activeColor,
                start = Offset(startX, centerY),
                end = Offset(activeX, centerY),
                strokeWidth = trackHeightPx,
                cap = StrokeCap.Round
            )
        }

        // 4. Expanding Thumb on Drag
        if (thumbRadius > 0f) {
            val thumbRadiusPx = thumbRadius.dp.toPx()
            drawIntoCanvas { canvas ->
                glowPaint.style = android.graphics.Paint.Style.FILL
                glowPaint.color = Color.Black.copy(alpha = 0.4f).toArgb()
                glowPaint.maskFilter = BlurMaskFilterCache.get(8f, BlurMaskFilter.Blur.NORMAL)
                canvas.nativeCanvas.drawCircle(
                    activeX,
                    centerY + (thumbRadiusPx * 0.3f),
                    thumbRadiusPx * 1.2f,
                    glowPaint
                )
                glowPaint.style = android.graphics.Paint.Style.STROKE
            }

            drawCircle(
                color = thumbColor,
                radius = thumbRadiusPx,
                center = Offset(activeX, centerY)
            )

            drawCircle(
                color = Color.Black.copy(alpha = 0.15f),
                radius = thumbRadiusPx * 0.25f,
                center = Offset(activeX, centerY)
            )
        }
    }
}

/**
 * Synchronized timeline bar with ObsidianSlider + crisp tabular time labels.
 */
@Composable
fun ObsidianSynchronizedTimeline(
    currentPositionMs: Long,
    durationMs: Long,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    activeColor: Color = Color.White,
    inactiveColor: Color = Color.White.copy(alpha = 0.18f),
    onScrubPreviewMs: ((isScrubbing: Boolean, previewMs: Long) -> Unit)? = null,
) {
    val safeDuration = durationMs.coerceAtLeast(1L)
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubProgress by remember { mutableFloatStateOf(0f) }

    val progress = if (isScrubbing) {
        scrubProgress
    } else {
        (currentPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    }
    val displayedMs = if (isScrubbing) {
        (scrubProgress * safeDuration).toLong()
    } else {
        currentPositionMs.coerceIn(0L, safeDuration)
    }
    val remainingMs = (safeDuration - displayedMs).coerceAtLeast(0L)

    Column(modifier = modifier.fillMaxWidth()) {
        ObsidianSlider(
            value = progress,
            onValueChange = { newProgress ->
                val targetMs = (newProgress * safeDuration).toLong().coerceIn(0L, safeDuration)
                onSeekTo(targetMs)
            },
            activeColor = activeColor,
            inactiveColor = inactiveColor,
            thumbColor = activeColor,
            enabled = enabled,
            onScrubbingChange = { dragging, p ->
                isScrubbing = dragging
                scrubProgress = p
                onScrubPreviewMs?.invoke(dragging, (p * safeDuration).toLong().coerceIn(0L, safeDuration))
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formatObsidianTime(displayedMs),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = ObsidianDisplayFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp,
                    fontFeatureSettings = "tnum"
                ),
                color = if (isScrubbing) Color.White.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.58f)
            )
            Text(
                text = "-${formatObsidianTime(remainingMs)}",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = ObsidianDisplayFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp,
                    fontFeatureSettings = "tnum"
                ),
                color = Color.White.copy(alpha = 0.58f)
            )
        }
    }
}

private fun formatObsidianTime(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}
