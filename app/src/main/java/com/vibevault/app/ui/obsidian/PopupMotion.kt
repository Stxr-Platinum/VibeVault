/**
 * Adapted from Obsidian-Music
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.ui.obsidian

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

// Time in ms paired with displacement.
private val widthIn = floatArrayOf(
    0f, 0f, 25f, 0f, 42f, 0.252f, 58f, 0.403f, 75f, 0.54f, 92f, 0.657f,
    125f, 0.825f, 158f, 0.925f, 192f, 0.975f, 225f, 1f, 275f, 1.029f, 350f, 1.012f,
    500f, 1f
)
private val heightIn = floatArrayOf(
    0f, 0f, 25f, -0.1f, 42f, 0.64f, 58f, 0.83f, 108f, 1.04f, 142f, 1.04f,
    225f, 0.98f, 300f, 0.97f, 500f, 1f
)
private val horizontal = floatArrayOf(
    0f, 0f, 25f, 0.22f, 42f, 0.265f, 58f, 0.205f, 108f, 0.06f, 192f, -0.015f,
    275f, -0.114f, 500f, -0.106f
)
private val vertical = floatArrayOf(
    0f, 0f, 25f, 0.15f, 58f, 0.212f, 125f, 0.31f, 192f, 0.167f, 275f, 0.038f,
    350f, -0.015f, 500f, 0f
)
private val widthOut = floatArrayOf(
    0f, 1f, 25f, 0.97f, 75f, 0.75f, 125f, 0.47f, 175f, 0.25f, 225f, 0.1f,
    275f, 0.01f, 340f, 0f
)
private val heightOut = floatArrayOf(
    0f, 1f, 50f, 0.93f, 125f, 0.68f, 200f, 0.22f, 275f, -0.08f, 340f, 0f
)

private fun curve(keys: FloatArray, ms: Float): Float {
    var i = 2
    while (i < keys.size && ms > keys[i]) i += 2
    if (i == keys.size) return keys.last()
    val span = keys[i] - keys[i - 2]
    val t = (ms - keys[i - 2]) / span
    val a = keys[i - 1]
    val b = keys[i + 1]
    val left = if (i == 2) 0f else (b - keys[i - 3]) / (keys[i] - keys[i - 4])
    val right = if (i + 2 == keys.size) 0f else (keys[i + 3] - a) / (keys[i + 2] - keys[i - 2])
    return a + (b - a) * t * t * (3 - 2 * t) + span * t * (1 - t) * ((1 - t) * left - t * right)
}

internal data class PopupFrame(
    val width: Float, val height: Float,
    val driftX: Float, val driftY: Float,
    val focus: Float, val icon: Float
)

internal fun popupDuration(opening: Boolean) = if (opening) 500 else 340

internal data class PopupMorphSample(val frame: PopupFrame, val triggerAlpha: Float)

private fun easedPhase(ms: Float, start: Float, end: Float): Float {
    val t = ((ms - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** The trigger only becomes visible once the popup has exactly its bounds. */
internal fun popupMorphSample(ms: Float, opening: Boolean, from: PopupMorphSample): PopupMorphSample {
    val current = popupFrame(ms, opening, from.frame)
    val inheritedAlpha = from.triggerAlpha * (1f - easedPhase(ms, 0f, 45f))
    if (opening) return PopupMorphSample(current, inheritedAlpha)

    // Keep the elastic undershoot, then land at the exact trigger bounds
    // before transferring the same glass silhouette to the real control.
    val settle = easedPhase(ms, 275f, 300f)
    val handoff = easedPhase(ms, 300f, popupDuration(false).toFloat())
    if (settle == 1f) return PopupMorphSample(closed, maxOf(inheritedAlpha, handoff))
    val shrink = 1f - settle
    return PopupMorphSample(
        frame = PopupFrame(
            current.width * shrink, current.height * shrink,
            current.driftX * shrink, current.driftY * shrink,
            current.focus * shrink, current.icon * shrink + settle,
        ),
        triggerAlpha = maxOf(inheritedAlpha, handoff),
    )
}

private val closed = PopupFrame(0f, 0f, 0f, 0f, 0f, 1f)
private val expanded = PopupFrame(1f, 1f, 0f, 0f, 1f, 0f)

internal fun popupFrame(
    ms: Float, opening: Boolean, from: PopupFrame = if (opening) closed else expanded
): PopupFrame {
    if (ms <= 0f) return from
    if (ms >= popupDuration(opening)) return if (opening) expanded else closed
    val start = if (opening) closed else expanded
    // Decay only the offset left by an interrupted transition.
    val carry = exp(-ms / if (opening) 18f else 40f)
    val w = curve(if (opening) widthIn else widthOut, ms).coerceAtLeast(0f)
    val h = curve(if (opening) heightIn else heightOut, ms)
    val focus = if (opening) (ms - 65) / 175 else 1 - ms / 130
    val icon = if (opening) 1 - ms / 45 else (ms - 220) / 100
    return PopupFrame(
        w + (from.width - start.width) * carry,
        h + (from.height - start.height) * carry,
        (if (opening) curve(horizontal, ms) + 0.106f * w else 0f) + from.driftX * carry,
        (if (opening) curve(vertical, ms) else 0.3f * sin(PI * ms / 340).toFloat()) + from.driftY * carry,
        (focus.coerceIn(0f, 1f) + (from.focus - start.focus) * carry).coerceIn(0f, 1f),
        (icon.coerceIn(0f, 1f) + (from.icon - start.icon) * carry).coerceIn(0f, 1f)
    )
}

/** Which corner or edge of the popup stays with the button it grows out of. */
enum class PopupAnchor { TOP_END, BOTTOM_CENTER }

/** Where the popup is on its way from the button ([source]) to its full size ([target]). */
internal fun popupBounds(source: Rect, target: Rect, frame: PopupFrame, anchor: PopupAnchor, rtl: Boolean): Rect {
    val w = lerp(source.width, target.width, frame.width).coerceAtLeast(source.width * 0.75f)
    val h = lerp(source.height, target.height, frame.height).coerceAtLeast(source.height * 0.75f)
    val clampedH = frame.height.coerceIn(0f, 1f)
    val topLeft = when (anchor) {
        PopupAnchor.TOP_END -> Offset(
            x = if (rtl) lerp(source.left, target.left, frame.width) + source.width * frame.driftX
            else lerp(source.right, target.right, frame.width) - w - source.width * frame.driftX,
            y = lerp(source.top, target.top, clampedH) + source.height * frame.driftY,
        )
        PopupAnchor.BOTTOM_CENTER -> {
            val side = if (source.center.x >= target.center.x) -1f else 1f
            Offset(
                x = lerp(source.center.x, target.center.x, frame.width) - w / 2f + side * source.width * frame.driftX * 0.5f,
                y = lerp(source.bottom, target.bottom, clampedH) - h - source.height * frame.driftY,
            )
        }
    }
    return Rect(topLeft, Size(w, h))
}
