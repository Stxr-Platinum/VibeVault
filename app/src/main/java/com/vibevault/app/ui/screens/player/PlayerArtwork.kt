// Adapted from Obsidian Music (https://github.com/Varun7009/Obsidian-Music), GPL-3.0.
package com.vibevault.app.ui.screens.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
import com.vibevault.app.constants.TrackTransitionStyle
import com.vibevault.app.domain.model.Track
import com.vibevault.app.ui.theme.rememberReduceMotion
import com.vibevault.app.ui.utils.resize
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

private const val ARTWORK_PX = 1200
private const val PAUSED_SCALE = 0.86f

/** Height fraction to erased alpha: how the expanded cover melts into the backdrop. */
internal val ARTWORK_FADE_STOPS =
    listOf(0f to 0f, 0.50f to 0f, 0.68f to 0.10f, 0.80f to 0.40f, 0.90f to 0.75f, 1f to 1f)

private val ArtworkFadeBrush = Brush.verticalGradient(
    *ARTWORK_FADE_STOPS.map { (stop, erased) -> stop to Color.Black.copy(alpha = erased) }.toTypedArray()
)

/**
 * Whether the cover shows as the standard square or as the zoomed Apple Music artwork, and where.
 * The animated values are meant to be read during layout and drawing, never during composition.
 */
@Stable
internal class ArtworkZoom(
    private val expandedState: MutableState<Boolean>,
    private val restingState: MutableState<Boolean>,
    private val expansion: State<Float>,
    private val rest: State<Float>,
) {
    val expanded: Boolean get() = expandedState.value

    /** 0 is the square, 1 is the Apple Music artwork; the spring may overshoot. */
    val progress: Float get() = expansion.value

    /** 0 while playing, 1 once a pause has pulled the expanded artwork inwards. */
    val restProgress: Float get() = rest.value

    /** How much of the full-bleed look (bottom fade, no margin) applies right now. */
    val bleed: Float get() = (progress * (1f - restProgress)).coerceIn(0f, 1f)

    var container: LayoutCoordinates? = null
    var slot by mutableStateOf<Rect?>(null)
        private set
    var titleTop by mutableFloatStateOf(0f)
        private set

    fun onSlotPlaced(coordinates: LayoutCoordinates) {
        slot = boundsInContainer(coordinates)
    }

    fun onTitlePlaced(coordinates: LayoutCoordinates) {
        titleTop = boundsInContainer(coordinates)?.top ?: return
    }

    private fun boundsInContainer(coordinates: LayoutCoordinates): Rect? =
        container?.takeIf { it.isAttached }?.localBoundingBoxOf(coordinates, clipBounds = false)

    /** Opening always lands on the full size, even while paused; only a later pause shrinks it. */
    fun toggle() {
        restingState.value = false
        expandedState.value = !expanded
    }
}

@Composable
internal fun rememberArtworkZoom(isPlaying: Boolean): ArtworkZoom {
    val expanded = rememberSaveable { mutableStateOf(false) }
    val resting = rememberSaveable { mutableStateOf(false) }
    var hasPlayed by remember { mutableStateOf(false) }
    LaunchedEffect(isPlaying) {
        if (isPlaying) {
            hasPlayed = true
            resting.value = false
        } else if (hasPlayed) {
            // A track change reports a short pause that must not make the artwork flinch.
            delay(280)
            resting.value = expanded.value
        }
    }
    val spec = spring<Float>(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow)
    val expansion = animateFloatAsState(if (expanded.value) 1f else 0f, spec, label = "artworkExpansion")
    val rest = animateFloatAsState(if (resting.value) 1f else 0f, spec, label = "artworkRest")
    return remember { ArtworkZoom(expanded, resting, expansion, rest) }
}

/** Where the cover sits between the square [slot], the full-bleed top area and the paused card. */
internal fun artworkFrame(slot: Rect, containerWidth: Float, fullHeight: Float, progress: Float, rest: Float): Rect {
    val full = Rect(0f, 0f, containerWidth, max(fullHeight, containerWidth))
    val resting = Rect(slot.center, slot.width / 2f * PAUSED_SCALE)
    return lerp(slot, lerp(full, resting, rest), progress)
}

/**
 * The player's cover. It is drawn behind the controls and follows the slot they reserve for it, so
 * zooming never relayouts them.
 */
@Composable
internal fun PlayerArtwork(
    track: Track,
    zoom: ArtworkZoom,
    slotCornerRadius: Dp,
    transitionStyle: TrackTransitionStyle,
    animatedCover: Boolean,
    coverVisible: Boolean,
    directionFrom: (previousTrackId: String) -> Int,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberReduceMotion()
    var motionCover by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(track.id, animatedCover, reduceMotion) {
        motionCover = null
        if (animatedCover && !reduceMotion) {
            motionCover = MotionArtworkResolver.resolve(track)?.let { track.id to it }
        }
    }

    Box(modifier.fillMaxSize()) {
        TransitioningArtwork(
            track = track,
            style = transitionStyle,
            reduceMotion = reduceMotion,
            directionFrom = directionFrom,
            cornerRadius = { density ->
                lerp(slotCornerRadius.value, lerp(0f, 16f, zoom.restProgress), zoom.progress).coerceAtLeast(0f) * density
            },
            bottomFade = { zoom.bleed },
            modifier = Modifier.layout { measurable, constraints ->
                val slot = zoom.slot
                if (slot == null) {
                    layout(constraints.maxWidth, constraints.maxHeight) {}
                } else {
                    val frame = artworkFrame(
                        slot = slot,
                        containerWidth = constraints.maxWidth.toFloat(),
                        fullHeight = zoom.titleTop + 36.dp.toPx(),
                        progress = zoom.progress,
                        rest = zoom.restProgress,
                    )
                    val placeable = measurable.measure(
                        Constraints.fixed(frame.width.roundToInt().coerceAtLeast(0), frame.height.roundToInt().coerceAtLeast(0))
                    )
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        placeable.place(frame.left.roundToInt(), frame.top.roundToInt())
                    }
                }
            },
        ) { settledTrackId ->
            Crossfade(
                targetState = motionCover?.takeIf { it.first == settledTrackId }?.second,
                animationSpec = tween(220),
                label = "motionCover",
            ) { url ->
                if (url != null) MotionArtworkPlayer(url, playing = coverVisible, modifier = Modifier.fillMaxSize())
            }
        }
        // Keeps the white top bar readable over a bright cover.
        Box(
            Modifier
                .fillMaxWidth()
                .height(140.dp)
                .graphicsLayer { alpha = zoom.bleed }
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.40f), Color.Transparent)))
        )
    }
}

private class ArtworkSlot(val trackId: String, val key: ArtworkKey?, val bitmap: Bitmap?, val ink: Bitmap?)

@Stable
private class ArtworkTransition {
    var current by mutableStateOf<ArtworkSlot?>(null)

    /** The outgoing cover, only set while a Shatter or Sketch transition runs. */
    var previous by mutableStateOf<ArtworkSlot?>(null)
    var direction by mutableIntStateOf(1)
    var progress by mutableFloatStateOf(1f)
    var job: Job? = null
}

/**
 * A cover that changes in the chosen track transition [style]. [overlay] receives the shown track's
 * id, or null while a transition covers the artwork.
 */
@Composable
internal fun TransitioningArtwork(
    track: Track,
    style: TrackTransitionStyle,
    reduceMotion: Boolean,
    directionFrom: (previousTrackId: String) -> Int,
    cornerRadius: (density: Float) -> Float,
    modifier: Modifier = Modifier,
    bottomFade: () -> Float = { 0f },
    artworkPx: Int = ARTWORK_PX,
    overlay: @Composable (settledTrackId: String?) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { ArtworkTransition() }
    val latestDirectionFrom by rememberUpdatedState(directionFrom)
    // Android 8 and 9 silently ignore drawVertices on a hardware canvas.
    val activeStyle = when {
        style == TrackTransitionStyle.SHATTER && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> TrackTransitionStyle.CLASSIC
        else -> style
    }

    val artworkKey = ArtworkKey.parse(track.albumImageUrl)
    LaunchedEffect(track.id, artworkKey) {
        val bitmap = loadArtwork(context, track.albumImageUrl, artworkPx)
        val ink = if (activeStyle == TrackTransitionStyle.SKETCH && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            bitmap?.let { ArtworkContourExtractor.inkSketch(it) }
        } else {
            null
        }
        val outgoing = state.current
        val incoming = ArtworkSlot(track.id, artworkKey, bitmap, ink)
        if (outgoing?.trackId == track.id) {
            // Same song with better metadata: swap in place, unless the new cover failed to load.
            if (bitmap != null || outgoing.key != artworkKey) state.current = incoming
            return@LaunchedEffect
        }
        val interrupted = state.job?.isActive == true
        state.job?.cancel()
        state.previous = null
        if (outgoing != null) state.direction = latestDirectionFrom(outgoing.trackId)
        state.current = incoming
        if (activeStyle == TrackTransitionStyle.CLASSIC || reduceMotion || outgoing?.bitmap == null || bitmap == null) {
            return@LaunchedEffect
        }
        state.progress = 0f
        state.previous = outgoing
        val duration = when (activeStyle) {
            TrackTransitionStyle.SHATTER -> if (interrupted) ShatterWave.RAPID_DURATION_MS else ShatterWave.DURATION_MS
            else -> if (interrupted) SketchWave.RAPID_DURATION_MS else SketchWave.DURATION_MS
        }
        state.job = scope.launch {
            animate(0f, 1f, animationSpec = tween(duration, easing = LinearEasing)) { value, _ -> state.progress = value }
            state.previous = null
        }
    }

    val current = state.current
    val previous = state.previous
    val shattering = previous != null && activeStyle == TrackTransitionStyle.SHATTER

    Box(
        modifier
            .graphicsLayer {
                // Flying shards leave the card, so they fade themselves until they have landed.
                val loose = shattering && state.progress < ShatterWave.SETTLE_FRACTION
                clip = !loose
                shape = RoundedCornerShape(cornerRadius(density))
                compositingStrategy =
                    if (!loose && bottomFade() > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
            }
            .drawWithContent {
                drawContent()
                val loose = shattering && state.progress < ShatterWave.SETTLE_FRACTION
                val fade = bottomFade()
                if (!loose && fade > 0f) drawRect(ArtworkFadeBrush, alpha = fade, blendMode = BlendMode.DstOut)
            }
    ) {
        if (activeStyle == TrackTransitionStyle.CLASSIC && current != null) {
            AnimatedContent(
                targetState = current,
                contentKey = { it.trackId },
                transitionSpec = { classicArtworkTransition(state.direction) },
                label = "classicArtworkTransition",
            ) { ArtworkImage(it.bitmap) }
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val landed = shattering && state.progress >= ShatterWave.SETTLE_FRACTION
                        alpha = if (previous == null || landed) 1f else 0f
                    }
            ) { ArtworkImage(current?.bitmap) }
        }
        overlay(current?.trackId.takeIf { previous == null })

        val from = previous?.bitmap
        val to = current?.bitmap
        if (previous != null && current != null && from != null && to != null) {
            if (shattering) {
                val renderer = remember(from, to) { ShatterRenderer(from, to) }
                Canvas(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = ((1f - state.progress) / (1f - ShatterWave.SETTLE_FRACTION)).coerceIn(0f, 1f)
                        }
                ) {
                    drawIntoCanvas {
                        val loose = state.progress < ShatterWave.SETTLE_FRACTION
                        renderer.draw(
                            canvas = it.nativeCanvas,
                            width = size.width,
                            height = size.height,
                            progress = state.progress,
                            direction = state.direction,
                            cornerRadius = cornerRadius(density),
                            bottomFade = if (loose) bottomFade() else 0f,
                        )
                    }
                }
            } else {
                val renderer = remember(from, to) { SketchRenderer(from, to, previous.ink, current.ink) }
                Canvas(Modifier.fillMaxSize()) {
                    drawIntoCanvas {
                        renderer.draw(it.nativeCanvas, size.width, size.height, state.progress, state.direction)
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtworkImage(bitmap: Bitmap?) {
    if (bitmap != null) {
        Image(
            bitmap = remember(bitmap) { bitmap.asImageBitmap() },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.MusicNote, contentDescription = null, tint = Color.White.copy(alpha = 0.4f), modifier = Modifier.size(64.dp))
        }
    }
}

/** Software bitmap of the cover. Falls back to [url] itself, as not every video has a max-res thumbnail. */
private suspend fun loadArtwork(context: Context, url: String, px: Int): Bitmap? =
    listOf(url.resize(px, px), url).distinct().firstNotNullOfOrNull { candidate ->
        val request = ImageRequest.Builder(context)
            .data(candidate)
            .size(px)
            .scale(Scale.FILL)
            .precision(Precision.INEXACT)
            .allowHardware(false)
            .build()
        ((context.imageLoader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
    }

internal fun artworkShader(bitmap: Bitmap): BitmapShader =
    BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        // As an input of a RuntimeShader the paint's filter flag is ignored and sampling would be blocky.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) filterMode = BitmapShader.FILTER_MODE_LINEAR
    }

/** Makes [bitmap] cover [width] x [height], centred, with an extra [zoom] and horizontal [shiftX]. */
internal fun Matrix.cropTo(bitmap: Bitmap, width: Float, height: Float, zoom: Float = 1f, shiftX: Float = 0f) {
    val scale = max(width / bitmap.width, height / bitmap.height) * zoom
    setScale(scale, scale)
    postTranslate((width - bitmap.width * scale) / 2f + shiftX, (height - bitmap.height * scale) / 2f)
}
