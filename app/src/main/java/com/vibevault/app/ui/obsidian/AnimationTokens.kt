package com.vibevault.app.ui.obsidian

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * Motion tokens replicated from Obsidian's jelly-fluid motion language.
 */
object AnimationTokens {
    val JellySpring = spring<Float>(dampingRatio = 0.55f, stiffness = 300f)
    val JellySpringOffset = spring<IntOffset>(dampingRatio = 0.55f, stiffness = 300f)
    val JellySpringDp = spring<androidx.compose.ui.unit.Dp>(dampingRatio = 0.55f, stiffness = 300f)
    val JellySpringSize = spring<IntSize>(dampingRatio = 0.55f, stiffness = 300f)

    val SoftSpring = spring<Float>(dampingRatio = 0.75f, stiffness = 400f)
    val SnappySpring = spring<Float>(dampingRatio = 0.65f, stiffness = 600f)

    const val StandardDurationMs = 550
    const val FastDurationMs = 300
    const val ColorDurationMs = 400

    val StandardEasing = FastOutSlowInEasing

    fun <T> standardTween() = tween<T>(
        durationMillis = StandardDurationMs,
        easing = StandardEasing
    )

    fun <T> fastTween() = tween<T>(
        durationMillis = FastDurationMs,
        easing = StandardEasing
    )

    val TextBlurInRadiusStart = 16.dp
    val TextBlurInRadiusEnd = 0.dp
    const val TextScaleStart = 0.92f
    const val TextScaleEnd = 1f

    const val CardEntranceScaleStart = 0.85f
    const val CardEntranceScaleEnd = 1f
    val CardEntranceOffsetStart = 12.dp

    const val TapSquishScaleDown = 0.92f
    val CardCornerRadius = 26.dp
}
