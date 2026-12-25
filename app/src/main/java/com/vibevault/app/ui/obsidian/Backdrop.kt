package com.vibevault.app.ui.obsidian

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeDefaults
import dev.chrisbanes.haze.HazeEffectScope
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.WeakHashMap
import kotlin.math.roundToInt

internal fun nativeBackdrop(sdk: Int, hardware: Boolean, enabled: Boolean) =
    sdk >= 31 && hardware && enabled

internal fun previewSize(width: Int, height: Int, maxDimension: Int = 144): IntSize {
    if (width <= 0 || height <= 0) return IntSize.Zero
    val scale = minOf(1f, maxDimension.toFloat() / maxOf(width, height))
    return IntSize(
        (width * scale).roundToInt().coerceAtLeast(1),
        (height * scale).roundToInt().coerceAtLeast(1)
    )
}

@Composable
private fun nativeBackdrop() = nativeBackdrop(
    Build.VERSION.SDK_INT,
    LocalView.current.isHardwareAccelerated,
    HazeDefaults.blurEnabled()
)

private class Preview(val z: Float) {
    var origin by mutableStateOf(Offset.Unspecified)
    var dimensions by mutableStateOf(IntSize.Zero)
    var image by mutableStateOf<ImageBitmap?>(null)
}

private class Backdrop {
    val previews = mutableStateListOf<Preview>()
    var readers by mutableIntStateOf(0)
}

private val backdrops = WeakHashMap<HazeState, Backdrop>()

internal fun Modifier.backdropSource(
    state: HazeState,
    zIndex: Float = 0f,
    retainPreview: Boolean = false,
    previewRefreshMs: Long = 120L,
    previewAllowed: () -> Boolean = { true },
): Modifier = composed {
    val native = nativeBackdrop()
    val primary = if (native) this.hazeSource(state, zIndex = zIndex) else this
    if (native && !retainPreview) return@composed primary
    val backdrop = remember(state) { backdrops.getOrPut(state) { Backdrop() } }
    val preview = remember(state, zIndex) { Preview(zIndex) }
    val source = rememberGraphicsLayer()
    val small = rememberGraphicsLayer()
    val dirty = remember(preview) { Channel<Unit>(Channel.CONFLATED) }
    DisposableEffect(preview) {
        backdrop.previews.add(preview)
        backdrop.previews.sortBy { it.z }
        onDispose {
            backdrop.previews.remove(preview)
            dirty.close()
        }
    }
    LaunchedEffect(preview) {
        for (signal in dirty) {
            if (backdrop.readers == 0 || small.size == IntSize.Zero || !previewAllowed()) continue
            try {
                val pixels = small.toImageBitmap()
                preview.image = withContext(Dispatchers.Default) {
                    StackBlur.blur(pixels.asAndroidBitmap(), if (retainPreview) 2 else 3).asImageBitmap()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                if (!retainPreview) {
                    preview.image = null
                    break
                }
            }
            delay(120)
        }
    }
    val lastCapture = remember(preview) { longArrayOf(0L) }
    primary.onGloballyPositioned {
        preview.origin = it.positionOnScreen()
        preview.dimensions = it.size
    }.drawWithContent {
        val target = previewSize(
            size.width.roundToInt(),
            size.height.roundToInt(),
            maxDimension = if (retainPreview) 216 else 144,
        )
        val now = android.os.SystemClock.uptimeMillis()
        if (backdrop.readers == 0 || target == IntSize.Zero ||
            !previewAllowed() || (retainPreview && now - lastCapture[0] < previewRefreshMs)
        ) {
            drawContent()
        } else {
            lastCapture[0] = now
            source.record { this@drawWithContent.drawContent() }
            drawLayer(source)
            val sx = target.width / size.width
            val sy = target.height / size.height
            small.record(size = target) {
                scale(sx, sy, Offset.Zero) { drawLayer(source) }
            }
            dirty.trySend(Unit)
        }
    }
}

@OptIn(ExperimentalHazeApi::class)
internal fun Modifier.backdropEffect(
    state: HazeState,
    style: HazeStyle,
    block: (HazeEffectScope.() -> Unit)? = null,
): Modifier = composed {
    if (nativeBackdrop()) return@composed this.hazeEffect(state, style) {
        block?.invoke(this)
        fallbackTint = HazeTint(Color(0xE61A1C24))
    }
    val backdrop = remember(state) { backdrops.getOrPut(state) { Backdrop() } }
    DisposableEffect(backdrop) {
        backdrop.readers++
        onDispose { backdrop.readers-- }
    }
    var origin by remember { mutableStateOf(Offset.Unspecified) }
    onGloballyPositioned { origin = it.positionOnScreen() }
        .drawWithContent {
            clipRect {
                drawRect(Color(0xF01A1C24))
                if (origin.isSpecified) {
                    for (frame in backdrop.previews) {
                        val image = frame.image ?: continue
                        if (!frame.origin.isSpecified || frame.dimensions == IntSize.Zero) continue
                        drawImage(image, dstOffset = (frame.origin - origin).round(), dstSize = frame.dimensions)
                    }
                }
                drawRect(Color(0x700F1117))
            }
            drawContent()
        }
}

@OptIn(ExperimentalHazeApi::class)
fun Modifier.optimizedHazeEffect(
    state: HazeState,
    style: HazeStyle = HazeStyle.Unspecified,
    block: (HazeEffectScope.() -> Unit)? = null,
): Modifier {
    return backdropEffect(state, style) {
        inputScale = HazeInputScale.Fixed(0.33f)
        canDrawArea = { true }
        block?.invoke(this)
    }
}
