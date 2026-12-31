package com.vibevault.app.ui.components

import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import com.vibevault.app.constants.ReduceDynamicBlurKey
import com.vibevault.app.utils.rememberPreference
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeDefaults
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials

private val FADE_RUN = 32.dp
private const val PEAK = 0.75f
private const val SCRIM_PEAK = 0.42f
private const val SCRIM_STOPS = 12

/** How far a see-through page's content fades into the page: as much as the glass tint and the scrim do together elsewhere. */
private const val PAGE_FADE_PEAK = 0.66f

/** What the app draws behind every page, the size of the window. The theme's own background is transparent. */
val LocalPageBackground = staticCompositionLocalOf<GraphicsLayer?> { null }

private fun fadeOut(color: Color, peak: Float) = Brush.verticalGradient(
    colorStops = Array(SCRIM_STOPS) { i ->
        val t = i / (SCRIM_STOPS - 1f)
        t to color.copy(alpha = peak * (1f - EaseOutCubic.transform(t)))
    },
)

/**
 * The glass behind every top bar: full blur along the top edge, ramping to
 * nothing on the way down, smoothly blending with cards and content below.
 *
 * With a transparent [pageColor] the page is see-through, so the glass is laid over the real
 * [LocalPageBackground]: tinting it with the transparent colour would mean black, and blurring
 * see-through cards over themselves would darken them.
 */
@OptIn(ExperimentalHazeMaterialsApi::class, ExperimentalHazeApi::class)
@Composable
fun TopFadeBlur(
    hazeState: HazeState,
    pageColor: Color,
    modifier: Modifier = Modifier,
    scrimColor: Color,
) {
    val (reduceDynamicBlur) = rememberPreference(ReduceDynamicBlurKey, defaultValue = false)
    if (reduceDynamicBlur) return

    val height = topBarHeight() + FADE_RUN

    val seeThrough = pageColor.alpha == 0f
    val page = LocalPageBackground.current.takeIf { seeThrough }
    // Where blur is not supported there is no blurred copy to put back over the page background.
    val glass = !seeThrough || HazeDefaults.blurEnabled()
    val scrim = remember(scrimColor) { fadeOut(scrimColor, SCRIM_PEAK) }
    val pageFade = remember { fadeOut(Color.Black, PAGE_FADE_PEAK) }
    val style = if (seeThrough) HazeStyle(backgroundColor = pageColor, tints = emptyList(), blurRadius = 24.dp, noiseFactor = 0f)
    else HazeMaterials.ultraThin(pageColor)
    var origin by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .onGloballyPositioned { origin = it.positionInRoot() }
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                if (glass) drawPage(page, origin)
                drawContent()
                // Lets go of the content before the strip ends, so its end is no line across a card.
                if (glass) {
                    val top = size.height - FADE_RUN.toPx()
                    drawRect(
                        Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = top, endY = size.height),
                        blendMode = BlendMode.DstIn,
                    )
                }
            },
    ) {
        if (glass) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeEffect(
                        state = hazeState,
                        style = style,
                    ) {
                        canDrawArea = { true }
                        inputScale = HazeInputScale.Fixed(0.33f)
                        progressive = HazeProgressive.verticalGradient(
                            easing = EaseOutCubic,
                            startIntensity = PEAK,
                            endIntensity = 0f,
                        )
                        noiseFactor = 0f
                    },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (page == null) Modifier.background(scrim)
                    else Modifier
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawBehind {
                            drawPage(page, origin)
                            drawRect(pageFade, blendMode = BlendMode.DstIn)
                        }
                ),
        )
    }
}

/** The part of the window-sized [page] that lies behind a node at [origin]. */
private fun DrawScope.drawPage(page: GraphicsLayer?, origin: Offset) {
    if (page != null) clipRect { translate(-origin.x, -origin.y) { drawLayer(page) } }
}
