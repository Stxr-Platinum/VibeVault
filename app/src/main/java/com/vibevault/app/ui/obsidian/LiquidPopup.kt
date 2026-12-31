/**
 * Adapted from Obsidian-Music
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.ui.obsidian

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import com.vibevault.app.ui.components.FrostedContent
import com.vibevault.app.ui.theme.rememberReduceMotion
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint

/** A button a [LiquidPopup] grows out of and shrinks back into. Attach it with [liquidTrigger]. */
@Stable
class LiquidTrigger(val anchor: PopupAnchor) {
    internal var coordinates: LayoutCoordinates? = null
    internal var alpha by mutableFloatStateOf(1f)

    internal fun bounds(): Rect? = coordinates?.takeIf { it.isAttached }?.boundsOnRoot()?.takeUnless { it.isEmpty }
}

/** The popup is [mounted] from the first frame of opening to the last one of closing. */
@Stable
class LiquidPopupState(trigger: LiquidTrigger) {
    var trigger by mutableStateOf(trigger)
    var mounted by mutableStateOf(false)
        internal set
}

fun Modifier.liquidTrigger(trigger: LiquidTrigger): Modifier =
    onGloballyPositioned { trigger.coordinates = it }.graphicsLayer { alpha = trigger.alpha }

private fun LayoutCoordinates.boundsOnRoot() = Rect(positionInRoot(), size.toSize())

// Clips a panel that stands still, so its text is neither scaled nor measured again.
private class PanelClip(val rect: Rect, val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(RoundRect(rect, CornerRadius(radius)))
}

private val PopupCorner = 32.dp
private val ButtonFill = Color.White.copy(alpha = 0.22f)
private val PopupFill = Color(0xFF0F1117).copy(alpha = 0.44f)
private val PopupGlass = HazeStyle(
    backgroundColor = Color.Transparent,
    tints = listOf(HazeTint(Color.Transparent)),
    blurRadius = 60.dp,
    noiseFactor = 0.06f,
)

/**
 * Glass card in the middle of the screen that grows out of [state]'s button and flows back into it.
 * Put it over the content that [hazeState] is the backdrop source of. [modifier] sizes the card.
 */
@Composable
fun LiquidPopup(
    visible: Boolean,
    state: LiquidPopupState,
    name: String,
    hazeState: HazeState,
    onDismissRequest: () -> Unit,
    triggerIcon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    var frame by remember { mutableStateOf(popupFrame(0f, true)) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var panel by remember { mutableStateOf(Rect.Zero) }
    var closingPanel by remember { mutableStateOf(Rect.Zero) }
    var source by remember { mutableStateOf(Rect.Zero) }
    val trigger = state.trigger
    val reduceMotion = rememberReduceMotion()
    val close by rememberUpdatedState(onDismissRequest)

    BackHandler(enabled = visible) { close() }
    DisposableEffect(trigger) {
        onDispose {
            trigger.alpha = 1f
            state.mounted = false
        }
    }
    LaunchedEffect(visible, trigger) {
        if (!visible && !state.mounted) return@LaunchedEffect
        val from = PopupMorphSample(frame, if (state.mounted) trigger.alpha else 0f)
        closingPanel = if (visible) Rect.Zero else panel
        source = trigger.bounds() ?: Rect.Zero
        state.mounted = true
        val duration = popupDuration(visible)
        val show = { ms: Float ->
            val sample = popupMorphSample(ms, visible, from)
            frame = sample.frame
            trigger.alpha = sample.triggerAlpha
        }
        if (reduceMotion) {
            show(duration.toFloat())
        } else {
            animate(0f, duration.toFloat(), animationSpec = tween(duration, easing = LinearEasing)) { ms, _ -> show(ms) }
        }
        if (!visible) {
            panel = Rect.Zero
            closingPanel = Rect.Zero
            trigger.alpha = 1f
        }
        state.mounted = visible
    }

    if (!visible && !state.mounted) return

    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val landscape = LocalConfiguration.current.run { screenWidthDp > screenHeightDp }
    val iconShown by remember { derivedStateOf { frame.icon > 0f } }

    fun target() = if (closingPanel.isEmpty) panel else closingPanel
    fun start() = source.takeUnless { it.isEmpty } ?: Rect(target().center, with(density) { 24.dp.toPx() })
    fun bounds() = popupBounds(start(), target(), frame, trigger.anchor, rtl).translate(-origin)
    fun corner(rect: Rect) = minOf(rect.width / 2f, rect.height / 2f, with(density) { PopupCorner.toPx() })

    Box(
        Modifier
            .fillMaxSize()
            .zIndex(24f)
            .onGloballyPositioned { origin = it.positionInRoot() }
            .semantics {
                paneTitle = name
                dismiss {
                    close()
                    true
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = frame.width.coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = 0.45f))
                .then(if (visible) Modifier.pointerInput(Unit) { detectTapGestures { close() } } else Modifier),
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = if (target().isEmpty) 0f else 1f - trigger.alpha
                    if (alpha > 0f) {
                        val rect = bounds()
                        val open = frame.width.coerceIn(0f, 1f)
                        shape = PanelClip(rect, corner(rect))
                        clip = true
                        shadowElevation = 24.dp.toPx() * open * open
                    }
                }
                .optimizedHazeEffect(hazeState, PopupGlass)
                .drawWithContent {
                    if (target().isEmpty) {
                        drawContent()
                        return@drawWithContent
                    }
                    val open = frame.width.coerceIn(0f, 1f)
                    val rect = bounds()
                    val radius = CornerRadius(corner(rect))
                    drawRoundRect(lerp(ButtonFill, PopupFill, open), rect.topLeft, rect.size, radius)
                    drawContent()
                    val edge = lerp(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.16f), open)
                    drawRoundRect(
                        color = edge.copy(alpha = edge.alpha * (open / 0.15f).coerceAtMost(1f)),
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = radius,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
                .safeDrawingPadding(),
        ) {
            Box(
                Modifier
                    .onGloballyPositioned { panel = it.boundsOnRoot() }
                    .pointerInput(Unit) { detectTapGestures { } }
                    .graphicsLayer {
                        val focus = frame.focus
                        alpha = focus
                        val radius = 12.dp.toPx() * (1f - focus)
                        renderEffect = if (Build.VERSION.SDK_INT >= 31 && focus > 0f && radius > 0.01f) {
                            BlurEffect(radius, radius, TileMode.Decal)
                        } else {
                            null
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                FrostedContent {
                    Column(
                        Modifier
                            .widthIn(max = if (landscape) 520.dp else Dp.Infinity)
                            .then(modifier)
                            .padding(24.dp),
                        content = content,
                    )
                }
            }
        }
        if (iconShown && !source.isEmpty) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .zIndex(1f)
                    .graphicsLayer {
                        val center = if (target().isEmpty) source.center - origin else bounds().center
                        translationX = center.x - source.width / 2f
                        translationY = center.y - source.height / 2f
                        alpha = frame.icon * (1f - trigger.alpha)
                    }
                    .size(with(density) { source.width.toDp() }, with(density) { source.height.toDp() }),
            ) {
                triggerIcon()
            }
        }
    }
}
