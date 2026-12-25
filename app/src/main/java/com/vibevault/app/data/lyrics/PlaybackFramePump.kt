package com.vibevault.app.data.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.StateFlow

@Composable
fun rememberPlaybackPosition(
    currentPositionFlow: StateFlow<Long>,
    speed: Float,
    isPlaying: Boolean
): State<Long> {
    val anchorPos = remember { mutableLongStateOf(0L) }
    val anchorSpeed = remember { mutableFloatStateOf(1f) }
    val anchorPlaying = remember { mutableStateOf(false) }
    val frameTick = remember { mutableLongStateOf(0L) }

    val clock = remember { AnchorClock() }

    LaunchedEffect(currentPositionFlow) {
        currentPositionFlow.collect { raw ->
            val pos = raw.coerceAtLeast(0L)
            clock.reAnchor(pos, speed, isPlaying)
            anchorPos.longValue = pos
            anchorSpeed.floatValue = speed
            anchorPlaying.value = isPlaying
        }
    }

    LaunchedEffect(speed, isPlaying) {
        clock.reAnchor(clock.currentPosition(), speed, isPlaying)
        anchorPos.longValue = clock.anchoredPositionMs
        anchorSpeed.floatValue = speed
        anchorPlaying.value = isPlaying
    }

    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        while (true) {
            withFrameNanos { now -> frameTick.longValue = now }
        }
    }

    return remember {
        derivedStateOf {
            @Suppress("UNUSED_EXPRESSION")
            frameTick.longValue
            @Suppress("UNUSED_EXPRESSION")
            anchorPos.longValue
            @Suppress("UNUSED_EXPRESSION")
            anchorSpeed.floatValue
            @Suppress("UNUSED_EXPRESSION")
            anchorPlaying.value
            clock.positionAt(System.nanoTime())
        }
    }
}
