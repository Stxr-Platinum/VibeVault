package com.vibevault.app.ui.components

import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.palette.graphics.Palette
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import com.vibevault.app.R
import com.vibevault.app.constants.MiniPlayerBackgroundStyleKey
import com.vibevault.app.constants.PlayerBackgroundStyle
import com.vibevault.app.constants.SwipeSensitivityKey
import com.vibevault.app.data.listentogether.RoomRole
import com.vibevault.app.ui.immersive.Immersive
import com.vibevault.app.ui.immersive.shell.immersiveGlassSurface
import com.vibevault.app.ui.screens.player.rememberArtworkBlurBitmap
import com.vibevault.app.ui.theme.LocalSolidColorScheme
import com.vibevault.app.ui.theme.rememberReduceMotion
import com.vibevault.app.ui.viewmodel.PlayerViewModel
import com.vibevault.app.utils.rememberEnumPreference
import com.vibevault.app.utils.rememberPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/** Height of the mini player and of the folded navigation pill beside it. */
val MINI_PLAYER_HEIGHT = 56.dp

private val PillShape = RoundedCornerShape(MINI_PLAYER_HEIGHT / 2)
private val SnapBack = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow)

/**
 * MiniPlayer — the floating playback capsule above the bottom nav. Swipe sideways to change
 * track, up to open the player, down to stop.
 */
@Composable
fun MiniPlayer(
    playerViewModel: PlayerViewModel,
    onExpand: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentTrack by playerViewModel.currentTrack.collectAsStateWithLifecycle()
    val track = currentTrack ?: return
    val isPlaying by playerViewModel.isPlaying.collectAsStateWithLifecycle()
    // Position and duration are read only while drawing, so the ticks never recompose the capsule.
    val position = playerViewModel.currentPosition.collectAsStateWithLifecycle()
    val duration = playerViewModel.duration.collectAsStateWithLifecycle()
    val listenTogetherRole by playerViewModel.listenTogetherRole.collectAsStateWithLifecycle()
    val isListenTogetherGuest = listenTogetherRole == RoomRole.GUEST
    val isMuted by playerViewModel.isMuted.collectAsStateWithLifecycle()
    val (swipeSensitivity) = rememberPreference(SwipeSensitivityKey, 0.73f)
    val (backgroundStyle) = rememberEnumPreference(
        MiniPlayerBackgroundStyleKey,
        defaultValue = PlayerBackgroundStyle.GLOW_ANIMATED
    )

    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    val offsetY = remember { Animatable(0f) }
    val expand by rememberUpdatedState(newValue = { onExpand(track.id) })

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(MINI_PLAYER_HEIGHT)
            .pointerInput(swipeSensitivity) {
                // Sensitivity 0..1 maps to a distance of 500..150 px.
                val distanceThreshold = 500f - 350f * swipeSensitivity
                val velocityThreshold = 0.5f - 0.4f * swipeSensitivity
                var startTime = 0L
                var travelled = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        startTime = System.currentTimeMillis()
                        travelled = 0f
                    },
                    onDragCancel = { scope.launch { offsetX.animateTo(0f, SnapBack) } },
                    onHorizontalDrag = { _, dragAmount ->
                        travelled += abs(dragAmount)
                        scope.launch { offsetX.snapTo(offsetX.value + dragAmount) }
                    },
                    onDragEnd = {
                        val elapsed = System.currentTimeMillis() - startTime
                        val velocity = if (elapsed > 0) travelled / elapsed else 0f
                        val moved = offsetX.value
                        if (abs(moved) > distanceThreshold || (abs(moved) > 40f && velocity > velocityThreshold)) {
                            if (moved > 0) playerViewModel.skipPrevious() else playerViewModel.skipNext()
                        }
                        scope.launch { offsetX.animateTo(0f, SnapBack) }
                    }
                )
            }
            .pointerInput(Unit) {
                var travelled = 0f
                detectVerticalDragGestures(
                    onDragStart = { travelled = 0f },
                    onDragCancel = { scope.launch { offsetY.animateTo(0f, SnapBack) } },
                    onVerticalDrag = { _, dragAmount ->
                        travelled += dragAmount
                        // Upwards only a slight give; downwards it follows the finger.
                        scope.launch { offsetY.snapTo((offsetY.value + dragAmount).coerceAtLeast(-40f)) }
                    },
                    onDragEnd = {
                        when {
                            travelled < -40f -> expand()
                            travelled > 100f -> playerViewModel.stopPlayback()
                        }
                        scope.launch { offsetY.animateTo(0f, SnapBack) }
                    }
                )
            }
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(offsetX.value.roundToInt(), offsetY.value.roundToInt()) }
                .fillMaxSize()
                .immersiveGlassSurface(PillShape)
                .clip(PillShape)
                .clickable(onClickLabel = "Open player", role = Role.Button) { expand() }
        ) {
            MiniPlayerBackgroundLayer(
                style = backgroundStyle,
                artworkUrl = track.albumImageUrl,
                animate = isPlaying && !rememberReduceMotion()
            )
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 12.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AsyncImage(
                    model = track.albumImageUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.18f))
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        color = Immersive.Text,
                        fontSize = 15.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = track.artist,
                        color = Immersive.TextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isListenTogetherGuest) {
                    MiniPlayerButton(
                        painter = painterResource(if (isMuted) R.drawable.volume_off else R.drawable.volume_up),
                        contentDescription = if (isMuted) "Unmute" else "Mute",
                        onClick = playerViewModel::toggleMute
                    )
                } else {
                    MiniPlayerButton(
                        painter = rememberVectorPainter(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow),
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        onClick = playerViewModel::togglePlayPause
                    )
                    MiniPlayerButton(
                        painter = rememberVectorPainter(Icons.Rounded.SkipNext),
                        contentDescription = "Next",
                        onClick = playerViewModel::skipNext
                    )
                }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val total = duration.value
                        if (total <= 0L) return@drawBehind
                        val stroke = 2.dp.toPx()
                        // Inset by the corner radius: the capsule's straight bottom edge.
                        val inset = size.height / 2
                        val rail = Size(size.width - inset * 2, stroke)
                        val topLeft = Offset(inset, size.height - stroke)
                        val fraction = (position.value.toFloat() / total).coerceIn(0f, 1f)
                        drawRect(Color.White.copy(alpha = 0.16f), topLeft, rail)
                        drawRect(Color.White.copy(alpha = 0.9f), topLeft, rail.copy(width = rail.width * fraction))
                    }
            )
        }
    }
}

@Composable
private fun MiniPlayerButton(painter: Painter, contentDescription: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Icon(painter, contentDescription, tint = Immersive.Text, modifier = Modifier.size(32.dp))
    }
}

/** The player background style as a translucent tint, so the glass stays visible under it. */
@Composable
private fun BoxScope.MiniPlayerBackgroundLayer(style: PlayerBackgroundStyle, artworkUrl: String?, animate: Boolean) {
    when (style) {
        PlayerBackgroundStyle.DEFAULT -> Unit
        PlayerBackgroundStyle.GLOW_ANIMATED -> {
            val colors = rememberGlowColors(artworkUrl)
            if (colors.isEmpty()) return
            val seconds = rememberAnimationSeconds(animate)
            Box(
                Modifier
                    .matchParentSize()
                    .drawBehind {
                        val p = seconds() / 20f % 1f

                        fun colorAt(index: Int): Color {
                            val at = index + p * colors.size
                            val from = floor(at).toInt()
                            return lerp(colors[from % colors.size], colors[(from + 1) % colors.size], at - from)
                        }

                        fun oscillate(min: Float, max: Float, phase: Float): Float =
                            min + (max - min) * (sin(2.0 * PI * (p + phase)).toFloat() + 1f) * 0.5f

                        drawRect(
                            Brush.radialGradient(
                                colors = listOf(colorAt(0).copy(alpha = 0.55f), Color.Transparent),
                                center = Offset(size.width * oscillate(0f, 1f, 0f), size.height * oscillate(0f, 0.5f, 0.1f)),
                                radius = size.width * 1.2f
                            )
                        )
                        drawRect(
                            Brush.radialGradient(
                                colors = listOf(colorAt(1).copy(alpha = 0.45f), Color.Transparent),
                                center = Offset(size.width * oscillate(1f, 0f, 0.2f), size.height * oscillate(0.5f, 1f, 0.3f)),
                                radius = size.width
                            )
                        )
                    }
            )
        }
        PlayerBackgroundStyle.LIVE_MESH -> {
            val bitmap = rememberArtworkBlurBitmap(artworkUrl) ?: return
            val seconds = rememberAnimationSeconds(animate)
            val saturate = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.6f) }) }
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = saturate,
                alpha = 0.5f,
                modifier = Modifier
                    .fillMaxWidth()
                    // A square as wide as the capsule, so it still covers it while turning.
                    .wrapContentHeight(unbounded = true)
                    .aspectRatio(1f)
                    .graphicsLayer {
                        scaleX = 1.1f
                        scaleY = 1.1f
                        rotationZ = seconds() * 6f
                    }
            )
        }
    }
}

/** Seconds of animation so far; holds still (and requests no frames) while [running] is false. */
@Composable
private fun rememberAnimationSeconds(running: Boolean): () -> Float {
    var seconds by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                // Both cycles (20 s and 60 s) repeat every minute.
                seconds = (seconds + (now - last) / 1e9f) % 60f
                last = now
            }
        }
    }
    return remember { { seconds } }
}

@Composable
private fun rememberGlowColors(artworkUrl: String?): List<Color> {
    val context = LocalContext.current
    val fallback = LocalSolidColorScheme.current.surfaceContainer.toArgb()
    val colors by produceState(emptyList<Color>(), artworkUrl) {
        val url = artworkUrl ?: return@produceState
        val request = ImageRequest.Builder(context).data(url).size(100).allowHardware(false).build()
        val bitmap = (context.imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap ?: return@produceState
        value = withContext(Dispatchers.Default) {
            val palette = Palette.from(bitmap).maximumColorCount(8).resizeBitmapArea(100 * 100).generate()
            listOf(
                palette.getVibrantColor(fallback),
                palette.getLightVibrantColor(fallback),
                palette.getDarkVibrantColor(fallback),
                palette.getMutedColor(fallback),
                palette.getLightMutedColor(fallback),
                palette.getDarkMutedColor(fallback)
            ).distinct().map { Color(it) }
        }
    }
    return colors
}
