package com.vibevault.app.ui.screens.lyrics

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vibevault.app.R
import com.vibevault.app.data.lyrics.LyricsProviderState
import com.vibevault.app.data.lyrics.ObsidianLyricLine
import com.vibevault.app.data.lyrics.ObsidianLyricsSource
import com.vibevault.app.data.lyrics.rememberPlaybackPosition
import com.vibevault.app.ui.components.LyricsProviderPill
import com.vibevault.app.ui.obsidian.ObsidianRoundedBoldFontFamily
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.sin

private const val INTRO_INSTRUMENTAL_THRESHOLD_MS = 2_200L
private const val GAP_INSTRUMENTAL_THRESHOLD_MS = 2_500L
private const val NEON_DRAG_STEP_PX = 70f
private const val NEON_AUTO_RESET_MS = 3_000L
private const val NEON_WINDOW_HALF_SPAN = 2

internal fun isNeonInstrumentalLine(text: String): Boolean {
    val t = text.trim()
    return t == ". . ." ||
        t == "..." ||
        t == "\u2026" ||
        t.equals("[Instrumental]", ignoreCase = true) ||
        t.equals("Instrumental", ignoreCase = true) ||
        t == "\u266A" ||
        t.isEmpty()
}

internal fun List<ObsidianLyricLine>.enrichNeonWithInstrumentals(): List<ObsidianLyricLine> {
    if (isEmpty()) return this
    val sorted = sortedBy { it.startTimeMs }
    val fixed = sorted.mapIndexed { idx, line ->
        if (line.endTimeMs > line.startTimeMs) {
            line
        } else {
            val nextStart = sorted.getOrNull(idx + 1)?.startTimeMs
            val inferredEnd = if (nextStart != null) {
                (nextStart - 350L).coerceIn(line.startTimeMs + 1_500L, line.startTimeMs + 10_000L)
            } else {
                line.startTimeMs + 4_000L
            }
            line.copy(endTimeMs = inferredEnd)
        }
    }

    val result = mutableListOf<ObsidianLyricLine>()
    val first = fixed.first()
    if (first.startTimeMs > INTRO_INSTRUMENTAL_THRESHOLD_MS && !isNeonInstrumentalLine(first.text)) {
        result += ObsidianLyricLine(
            startTimeMs = 0L,
            endTimeMs = first.startTimeMs,
            text = ". . ."
        )
    }

    for (i in fixed.indices) {
        val current = fixed[i]
        result += current
        if (i < fixed.size - 1) {
            val next = fixed[i + 1]
            val gap = next.startTimeMs - current.endTimeMs
            if (gap > GAP_INSTRUMENTAL_THRESHOLD_MS &&
                !isNeonInstrumentalLine(current.text) &&
                !isNeonInstrumentalLine(next.text)
            ) {
                result += ObsidianLyricLine(
                    startTimeMs = current.endTimeMs,
                    endTimeMs = next.startTimeMs,
                    text = ". . ."
                )
            }
        }
    }
    return result
}

private fun hasNeonComplexScript(text: String): Boolean {
    for (ch in text) {
        val code = ch.code
        if (code in 0x0590..0x08FF ||
            code in 0x0900..0x109F ||
            code in 0x1780..0x17FF
        ) {
            return true
        }
    }
    return false
}

/**
 * Authentic Obsidian Style (`NeonRainLyricsComponent`) extracted from ObsidianMusic v3.5.1:
 * heavily blurred artwork + vertical scrim + 5-line sliding window in SF Pro Rounded Bold
 * with bouncing instrumental dots, sinusoidal word lift + white glow, and rain-on-glass WebM overlay.
 */
@Composable
fun ObsidianNeonLyricsView(
    lyrics: List<ObsidianLyricLine>,
    currentPositionFlow: StateFlow<Long>,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    artworkUri: String?,
    lyricsBlur: Boolean = true,
    darkContrast: Boolean = false,
    currentSource: ObsidianLyricsSource? = null,
    displaySource: ObsidianLyricsSource? = null,
    isLoading: Boolean = false,
    lyricsProviderStates: Map<ObsidianLyricsSource, LyricsProviderState> = emptyMap(),
    onSelectLyricsProvider: (ObsidianLyricsSource) -> Unit = {},
    onRefreshLyricsProviders: (() -> Unit)? = null,
    showProviderPill: Boolean = true,
    hazeState: HazeState? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var isProviderMenuExpanded by remember { mutableStateOf(false) }

    val smoothPos by rememberPlaybackPosition(
        currentPositionFlow = currentPositionFlow,
        speed = 1f,
        isPlaying = isPlaying
    )

    val scrimColors = remember(darkContrast) {
        if (darkContrast) {
            listOf(
                Color.Black.copy(alpha = 0.30f),
                Color.Black.copy(alpha = 0.60f),
                Color.Black.copy(alpha = 0.60f),
                Color.Black.copy(alpha = 0.30f)
            )
        } else {
            listOf(
                Color.Black.copy(alpha = 0.20f),
                Color.Black.copy(alpha = 0.45f),
                Color.Black.copy(alpha = 0.45f),
                Color.Black.copy(alpha = 0.20f)
            )
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 1. Heavily blurred album artwork base
        if (!artworkUri.isNullOrBlank()) {
            val blurModifier = remember(artworkUri) {
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = 1.2f
                        scaleY = 1.2f
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            renderEffect = RenderEffect.createBlurEffect(
                                110f,
                                110f,
                                Shader.TileMode.CLAMP
                            ).asComposeRenderEffect()
                        }
                    }
            }
            AsyncImage(
                model = remember(artworkUri) {
                    ImageRequest.Builder(context)
                        .data(artworkUri)
                        .crossfade(400)
                        .build()
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = blurModifier
            )
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.55f))
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0A0B0F))
            )
        }

        // 2. Vertical dark scrim
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(scrimColors))
        )

        // 3. Center Obsidian Neon Window
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 72.dp),
            contentAlignment = Alignment.Center
        ) {
            ObsidianNeonLyricsWindow(
                lyrics = lyrics,
                smoothPos = smoothPos,
                isPlaying = isPlaying,
                isLoading = isLoading || lyricsProviderStates.values.any { it == LyricsProviderState.FETCHING },
                lyricsBlur = lyricsBlur,
                onSeek = onSeek,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 4. Rain-on-glass looping WebM Screen-blended overlay
        RainOnGlassOverlay(modifier = Modifier.fillMaxSize())

        // 5. Floating Bottom Provider Selector Pill
        if (showProviderPill) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
                    .zIndex(25f)
            ) {
                LyricsProviderPill(
                    currentSource = currentSource,
                    displaySource = displaySource,
                    states = lyricsProviderStates,
                    isExpanded = isProviderMenuExpanded,
                    isLoading = isLoading,
                    onExpandedChange = { isProviderMenuExpanded = it },
                    onSelectSource = onSelectLyricsProvider,
                    onRefreshAll = onRefreshLyricsProviders,
                    hazeState = hazeState
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun RainOnGlassOverlay(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val exoPlayer = remember(context) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(500, 1_500, 250, 500)
            .build()
        ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .build()
            .apply {
                val videoUri = "android.resource://${context.packageName}/${R.raw.rain_on_glass}".toUri()
                setMediaItem(MediaItem.fromUri(videoUri))
                repeatMode = Player.REPEAT_MODE_ALL
                volume = 0f
                videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setMaxVideoSize(1080, 1920)
                    .build()
                prepare()
                playWhenReady = true
            }
    }

    val rainPaint = remember {
        android.graphics.Paint().apply {
            colorFilter = android.graphics.ColorMatrixColorFilter(
                floatArrayOf(
                    1.4f, 0f, 0f, 0f, 0f,
                    0f, 1.4f, 0f, 0f, 0f,
                    0f, 0f, 1.4f, 0f, 0f,
                    0.6f, 0.6f, 0.6f, 0f, 0f
                )
            )
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SCREEN)
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> exoPlayer.play()
                Lifecycle.Event.ON_PAUSE -> exoPlayer.pause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            exoPlayer.release()
        }
    }

    Box(
        modifier = modifier.graphicsLayer {
            scaleX = 1.15f
            scaleY = 1.15f
        }
    ) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = false
                    setLayerPaint(rainPaint)
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    setOnTouchListener { _, _ -> false }
                    exoPlayer.setVideoTextureView(this)
                }
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun ObsidianNeonLyricsWindow(
    lyrics: List<ObsidianLyricLine>,
    smoothPos: Long,
    isPlaying: Boolean,
    isLoading: Boolean,
    lyricsBlur: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val enrichedLyrics = remember(lyrics) {
        lyrics.enrichNeonWithInstrumentals()
    }
    val mainLines = remember(enrichedLyrics) {
        enrichedLyrics.filter { !it.isBackground }
    }
    val backgroundLines = remember(enrichedLyrics) {
        enrichedLyrics.filter { it.isBackground }
    }

    val isNotFoundSingle = mainLines.size == 1 &&
        mainLines.first().text.equals("not found", ignoreCase = true)

    if (mainLines.isEmpty() && isLoading) {
        NeonSkeletonLoader(modifier = modifier)
        return
    }

    if (mainLines.isEmpty() || isNotFoundSingle) {
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            BouncingDotsIndicator(isActive = isPlaying)
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = if (isNotFoundSingle) "Instrumental" else "No lyrics found",
                style = TextStyle(
                    fontFamily = ObsidianRoundedBoldFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 28.sp,
                    lineHeight = 36.sp,
                    color = Color.White,
                    shadow = Shadow(Color.White.copy(alpha = 0.45f), Offset.Zero, 16f)
                ),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (isNotFoundSingle) "Enjoy the music" else "Try switching providers below",
                style = TextStyle(
                    fontFamily = ObsidianRoundedBoldFontFamily,
                    fontWeight = FontWeight.Normal,
                    fontSize = 16.sp,
                    color = Color.White.copy(alpha = 0.6f)
                ),
                textAlign = TextAlign.Center
            )
        }
        return
    }

    val rawActiveIdx = remember(mainLines, smoothPos) {
        mainLines.indexOfLast { it.startTimeMs <= smoothPos }.coerceAtLeast(0)
    }

    var userViewedIndex by remember(mainLines) { mutableStateOf<Int?>(null) }
    var dragAccum by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(userViewedIndex) {
        if (userViewedIndex != null) {
            delay(NEON_AUTO_RESET_MS)
            userViewedIndex = null
        }
    }

    val effectiveLineIndex = (userViewedIndex ?: rawActiveIdx).coerceIn(0, mainLines.lastIndex)
    val activeBgLine = remember(backgroundLines, smoothPos) {
        backgroundLines.lastOrNull {
            smoothPos in it.startTimeMs..it.endTimeMs.coerceAtLeast(it.startTimeMs + 1_500L)
        }
    }

    val draggableState = rememberDraggableState { delta ->
        dragAccum += delta
        if (kotlin.math.abs(dragAccum) >= NEON_DRAG_STEP_PX) {
            val step = if (dragAccum < 0f) 1 else -1
            dragAccum = 0f
            val base = userViewedIndex ?: rawActiveIdx
            userViewedIndex = (base + step).coerceIn(0, mainLines.lastIndex)
        }
    }

    Box(
        modifier = modifier.draggable(
            state = draggableState,
            orientation = Orientation.Vertical,
            onDragStopped = { dragAccum = 0f }
        ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start
        ) {
            // Optional floating background vocal above main window
            AnimatedContent(
                targetState = activeBgLine,
                transitionSpec = {
                    (fadeIn(tween(600)) + slideInVertically(spring(0.7f, 100f)) { -30 }) togetherWith
                        (fadeOut(tween(400)) + slideOutVertically(spring(0.7f, 100f)) { -30 })
                },
                label = "obsidian_lyric_bg"
            ) { bgLine ->
                if (bgLine != null && bgLine.text.isNotBlank()) {
                    Text(
                        text = bgLine.text,
                        style = TextStyle(
                            fontFamily = ObsidianRoundedBoldFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            lineHeight = 28.sp,
                            color = Color.White.copy(alpha = 0.70f),
                            shadow = Shadow(Color.White.copy(alpha = 0.35f), Offset.Zero, 12f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp)
                    )
                }
            }

            // 5-line sliding window around effectiveLineIndex
            mainLines.forEachIndexed { index, line ->
                val isVisibleInWindow = index in (effectiveLineIndex - NEON_WINDOW_HALF_SPAN)..(effectiveLineIndex + NEON_WINDOW_HALF_SPAN)
                val isActive = index == effectiveLineIndex

                val animatedAlpha by animateFloatAsState(
                    targetValue = if (isActive) 1f else 0.45f,
                    animationSpec = tween(600),
                    label = "obsidian_line_alpha_$index"
                )
                val animatedScale by animateFloatAsState(
                    targetValue = if (isActive) 1f else 0.85f,
                    animationSpec = spring(dampingRatio = 0.7f, stiffness = 80f),
                    label = "obsidian_line_scale_$index"
                )

                AnimatedVisibility(
                    visible = isVisibleInWindow,
                    enter = fadeIn(tween(600, easing = LinearOutSlowInEasing)) +
                        expandVertically(
                            animationSpec = spring(dampingRatio = 0.7f, stiffness = 80f),
                            expandFrom = Alignment.Top
                        ),
                    exit = fadeOut(tween(500, easing = FastOutSlowInEasing)) +
                        shrinkVertically(
                            animationSpec = spring(dampingRatio = 0.7f, stiffness = 80f),
                            shrinkTowards = Alignment.Top
                        )
                ) {
                    val rowBlur = if (!isActive && lyricsBlur) 2.5.dp else 0.dp
                    val baseModifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                        .then(if (rowBlur > 0.dp) Modifier.blur(rowBlur) else Modifier)
                        .graphicsLayer {
                            alpha = animatedAlpha
                            scaleX = animatedScale
                            scaleY = animatedScale
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            userViewedIndex = null
                            onSeek(line.startTimeMs)
                        }

                    Box(
                        modifier = baseModifier,
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (isNeonInstrumentalLine(line.text)) {
                            BouncingDotsIndicator(isActive = isActive && isPlaying)
                        } else if (isActive && !line.wordsAreSynthetic && line.words.isNotEmpty()) {
                            NeonWordSyncedLine(
                                line = line,
                                smoothPos = smoothPos,
                                baseAlpha = animatedAlpha
                            )
                        } else {
                            val lineDuration = (line.endTimeMs - line.startTimeMs).coerceAtLeast(1L)
                            val lineProgress = if (isActive) {
                                ((smoothPos - line.startTimeMs).toFloat() / lineDuration.toFloat()).coerceIn(0f, 1f)
                            } else {
                                0f
                            }
                            val textAlpha = if (isActive) {
                                (0.55f + 0.45f * lineProgress).coerceIn(0.45f, 1f)
                            } else {
                                1f
                            }
                            val lineShadow = if (isActive && lineProgress > 0.05f) {
                                Shadow(
                                    color = Color.White.copy(alpha = (0.65f * lineProgress).coerceIn(0f, 0.8f)),
                                    offset = Offset.Zero,
                                    blurRadius = 16f
                                )
                            } else {
                                null
                            }
                            Text(
                                text = line.text,
                                style = TextStyle(
                                    fontFamily = ObsidianRoundedBoldFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 36.sp,
                                    lineHeight = 46.sp,
                                    textAlign = TextAlign.Start,
                                    color = Color.White.copy(alpha = textAlpha),
                                    shadow = lineShadow
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NeonWordSyncedLine(
    line: ObsidianLyricLine,
    smoothPos: Long,
    baseAlpha: Float
) {
    val lineAlpha = baseAlpha.coerceIn(0.45f, 1f)
    val annotated = buildAnnotatedString {
        line.words.forEachIndexed { wordIndex, word ->
            val wordDuration = (word.endTimeMs - word.startTimeMs).coerceAtLeast(1L)
            val progress = ((smoothPos - word.startTimeMs).toFloat() / wordDuration.toFloat()).coerceIn(0f, 1f)
            val complex = hasNeonComplexScript(word.text)

            val wordAlpha = if (progress > 0f) {
                (0.45f + 0.55f * progress).coerceIn(0.45f, 1f) * lineAlpha
            } else {
                0.45f * lineAlpha
            }

            val lift = if (!complex && progress > 0f && progress < 1f) {
                BaselineShift(sin(progress * PI).toFloat() * 0.08f)
            } else {
                BaselineShift.None
            }

            val glow = if (progress > 0.10f) {
                Shadow(
                    color = Color.White.copy(alpha = (0.65f * progress).coerceIn(0f, 0.8f)),
                    offset = Offset.Zero,
                    blurRadius = 16f
                )
            } else {
                null
            }

            withStyle(
                SpanStyle(
                    color = Color.White.copy(alpha = wordAlpha),
                    baselineShift = lift,
                    shadow = glow
                )
            ) {
                append(word.text)
            }

            if (wordIndex < line.words.lastIndex && !word.text.endsWith(" ")) {
                append(" ")
            }
        }
    }

    Text(
        text = annotated,
        style = TextStyle(
            fontFamily = ObsidianRoundedBoldFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 36.sp,
            lineHeight = 46.sp,
            textAlign = TextAlign.Start
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun NeonSkeletonLoader(modifier: Modifier = Modifier) {
    val infiniteTransition = rememberInfiniteTransition(label = "neon_skeleton")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.15f,
        targetValue = 0.45f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "neon_skeleton_alpha"
    )
    val widths = remember { floatArrayOf(0.60f, 0.85f, 0.50f, 0.75f, 0.40f) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.Start
    ) {
        widths.forEach { fraction ->
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(26.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(Color.White.copy(alpha = pulseAlpha))
            )
        }
    }
}

@Composable
private fun BouncingDotsIndicator(
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "dots_wave")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(1_500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "dots_phase"
    )
    val dotBreathScale by infiniteTransition.animateFloat(
        initialValue = 0.86f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dotBreathScale"
    )

    Row(
        modifier = modifier.padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy((-4).dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0 until 3) {
            var entered by remember { mutableStateOf(false) }
            LaunchedEffect(isActive, i) {
                if (isActive) {
                    delay(i * 90L)
                    entered = true
                } else {
                    entered = false
                }
            }

            val enterProgress by animateFloatAsState(
                targetValue = if (entered) 1f else 0f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = 260f),
                label = "dotEnter"
            )

            val wave = ((sin(phase - i * 1.1f) + 1f) * 0.5f).coerceIn(0f, 1f)
            val dotScale = if (isActive) {
                (0.70f + 0.30f * wave) * enterProgress.coerceAtLeast(0.001f)
            } else {
                0.70f
            }
            val dotOffsetY = if (isActive) -22f * wave * enterProgress else 0f
            val dotAlpha = if (isActive) (0.28f + 0.72f * enterProgress).coerceIn(0.28f, 1f) else 0.35f

            Box(
                modifier = Modifier
                    .size(40.dp)
                    .graphicsLayer {
                        translationY = dotOffsetY
                        scaleX = dotScale
                        scaleY = dotScale
                    },
                contentAlignment = Alignment.Center
            ) {
                if (isActive && enterProgress > 0.05f) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .graphicsLayer {
                                scaleX = dotBreathScale
                                scaleY = dotBreathScale
                            }
                            .background(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.40f * dotAlpha),
                                        Color.White.copy(alpha = 0.12f * dotAlpha),
                                        Color.Transparent
                                    )
                                ),
                                shape = CircleShape
                            )
                    )
                }

                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = dotAlpha))
                )
            }
        }
    }
}
