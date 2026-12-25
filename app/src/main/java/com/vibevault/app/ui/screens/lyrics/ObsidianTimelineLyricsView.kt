package com.vibevault.app.ui.screens.lyrics

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vibevault.app.data.lyrics.LyricsProviderState
import com.vibevault.app.data.lyrics.ObsidianLyricLine
import com.vibevault.app.data.lyrics.ObsidianLyricsSource
import com.vibevault.app.ui.components.LyricsProviderPill
import com.vibevault.app.ui.obsidian.ObsidianDisplayFontFamily
import com.vibevault.app.ui.obsidian.backdropSource
import com.vibevault.app.ui.obsidian.pressableScale
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class TimelineStageKind { WARMING, EMPTY, READY }

@Immutable
private data class TimelineStageSnapshot(
    val transitionId: String,
    val kind: TimelineStageKind,
    val lyrics: List<ObsidianLyricLine>,
    val isTimelineSynced: Boolean,
    val isLoading: Boolean
)

@Immutable
private data class MeasuredWordSlot(
    val word: TimelineWord,
    val localLeftPx: Float,
    val widthPx: Float,
    val heightPx: Float,
    val centerXPx: Float,
    val layoutResult: TextLayoutResult
)

@Immutable
private data class MeasuredPhraseNode(
    val phrase: TimelinePhrase,
    val words: List<MeasuredWordSlot>,
    val entryWorldX: Float,
    val exitWorldX: Float,
    val worldY: Float,
    val widthPx: Float,
    val maxWordHeightPx: Float
)

@Immutable
private data class TimelineFrameMotion(
    val sample: TimelinePlaybackSample,
    val activeIdx: Int,
    val effectiveFocusIdx: Int,
    val visibleStartIdx: Int,
    val visibleEndIdx: Int,
    val nodePoint: Offset,
    val camPoint: Offset
)

@Immutable
private data class TimelineDiscreteStage(
    val activeIdx: Int,
    val activeWordIndex: Int,
    val inConnector: Boolean,
    val isLeadInBeforeStart: Boolean,
    val browsing: Boolean,
    val effectiveFocusIdx: Int,
    val visibleStartIdx: Int,
    val visibleEndIdx: Int
)

private val DynamicFluidEasing = CubicBezierEasing(0.32f, 0.0f, 0.16f, 1.0f)
private val DynamicDecelEasing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)

@Composable
fun ObsidianTimelineLyricsView(
    lyrics: List<ObsidianLyricLine>,
    currentPositionFlow: StateFlow<Long>,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    artworkUri: String?,
    lyricsBlur: Boolean = true,
    syncedLyrics: Boolean = true,
    currentSource: ObsidianLyricsSource? = null,
    displaySource: ObsidianLyricsSource? = null,
    isLoading: Boolean = false,
    lyricsProviderStates: Map<ObsidianLyricsSource, LyricsProviderState> = emptyMap(),
    onSelectLyricsProvider: (ObsidianLyricsSource) -> Unit = {},
    onRefreshLyricsProviders: (() -> Unit)? = null,
    showProviderPill: Boolean = true,
    hazeState: HazeState? = null,
    trackKey: String? = null,
    modifier: Modifier = Modifier
) {
    val effectiveHazeState = hazeState ?: remember { HazeState() }
    var isProviderMenuExpanded by remember { mutableStateOf(false) }

    val palette = rememberAnimatedTimelinePalette(artworkUri)

    val lyricsSignature = remember(lyrics, displaySource, syncedLyrics) {
        if (lyrics.isEmpty()) "tl_empty_$syncedLyrics"
        else {
            val hasWords = lyrics.any { it.words.isNotEmpty() && !it.wordsAreSynthetic }
            "${displaySource?.id}_${syncedLyrics}_${hasWords}_${lyrics.size}_${lyrics.firstOrNull()?.startTimeMs}_${lyrics.firstOrNull()?.text}"
        }
    }
    val effectiveTrackId = trackKey?.takeIf { it.isNotBlank() } ?: artworkUri ?: lyricsSignature

    val isTimelineSynced = remember(lyrics, syncedLyrics) {
        syncedLyrics && TimelineLyricsPlanner.isLyricsTimelineSynced(lyrics)
    }
    val hasUnavailableText = remember(lyrics) {
        TimelineLyricsPlanner.isPlaceholderOrUnavailable(lyrics)
    }
    val isStillLoading = isLoading || lyricsProviderStates.values.any { it == LyricsProviderState.FETCHING }

    var debouncedEmptyShow by remember(effectiveTrackId) { mutableStateOf(false) }
    LaunchedEffect(effectiveTrackId, lyrics.isEmpty(), isStillLoading) {
        if (lyrics.isNotEmpty() || hasUnavailableText) {
            debouncedEmptyShow = true
        } else if (isStillLoading) {
            debouncedEmptyShow = false
            delay(380L)
            debouncedEmptyShow = true
        } else {
            debouncedEmptyShow = true
        }
    }

    val stageTarget = remember(effectiveTrackId, lyricsSignature, isTimelineSynced, hasUnavailableText, isStillLoading, debouncedEmptyShow) {
        when {
            !hasUnavailableText && lyrics.isNotEmpty() -> TimelineStageSnapshot(
                transitionId = "${effectiveTrackId}|$lyricsSignature",
                kind = TimelineStageKind.READY,
                lyrics = lyrics,
                isTimelineSynced = isTimelineSynced,
                isLoading = false
            )
            debouncedEmptyShow -> TimelineStageSnapshot(
                transitionId = "${effectiveTrackId}|empty|$isStillLoading",
                kind = TimelineStageKind.EMPTY,
                lyrics = emptyList(),
                isTimelineSynced = false,
                isLoading = isStillLoading
            )
            else -> TimelineStageSnapshot(
                transitionId = "${effectiveTrackId}|warming",
                kind = TimelineStageKind.WARMING,
                lyrics = emptyList(),
                isTimelineSynced = false,
                isLoading = true
            )
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val statusTopDp = WindowInsets.statusBars.union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Top)
            .asPaddingValues()
            .calculateTopPadding()
        val navBottomDp = WindowInsets.navigationBars
            .only(WindowInsetsSides.Bottom)
            .asPaddingValues()
            .calculateBottomPadding()

        val metrics = remember(maxWidth, maxHeight, statusTopDp, navBottomDp) {
            resolveTimelineMetrics(maxWidth, maxHeight, statusTopDp, navBottomDp)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .backdropSource(effectiveHazeState)
        ) {
            TimelineArtworkBackdrop(
                artworkUri = artworkUri,
                palette = palette,
                modifier = Modifier.fillMaxSize()
            )
        }

        AnimatedContent(
            targetState = stageTarget,
            contentKey = { it.transitionId },
            transitionSpec = {
                val enter = fadeIn(tween(durationMillis = 420, delayMillis = 100, easing = DynamicFluidEasing)) +
                    slideInVertically(tween(durationMillis = 480, delayMillis = 100, easing = DynamicFluidEasing)) { h ->
                        (h * 0.24f).roundToInt()
                    }
                val exit = fadeOut(tween(durationMillis = 260, easing = DynamicFluidEasing)) +
                    slideOutVertically(tween(durationMillis = 360, easing = DynamicFluidEasing)) { h ->
                        -(h * 0.20f).roundToInt()
                    }
                enter togetherWith exit using SizeTransform(clip = false)
            },
            label = "timeline_stage_transition",
            modifier = Modifier.fillMaxSize()
        ) { stage ->
            when (stage.kind) {
                TimelineStageKind.WARMING -> Box(Modifier.fillMaxSize())
                TimelineStageKind.EMPTY -> TimelineEmptyState(
                    isLoading = stage.isLoading,
                    syncedEnabled = syncedLyrics,
                    palette = palette,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp)
                )
                TimelineStageKind.READY -> {
                    if (!stage.isTimelineSynced) {
                        TimelineUnsyncedPlainList(
                            lines = stage.lyrics,
                            metrics = metrics,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        val phrases = remember(stage.lyrics, stage.isTimelineSynced) {
                            TimelineLyricsPlanner.buildPhrases(
                                lines = stage.lyrics,
                                isSyncedTimeline = stage.isTimelineSynced
                            )
                        }
                        if (phrases.isEmpty()) {
                            TimelineEmptyState(
                                isLoading = false,
                                syncedEnabled = syncedLyrics,
                                palette = palette,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 32.dp)
                            )
                        } else {
                            val discontinuityCount = remember { mutableLongStateOf(0L) }
                            val playhead = remember(currentPositionFlow, isPlaying) {
                                DynamicLyricPlayhead(
                                    positionProvider = { currentPositionFlow.value },
                                    advancingProvider = { isPlaying },
                                    discontinuitySeq = { discontinuityCount.longValue }
                                )
                            }
                            val stageClock = rememberDynamicLyricClock(
                                trackKey = stage.transitionId,
                                playhead = playhead,
                                isPlaying = isPlaying
                            )
                            TimelineRibbonStage(
                                phrases = phrases,
                                clockProvider = { stageClock.longValue },
                                isPlaying = isPlaying,
                                palette = palette,
                                metrics = metrics,
                                statusTopDp = statusTopDp,
                                navBottomDp = navBottomDp,
                                onSeek = { ms ->
                                    discontinuityCount.longValue += 1L
                                    onSeek(ms)
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }

        if (showProviderPill && isProviderMenuExpanded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { isProviderMenuExpanded = false }
                    )
                    .zIndex(19f)
            )
        }

        if (showProviderPill) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .windowInsetsPadding(
                        WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Horizontal)
                    )
                    .padding(bottom = 16.dp)
                    .zIndex(20f)
            ) {
                LyricsProviderPill(
                    currentSource = currentSource,
                    displaySource = displaySource ?: currentSource,
                    states = lyricsProviderStates,
                    isExpanded = isProviderMenuExpanded,
                    isLoading = isLoading,
                    onExpandedChange = { isProviderMenuExpanded = it },
                    onSelectSource = onSelectLyricsProvider,
                    onRefreshAll = onRefreshLyricsProviders,
                    hazeState = effectiveHazeState
                )
            }
        }
    }
}

@Composable
private fun TimelineArtworkBackdrop(
    artworkUri: String?,
    palette: TimelinePalette,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Box(
        modifier = modifier.background(
            Brush.verticalGradient(
                listOf(palette.ambientWashTop, Color(0xFF06070B), palette.ambientWashBottom)
            )
        )
    ) {
        if (!artworkUri.isNullOrBlank()) {
            AsyncImage(
                model = remember(artworkUri) {
                    ImageRequest.Builder(context).data(artworkUri).crossfade(600).build()
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 0.24f }
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to palette.ambientWashTop.copy(alpha = 0.78f),
                        0.45f to Color(0xFF050609).copy(alpha = 0.86f),
                        1f to palette.ambientWashBottom.copy(alpha = 0.94f)
                    )
                )
        )
    }
}

@Composable
private fun TimelineRibbonStage(
    phrases: List<TimelinePhrase>,
    clockProvider: () -> Long,
    isPlaying: Boolean,
    palette: TimelinePalette,
    metrics: TimelineMetrics,
    statusTopDp: Dp,
    navBottomDp: Dp,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val textMeasurer = rememberTextMeasurer()

    val primaryStyle = remember(metrics) {
        TextStyle(
            fontFamily = ObsidianDisplayFontFamily,
            fontWeight = FontWeight.Normal,
            fontSize = metrics.primaryFontSize,
            lineHeight = metrics.primaryLineHeight,
            letterSpacing = 0.25.sp,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.None
            )
        )
    }

    val measureStyle = remember(primaryStyle) {
        primaryStyle.copy(fontWeight = FontWeight.ExtraBold)
    }

    val measuredLayout = remember(phrases, metrics, measureStyle, density) {
        buildMeasuredWorldLayout(
            phrases = phrases,
            metrics = metrics,
            textStyle = measureStyle,
            textMeasurer = textMeasurer,
            density = density
        )
    }
    val staircaseSpans = remember(measuredLayout) {
        measuredLayout.map { TimelineStaircaseSpan(it.entryWorldX, it.exitWorldX, it.worldY) }
    }
    val minBrowseX = remember(measuredLayout) {
        measuredLayout.minOfOrNull { minOf(it.entryWorldX, it.exitWorldX) } ?: 0f
    }
    val maxBrowseX = remember(measuredLayout) {
        measuredLayout.maxOfOrNull { maxOf(it.entryWorldX, it.exitWorldX) } ?: 0f
    }

    var isBrowsing by remember(phrases) { mutableStateOf(false) }
    val browseWorldX = remember(phrases) { mutableFloatStateOf(0f) }
    val browseFlingAnim = remember(phrases) { Animatable(0f) }
    var activeFlingJob by remember(phrases) { mutableStateOf<Job?>(null) }

    var isReturningToSync by remember(phrases) { mutableStateOf(false) }
    val returnBlendAnim = remember(phrases) { Animatable(1f) }
    var activeReturnJob by remember(phrases) { mutableStateOf<Job?>(null) }
    var returnStartCamX by remember(phrases) { mutableFloatStateOf(0f) }
    var returnStartCamY by remember(phrases) { mutableFloatStateOf(0f) }
    val flingDecay = remember { exponentialDecay<Float>(frictionMultiplier = 1.65f) }

    val railOffsetPx = with(density) { metrics.railOffsetDp.toPx() }
    val connectorSpanPx = with(density) { metrics.connectorSpanDp.toPx() }
    val lineStrokePx = with(density) { metrics.lineStrokeDp.toPx() }
    val dotRadiusPx = with(density) { (metrics.ringRadiusDp * 0.74f).coerceIn(8.2.dp, 10.6.dp).toPx() }
    val dotOutlinePx = with(density) { metrics.ringStrokeDp.coerceIn(2.8.dp, 3.6.dp).toPx() }
    val edgePadPx = with(density) { metrics.edgePaddingDp.toPx() }
    val topClrPx = with(density) { metrics.topClearanceDp.toPx() }
    val bottomClrPx = with(density) { metrics.bottomClearanceDp.toPx() }

    val segmentPath = remember { Path() }
    val activeTrackPath = remember { Path() }
    val trackStroke = remember(lineStrokePx) {
        Stroke(width = lineStrokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
    }
    val dotOutlineStroke = remember(dotOutlinePx) {
        Stroke(width = dotOutlinePx)
    }
    val phraseWordOffsets = remember(measuredLayout) {
        IntArray(measuredLayout.size).also { offsets ->
            var acc = 0
            for (i in measuredLayout.indices) {
                offsets[i] = acc
                acc += measuredLayout[i].words.size
            }
        }
    }
    val totalWordDots = remember(measuredLayout) { measuredLayout.sumOf { it.words.size } }
    val dotGlowValues = remember(phrases) { FloatArray(totalWordDots) }
    val dotPastValues = remember(phrases) { FloatArray(totalWordDots) }
    val wordGlowValues = remember(phrases) { FloatArray(totalWordDots) }
    val phraseRevealLinear = remember(phrases) {
        FloatArray(measuredLayout.size) { idx -> if (idx == 0) 1f else 0f }
    }
    val phraseRevealValues = remember(phrases) {
        FloatArray(measuredLayout.size) { idx -> if (idx == 0) 1f else 0f }
    }
    val dotAnimClockNs = remember(phrases) { mutableLongStateOf(0L) }
    val camInitialized = remember(phrases) { mutableStateOf(false) }
    val smoothedCamX = remember(phrases) { mutableFloatStateOf(0f) }
    val smoothedCamY = remember(phrases) { mutableFloatStateOf(0f) }

    fun launchSmoothResume(durationMs: Int = 680) {
        activeFlingJob?.cancel()
        activeReturnJob?.cancel()
        returnStartCamX = smoothedCamX.floatValue
        returnStartCamY = smoothedCamY.floatValue
        isBrowsing = false
        isReturningToSync = true
        activeReturnJob = scope.launch {
            returnBlendAnim.snapTo(0f)
            returnBlendAnim.animateTo(1f, tween(durationMillis = durationMs, easing = DynamicFluidEasing))
            isReturningToSync = false
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(phrases, measuredLayout, minBrowseX, maxBrowseX) {
                val velocityTracker = VelocityTracker()
                detectHorizontalDragGestures(
                    onDragStart = {
                        activeFlingJob?.cancel()
                        activeReturnJob?.cancel()
                        isReturningToSync = false
                        val anchorX = if (isBrowsing) browseWorldX.floatValue else smoothedCamX.floatValue
                        browseWorldX.floatValue = anchorX.coerceIn(minBrowseX, maxBrowseX)
                        isBrowsing = true
                        velocityTracker.resetTracking()
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        browseWorldX.floatValue = (browseWorldX.floatValue - dragAmount)
                            .coerceIn(minBrowseX, maxBrowseX)
                    },
                    onDragEnd = {
                        val vx = velocityTracker.calculateVelocity().x
                        val startX = browseWorldX.floatValue
                        activeFlingJob = scope.launch {
                            browseFlingAnim.snapTo(startX)
                            browseFlingAnim.updateBounds(lowerBound = minBrowseX, upperBound = maxBrowseX)
                            browseFlingAnim.animateDecay(
                                initialVelocity = -vx,
                                animationSpec = flingDecay
                            ) {
                                browseWorldX.floatValue = value
                            }
                        }
                    },
                    onDragCancel = {
                        activeFlingJob?.cancel()
                    }
                )
            }
    ) {
        val vpWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val vpHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val focalYOffsetPx = (topClrPx - bottomClrPx) * 0.35f + vpHeightPx * 0.50f

        val clock by rememberUpdatedState(clockProvider)
        val sampleState = remember(phrases) {
            derivedStateOf { TimelinePlaybackInterpolator.sample(phrases, clock()) }
        }

        val frameMotionState = remember(phrases, measuredLayout, staircaseSpans, vpWidthPx, connectorSpanPx) {
            derivedStateOf {
                val s = sampleState.value
                val activeIdx = s.activePhraseIndex.coerceIn(0, measuredLayout.lastIndex)
                val activeNode = measuredLayout[activeIdx]
                val nextNode = measuredLayout.getOrNull(activeIdx + 1)
                val nodePoint = computeNodeWorldPoint(s, activeNode, nextNode)
                val camPoint = computeCameraWorldPoint(
                    measuredLayout = measuredLayout,
                    staircaseSpans = staircaseSpans,
                    sample = s,
                    nodePoint = nodePoint,
                    browsing = isBrowsing,
                    browseWorldX = browseWorldX.floatValue,
                    vpWidthPx = vpWidthPx
                )
                val queryCamX = if (camInitialized.value) smoothedCamX.floatValue else camPoint.x
                val visRange = computeVisiblePhraseRange(
                    measuredLayout = measuredLayout,
                    camWorldX = queryCamX,
                    vpWidthPx = vpWidthPx,
                    connectorSpanPx = connectorSpanPx
                )
                val effectiveFocus = if (isBrowsing) {
                    findClosestPhraseAtWorldX(measuredLayout, queryCamX)
                } else {
                    activeIdx
                }
                TimelineFrameMotion(
                    sample = s,
                    activeIdx = activeIdx,
                    effectiveFocusIdx = effectiveFocus,
                    visibleStartIdx = visRange.first,
                    visibleEndIdx = visRange.last,
                    nodePoint = nodePoint,
                    camPoint = camPoint
                )
            }
        }

        val discreteStage by remember(frameMotionState) {
            derivedStateOf(structuralEqualityPolicy()) {
                val m = frameMotionState.value
                val s = m.sample
                TimelineDiscreteStage(
                    activeIdx = m.activeIdx,
                    activeWordIndex = s.activeWordIndex,
                    inConnector = s.connectorFraction > 0f,
                    isLeadInBeforeStart = s.isLeadInBeforeStart,
                    browsing = isBrowsing,
                    effectiveFocusIdx = m.effectiveFocusIdx,
                    visibleStartIdx = m.visibleStartIdx,
                    visibleEndIdx = m.visibleEndIdx
                )
            }
        }

        LaunchedEffect(frameMotionState, isPlaying) {
            var lastNanos = 0L
            val stepPx = with(density) { metrics.stepDropDp.toPx() }.coerceAtLeast(44f)
            while (true) {
                withFrameNanos { frameNanos ->
                    val motion = frameMotionState.value
                    val target = motion.camPoint
                    val dtSec = if (lastNanos == 0L) 0.016f else ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNanos = frameNanos

                    val prevRevealInitialized = camInitialized.value
                    val bigJump = !prevRevealInitialized ||
                        (!isReturningToSync && !isBrowsing && (
                            abs(target.y - smoothedCamY.floatValue) > stepPx * 3.2f ||
                                abs(target.x - smoothedCamX.floatValue) > vpWidthPx * 2.4f
                            ))

                    if (isReturningToSync) {
                        val u = returnBlendAnim.value.coerceIn(0f, 1f)
                        smoothedCamX.floatValue = lerpFloat(returnStartCamX, target.x, u)
                        smoothedCamY.floatValue = lerpFloat(returnStartCamY, target.y, u)
                        if (u >= 0.999f) isReturningToSync = false
                    } else if (bigJump) {
                        smoothedCamX.floatValue = target.x
                        smoothedCamY.floatValue = target.y
                        camInitialized.value = true
                    } else {
                        val followSpeed = if (isBrowsing) 34f else 8.2f
                        val alpha = (1f - exp(-followSpeed * dtSec)).coerceIn(0f, 1f)
                        smoothedCamX.floatValue = lerpFloat(smoothedCamX.floatValue, target.x, alpha)
                        smoothedCamY.floatValue = lerpFloat(smoothedCamY.floatValue, target.y, alpha)
                    }

                    val s = motion.sample
                    val activeIdx = motion.activeIdx
                    val attackAlpha = (1f - exp(-18.0f * dtSec)).coerceIn(0f, 1f)
                    val decayAlpha = (1f - exp(-4.8f * dtSec)).coerceIn(0f, 1f)
                    val wordAttackAlpha = (1f - exp(-16.0f * dtSec)).coerceIn(0f, 1f)
                    val wordReleaseAlpha = (1f - exp(-5.6f * dtSec)).coerceIn(0f, 1f)
                    val resetAlpha = if (bigJump) 1f else (1f - exp(-22.0f * dtSec)).coerceIn(0f, 1f)
                    val upcomingStep = dtSec / 0.80f
                    val browseRevealStep = dtSec / 0.24f
                    val hideStep = dtSec / 0.36f
                    val isBrowsingNow = isBrowsing
                    var anyAnimating = isReturningToSync ||
                        (isBrowsingNow && abs(smoothedCamX.floatValue - target.x) > 0.3f)

                    if (bigJump && !isBrowsingNow) {
                        for (k in measuredLayout.indices) {
                            val v = if (k <= activeIdx) 1f else 0f
                            phraseRevealLinear[k] = v
                            phraseRevealValues[k] = v
                        }
                    }

                    val curWordsCount = measuredLayout.getOrNull(activeIdx)?.words?.size ?: 0
                    val activeWordIdx = s.activeWordIndex
                    val activeSegFrac = if (curWordsCount <= 1) {
                        s.phraseRailFraction
                    } else {
                        ((s.phraseRailFraction * curWordsCount.toFloat()) - activeWordIdx.toFloat()).coerceIn(0f, 1f)
                    }
                    val pulsePhaseRad = ((frameNanos / 1_000_000_000.0) % 10.0).toFloat() * (2f * PI.toFloat() * 0.72f)

                    for (k in measuredLayout.indices) {
                        val m = measuredLayout[k]
                        val shouldReveal = isBrowsingNow || k <= activeIdx + 1
                        val prevRev = phraseRevealValues[k]
                        val lin = phraseRevealLinear[k]
                        val nextLin = when {
                            !shouldReveal -> (lin - hideStep).coerceAtLeast(0f)
                            isBrowsingNow -> (lin + browseRevealStep).coerceAtMost(1f)
                            k <= activeIdx -> (lin + browseRevealStep).coerceAtMost(1f)
                            else -> (lin + upcomingStep).coerceAtMost(1f)
                        }
                        phraseRevealLinear[k] = nextLin
                        val easedRev = DynamicFluidEasing.transform(nextLin.coerceIn(0f, 1f))
                        phraseRevealValues[k] = easedRev
                        if (abs(easedRev - prevRev) > 0.0005f) anyAnimating = true

                        val baseOff = phraseWordOffsets[k]
                        val boxLeft = minOf(m.entryWorldX, m.exitWorldX)
                        for (w in m.words.indices) {
                            val flatIdx = baseOff + w
                            val slot = m.words[w]
                            val dotWorldX = boxLeft + slot.centerXPx
                            val curDotR = if (!m.phrase.isInstrumentalGap && w == m.words.lastIndex) dotRadiusPx * 1.28f else dotRadiusPx
                            val lineReachedDot = when {
                                k < activeIdx -> true
                                k > activeIdx -> false
                                s.isLeadInBeforeStart -> false
                                s.connectorFraction > 0f -> true
                                w <= activeWordIdx -> true
                                m.phrase.isRtl -> motion.nodePoint.x <= dotWorldX + curDotR * 0.55f
                                else -> motion.nodePoint.x >= dotWorldX - curDotR * 0.55f
                            }
                            val isLitTarget = when {
                                k == activeIdx && !s.isLeadInBeforeStart && s.connectorFraction <= 0.12f -> {
                                    val handoffThresh = if (m.phrase.isInstrumentalGap) 0.90f else 0.94f
                                    val touchingNextDot = w == activeWordIdx + 1 &&
                                        (activeSegFrac >= handoffThresh || abs(motion.nodePoint.x - dotWorldX) <= curDotR * 1.15f)
                                    val nextDotX = if (activeWordIdx < m.words.lastIndex) boxLeft + m.words[activeWordIdx + 1].centerXPx else dotWorldX
                                    val nextDotR = if (!m.phrase.isInstrumentalGap && activeWordIdx + 1 == m.words.lastIndex) dotRadiusPx * 1.36f else dotRadiusPx
                                    val releasingCurrentDot = w == activeWordIdx && activeWordIdx < m.words.lastIndex &&
                                        (activeSegFrac >= handoffThresh || abs(motion.nodePoint.x - nextDotX) <= nextDotR * 1.15f)
                                    (w == activeWordIdx && !releasingCurrentDot) || touchingNextDot
                                }
                                k == activeIdx + 1 && w == 0 && s.connectorFraction >= 0.90f -> true
                                else -> false
                            }
                            val isWordGlowing = !m.phrase.isInstrumentalGap &&
                                k == activeIdx &&
                                !s.isLeadInBeforeStart &&
                                s.connectorFraction <= 0.10f &&
                                w == activeWordIdx

                            val prevGlow = dotGlowValues[flatIdx]
                            val prevPast = dotPastValues[flatIdx]
                            val prevWordGlow = wordGlowValues[flatIdx]
                            val isLeadInOpeningDot = isPlaying && k == 0 && w == 0 && s.isLeadInBeforeStart
                            val nextGlow = when {
                                isLitTarget -> lerpFloat(prevGlow, 1f, attackAlpha)
                                isLeadInOpeningDot -> lerpFloat(
                                    prevGlow,
                                    0.32f + 0.24f * (0.5f + 0.5f * sin(pulsePhaseRad)),
                                    attackAlpha
                                )
                                !lineReachedDot -> lerpFloat(prevGlow, 0f, resetAlpha)
                                else -> lerpFloat(prevGlow, 0f, decayAlpha)
                            }
                            val nextPast = when {
                                !lineReachedDot -> lerpFloat(prevPast, 0f, resetAlpha)
                                isLitTarget -> lerpFloat(prevPast, 0f, attackAlpha)
                                else -> lerpFloat(prevPast, 1f, decayAlpha)
                            }
                            val nextWordGlow = when {
                                isWordGlowing -> lerpFloat(prevWordGlow, 1f, wordAttackAlpha)
                                !lineReachedDot -> lerpFloat(prevWordGlow, 0f, resetAlpha)
                                else -> lerpFloat(prevWordGlow, 0f, wordReleaseAlpha)
                            }
                            dotGlowValues[flatIdx] = if (nextGlow < 0.002f) 0f else if (nextGlow > 0.998f) 1f else nextGlow
                            dotPastValues[flatIdx] = if (nextPast < 0.002f) 0f else if (nextPast > 0.998f) 1f else nextPast
                            wordGlowValues[flatIdx] = if (nextWordGlow < 0.002f) 0f else if (nextWordGlow > 0.998f) 1f else nextWordGlow
                            if (abs(dotGlowValues[flatIdx] - prevGlow) > 0.0005f ||
                                abs(dotPastValues[flatIdx] - prevPast) > 0.0005f ||
                                abs(wordGlowValues[flatIdx] - prevWordGlow) > 0.0005f ||
                                dotGlowValues[flatIdx] > 0f ||
                                wordGlowValues[flatIdx] > 0f ||
                                (isPlaying && (m.phrase.isInstrumentalGap || isLeadInOpeningDot))
                            ) {
                                anyAnimating = true
                            }
                        }
                    }
                    if (anyAnimating) {
                        dotAnimClockNs.longValue = frameNanos
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val sideFrac = (edgePadPx * 0.65f / vpWidthPx).coerceIn(0.015f, 0.045f)
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0.00f to Color.Transparent,
                            sideFrac to Color.Black,
                            (1f - sideFrac) to Color.Black,
                            1.00f to Color.Transparent
                        ),
                        blendMode = BlendMode.DstIn
                    )
                    val topF = ((statusTopDp.toPx() + 18.dp.toPx()) / vpHeightPx).coerceIn(0.03f, 0.22f)
                    val topSolid = ((topClrPx + 10.dp.toPx()) / vpHeightPx).coerceIn(topF + 0.02f, 0.30f)
                    val botSolid = (1f - (bottomClrPx + 6.dp.toPx()) / vpHeightPx).coerceIn(topSolid + 0.15f, 0.92f)
                    val botF = (1f - (navBottomDp.toPx() + 16.dp.toPx()) / vpHeightPx).coerceIn(botSolid + 0.02f, 0.99f)
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.00f to Color.Transparent,
                            topF to Color.Transparent,
                            topSolid to Color.Black,
                            botSolid to Color.Black,
                            botF to Color.Transparent,
                            1.00f to Color.Transparent
                        ),
                        blendMode = BlendMode.DstIn
                    )
                }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        @Suppress("UNUSED_VARIABLE")
                        val animTick = dotAnimClockNs.longValue
                        val motion = frameMotionState.value
                        val currentSample = motion.sample
                        val activeIdx = motion.activeIdx
                        val nextNode = measuredLayout.getOrNull(activeIdx + 1)
                        val visibleStartIdx = motion.visibleStartIdx
                        val visibleEndIdx = motion.visibleEndIdx
                        val camWorldX = smoothedCamX.floatValue
                        val camWorldY = smoothedCamY.floatValue

                        val centerSx = vpWidthPx * 0.5f
                        val centerSy = focalYOffsetPx
                        fun sx(wx: Float) = (wx - camWorldX) + centerSx
                        fun sy(wy: Float) = (wy - camWorldY) + centerSy

                        fun phraseColor(index: Int): Color = when ((index % 3 + 3) % 3) {
                            0 -> palette.accentStart
                            1 -> palette.accentEnd
                            else -> palette.accentTertiary
                        }

                        fun endDotSx(m: MeasuredPhraseNode): Float {
                            val boxLeft = minOf(m.entryWorldX, m.exitWorldX)
                            val worldEndDot = m.words.lastOrNull()?.let { boxLeft + it.centerXPx } ?: m.exitWorldX
                            return sx(worldEndDot)
                        }

                        for (k in visibleStartIdx..visibleEndIdx) {
                            val m = measuredLayout[k]
                            val reveal = phraseRevealValues[k].coerceIn(0f, 1f)
                            if (reveal <= 0.004f) continue

                            val x0 = sx(m.entryWorldX)
                            val xEndDot = endDotSx(m)
                            val x1 = sx(m.exitWorldX)
                            val yk = sy(m.worldY)

                            segmentPath.rewind()
                            val segColor = phraseColor(k)
                            var tipX = xEndDot
                            var tipY = yk
                            if (k == visibleStartIdx) {
                                segmentPath.moveTo(x0, yk)
                            } else {
                                val prev = measuredLayout[k - 1]
                                val pxEndDot = endDotSx(prev)
                                val px1 = sx(prev.exitWorldX)
                                val py1 = sy(prev.worldY)
                                segmentPath.moveTo(pxEndDot, py1)
                                segmentPath.lineTo(px1, py1)
                                val dx = x0 - px1
                                val c1x = px1 + dx * 0.50f
                                val c2x = x0 - dx * 0.50f
                                if (reveal >= 0.999f) {
                                    segmentPath.cubicTo(c1x, py1, c2x, yk, x0, yk)
                                } else {
                                    val curveFrac = (reveal / 0.42f).coerceIn(0f, 1f)
                                    if (curveFrac > 0.002f) {
                                        val eased = DynamicFluidEasing.transform(curveFrac)
                                        appendCubicSubPath(segmentPath, px1, py1, c1x, py1, c2x, yk, x0, yk, eased)
                                        if (reveal < 0.42f) {
                                            val pt = evaluateCubicBezier(px1, py1, c1x, py1, c2x, yk, x0, yk, eased)
                                            tipX = pt.x
                                            tipY = pt.y
                                        }
                                    } else {
                                        tipX = pxEndDot
                                        tipY = py1
                                    }
                                }
                            }
                            if (reveal >= 0.36f || k == visibleStartIdx) {
                                val railFrac = if (k == visibleStartIdx || reveal >= 0.999f) 1f else ((reveal - 0.36f) / 0.64f).coerceIn(0f, 1f)
                                val targetEnd = lerpFloat(x0, xEndDot, DynamicFluidEasing.transform(railFrac))
                                segmentPath.lineTo(targetEnd, yk)
                                if (reveal in 0.36f..0.985f) {
                                    tipX = targetEnd
                                    tipY = yk
                                }
                            }
                            val segAlpha = (reveal / 0.28f).coerceIn(0f, 1f)
                            drawPath(
                                path = segmentPath,
                                color = segColor.copy(alpha = segAlpha),
                                style = trackStroke
                            )

                            if (reveal in 0.03f..0.96f) {
                                val tipFade = sin(reveal * PI.toFloat()).coerceIn(0f, 1f)
                                val tipRadius = dotRadiusPx * 2.3f
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        0.00f to Color.White.copy(alpha = 0.85f * tipFade),
                                        0.38f to segColor.copy(alpha = 0.42f * tipFade),
                                        1.00f to Color.Transparent,
                                        center = Offset(tipX, tipY),
                                        radius = tipRadius
                                    ),
                                    radius = tipRadius,
                                    center = Offset(tipX, tipY),
                                    blendMode = BlendMode.Plus
                                )
                            }

                            if (k == measuredLayout.lastIndex) {
                                segmentPath.rewind()
                                segmentPath.moveTo(xEndDot, yk)
                                segmentPath.lineTo(lerpFloat(xEndDot, x1, reveal), yk)
                                drawPath(
                                    path = segmentPath,
                                    color = segColor.copy(alpha = segAlpha),
                                    style = trackStroke
                                )
                            }
                        }

                        val nodeSx = sx(motion.nodePoint.x)
                        val activePhraseTheme = phraseColor(activeIdx)
                        val pastLineColor = lerpColor(Color.White, activePhraseTheme, 0.58f)
                        activeTrackPath.rewind()

                        if (activeIdx >= visibleStartIdx) {
                            val loopEnd = minOf(activeIdx, visibleEndIdx)
                            for (k in visibleStartIdx..loopEnd) {
                                val m = measuredLayout[k]
                                val x0 = sx(m.entryWorldX)
                                val x1 = sx(m.exitWorldX)
                                val yk = sy(m.worldY)

                                if (k == visibleStartIdx) {
                                    activeTrackPath.moveTo(x0, yk)
                                } else {
                                    val prev = measuredLayout[k - 1]
                                    val px1 = sx(prev.exitWorldX)
                                    val py1 = sy(prev.worldY)
                                    val dx = x0 - px1
                                    activeTrackPath.cubicTo(
                                        px1 + dx * 0.50f, py1,
                                        x0 - dx * 0.50f, yk,
                                        x0, yk
                                    )
                                }

                                if (k < activeIdx) {
                                    activeTrackPath.lineTo(x1, yk)
                                } else {
                                    val connF = currentSample.connectorFraction
                                    if (connF <= 0.14f || nextNode == null) {
                                        activeTrackPath.lineTo(nodeSx, yk)
                                    } else {
                                        activeTrackPath.lineTo(x1, yk)
                                        val nx0 = sx(nextNode.entryWorldX)
                                        val ny = sy(nextNode.worldY)
                                        val dx = nx0 - x1
                                        val c1x = x1 + dx * 0.50f
                                        val c2x = nx0 - dx * 0.50f
                                        val curveT = ((connF - 0.14f) / 0.71f).coerceIn(0f, 1f)
                                        if (curveT > 0.002f) {
                                            val easedCurve = DynamicFluidEasing.transform(curveT)
                                            appendCubicSubPath(
                                                path = activeTrackPath,
                                                p0x = x1, p0y = yk,
                                                c1x = c1x, c1y = yk,
                                                c2x = c2x, c2y = ny,
                                                p3x = nx0, p3y = ny,
                                                t = easedCurve
                                            )
                                        }
                                        if (connF > 0.85f) {
                                            activeTrackPath.lineTo(nodeSx, ny)
                                        }
                                    }
                                }
                            }
                            drawPath(
                                path = activeTrackPath,
                                color = pastLineColor,
                                style = trackStroke
                            )
                        }

                        val remainingBlackFill = Color(0xFF06070A)
                        val pulseTimeSec = ((dotAnimClockNs.longValue / 1_000_000_000.0) % 10.0).toFloat()

                        for (k in visibleStartIdx..visibleEndIdx) {
                            val m = measuredLayout[k]
                            val reveal = phraseRevealValues[k].coerceIn(0f, 1f)
                            if (reveal <= 0.004f) continue

                            val baseOff = phraseWordOffsets[k]
                            val boxLeft = minOf(m.entryWorldX, m.exitWorldX)
                            val by = sy(m.worldY)
                            val phraseTheme = phraseColor(k)
                            val nextPhraseTheme = if (k < measuredLayout.lastIndex) phraseColor(k + 1) else phraseTheme
                            val phrasePastDotFill = lerpColor(Color(0xFFC8CCD6), phraseTheme, 0.26f)
                            val isGapPhrase = m.phrase.isInstrumentalGap

                            for (w in m.words.indices) {
                                val dotGateStart = 0.36f + (w.toFloat() / (m.words.size + 1).coerceAtLeast(1).toFloat()) * 0.42f
                                val dotRev = if (reveal >= 0.998f) 1f else {
                                    FastOutSlowInEasing.transform(((reveal - dotGateStart) / (1f - dotGateStart).coerceAtLeast(0.16f)).coerceIn(0f, 1f))
                                }
                                if (dotRev <= 0.01f) continue

                                val slot = m.words[w]
                                val flatIdx = baseOff + w
                                val bx = sx(boxLeft + slot.centerXPx)
                                val g = dotGlowValues[flatIdx].coerceIn(0f, 1f)
                                val past = dotPastValues[flatIdx].coerceIn(0f, 1f)
                                val isEndDot = !isGapPhrase && w == m.words.lastIndex
                                val breatheWave = if (isGapPhrase && isPlaying) {
                                    0.5f + 0.5f * sin(pulseTimeSec * (2f * PI.toFloat() * 0.72f) - w * 0.95f)
                                } else 0.32f
                                val baseDotR = when {
                                    isGapPhrase -> dotRadiusPx * dotRev * (0.94f + 0.10f * breatheWave)
                                    isEndDot -> dotRadiusPx * 1.28f * dotRev
                                    else -> dotRadiusPx * dotRev
                                }
                                val dotR = baseDotR * (1f + 0.28f * g)
                                val dotOutlineColorTheme = if (isEndDot) {
                                    lerpColor(Color.White, nextPhraseTheme, 0.35f)
                                } else {
                                    phraseTheme
                                }

                                val ambientGapHalo = if (isGapPhrase && k == activeIdx && isPlaying) {
                                    0.22f * breatheWave * (1f - past)
                                } else 0f
                                val effectiveGlow = maxOf(g, ambientGapHalo)
                                if (effectiveGlow > 0.008f) {
                                    val haloRadius = dotR * 4.5f
                                    drawCircle(
                                        brush = Brush.radialGradient(
                                            0.00f to Color.White.copy(alpha = 0.98f * effectiveGlow),
                                            0.16f to Color.White.copy(alpha = 0.84f * effectiveGlow),
                                            0.30f to lerpColor(Color.White, phraseTheme, 0.42f).copy(alpha = 0.56f * effectiveGlow),
                                            0.46f to lerpColor(Color.White, phraseTheme, 0.65f).copy(alpha = 0.30f * effectiveGlow),
                                            0.64f to phraseTheme.copy(alpha = 0.13f * effectiveGlow),
                                            0.82f to phraseTheme.copy(alpha = 0.04f * effectiveGlow),
                                            1.00f to Color.Transparent,
                                            center = Offset(bx, by),
                                            radius = haloRadius
                                        ),
                                        radius = haloRadius,
                                        center = Offset(bx, by),
                                        blendMode = BlendMode.Plus
                                    )
                                }

                                val restingOrPastFill = lerpColor(remainingBlackFill, phrasePastDotFill, past)
                                val fillColor = lerpColor(restingOrPastFill, Color.White, g)
                                drawCircle(
                                    color = fillColor.copy(alpha = dotRev),
                                    radius = dotR,
                                    center = Offset(bx, by)
                                )

                                val outlineAlpha = (maxOf(1f - past, g) * dotRev).coerceIn(0f, 1f)
                                if (outlineAlpha > 0.01f) {
                                    val outlineColor = lerpColor(dotOutlineColorTheme, Color.White, 0.85f * g)
                                        .copy(alpha = outlineAlpha)
                                    drawCircle(
                                        color = outlineColor,
                                        radius = dotR,
                                        center = Offset(bx, by),
                                        style = dotOutlineStroke
                                    )
                                }
                            }
                        }

                        val connF = currentSample.connectorFraction
                        val easedConn = DynamicFluidEasing.transform(connF.coerceIn(0f, 1f))
                        for (k in visibleStartIdx..visibleEndIdx) {
                            val m = measuredLayout[k]
                            if (m.phrase.isInstrumentalGap) continue
                            val reveal = phraseRevealValues[k].coerceIn(0f, 1f)
                            if (reveal <= 0.005f) continue

                            val liveDist = k - motion.effectiveFocusIdx
                            val baseScale = when {
                                discreteStage.browsing -> if (liveDist == 0) 1f else 0.94f
                                liveDist == 0 -> 1f
                                abs(liveDist) == 1 -> 0.88f
                                else -> 0.80f
                            }
                            val phraseScale = when {
                                !discreteStage.browsing && k == activeIdx && connF > 0f -> lerpFloat(1f, 0.88f, easedConn)
                                !discreteStage.browsing && k == activeIdx + 1 && connF > 0f -> lerpFloat(0.88f, 1f, easedConn)
                                else -> baseScale
                            }
                            val connAlphaBoost = when {
                                !discreteStage.browsing && k == activeIdx && connF > 0f -> lerpFloat(1f, 0.56f, easedConn)
                                !discreteStage.browsing && k == activeIdx + 1 && connF > 0f -> lerpFloat(0.56f, 1f, easedConn)
                                else -> 1f
                            }
                            val wordCountDenom = (m.words.size + 1).coerceAtLeast(1).toFloat()
                            val baseOff = phraseWordOffsets[k]
                            val phraseOriginLeft = minOf(m.entryWorldX, m.exitWorldX)
                            val phraseTheme = phraseColor(k)
                            val activeWordTint = lerpColor(Color.White, phraseTheme, 0.36f)

                            for (w in m.words.indices) {
                                val wg = wordGlowValues[baseOff + w].coerceIn(0f, 1f)
                                if (wg <= 0.01f) continue

                                val wordGate = if (reveal >= 0.998f) 1f else {
                                    val gStart = 0.38f + (w.toFloat() / wordCountDenom) * 0.42f
                                    DynamicDecelEasing.transform(((reveal - gStart) / (1f - gStart).coerceAtLeast(0.18f)).coerceIn(0f, 1f))
                                }
                                if (wordGate <= 0.01f) continue
                                val revealSlideY = (1f - wordGate) * 11.dp.toPx()
                                val revealScale = 0.92f + 0.08f * wordGate
                                val wordVisAlpha = wordGate * connAlphaBoost

                                val slot = m.words[w]
                                val emphasisScale = 1f + 0.13f * wg
                                val wordTotalScale = phraseScale * emphasisScale * revealScale
                                val breathLiftY = -1.6.dp.toPx() * wg
                                val wx = (phraseOriginLeft + slot.localLeftPx - camWorldX) + centerSx
                                val wy = (m.worldY - camWorldY) + centerSy + railOffsetPx + breathLiftY + revealSlideY
                                val gAlpha = wg * wordVisAlpha

                                withTransform({
                                    translate(left = wx, top = wy)
                                    scale(scaleX = wordTotalScale, scaleY = wordTotalScale, pivot = Offset(slot.widthPx * 0.5f, 0f))
                                }) {
                                    drawText(
                                        textLayoutResult = slot.layoutResult,
                                        color = activeWordTint.copy(alpha = (0.72f * gAlpha).coerceIn(0f, 1f)),
                                        shadow = Shadow(
                                            color = lerpColor(Color.White, phraseTheme, 0.45f).copy(alpha = (0.92f * gAlpha).coerceIn(0f, 1f)),
                                            blurRadius = 10f
                                        ),
                                        blendMode = BlendMode.Plus
                                    )
                                }
                            }
                        }
                    }
            )

            val centerSx = vpWidthPx * 0.5f
            val centerSy = focalYOffsetPx

            for (k in discreteStage.visibleStartIdx..discreteStage.visibleEndIdx) {
                val m = measuredLayout[k]
                if (m.phrase.isInstrumentalGap) continue
                val dist = k - discreteStage.effectiveFocusIdx
                val basePhraseAlpha = when {
                    k == discreteStage.activeIdx -> 1f
                    discreteStage.browsing -> 0.88f
                    abs(dist) == 1 -> if (dist < 0) 0.44f else 0.52f
                    else -> 0.24f
                }
                val isCurrentPhrase = k == discreteStage.activeIdx

                val baseOff = phraseWordOffsets[k]
                val wordCountDenom = (m.words.size + 1).coerceAtLeast(1).toFloat()
                m.words.forEachIndexed { wIdx, slot ->
                    val word = slot.word
                    val flatIdx = baseOff + wIdx
                    key(word.id) {
                        val isWordActive = isCurrentPhrase &&
                            !discreteStage.isLeadInBeforeStart &&
                            !discreteStage.inConnector &&
                            word.indexInPhrase == discreteStage.activeWordIndex
                        val isWordPassed = k < discreteStage.activeIdx ||
                            (isCurrentPhrase && (discreteStage.inConnector || word.indexInPhrase < discreteStage.activeWordIndex))

                        val wordAlpha = when {
                            !isCurrentPhrase -> basePhraseAlpha
                            isWordActive -> 1f
                            isWordPassed -> 0.84f
                            else -> 0.88f
                        }
                        val wordWeight = if (isWordActive) FontWeight.ExtraBold else FontWeight.Normal
                        val phraseOriginLeft = minOf(m.entryWorldX, m.exitWorldX)
                        val phraseTheme = when ((k % 3 + 3) % 3) {
                            0 -> palette.accentStart
                            1 -> palette.accentEnd
                            else -> palette.accentTertiary
                        }
                        val activeTextColor = lerpColor(Color.White, phraseTheme, 0.36f)

                        Box(
                            modifier = Modifier
                                .graphicsLayer {
                                    @Suppress("UNUSED_VARIABLE")
                                    val animTick = dotAnimClockNs.longValue
                                    val motion = frameMotionState.value
                                    val connF = motion.sample.connectorFraction
                                    val easedConn = DynamicFluidEasing.transform(connF.coerceIn(0f, 1f))
                                    val liveDist = k - motion.effectiveFocusIdx
                                    val baseScale = when {
                                        isBrowsing -> if (liveDist == 0) 1f else 0.94f
                                        liveDist == 0 -> 1f
                                        abs(liveDist) == 1 -> 0.88f
                                        else -> 0.80f
                                    }
                                    val phraseScale = when {
                                        !isBrowsing && k == motion.activeIdx && connF > 0f -> lerpFloat(1f, 0.88f, easedConn)
                                        !isBrowsing && k == motion.activeIdx + 1 && connF > 0f -> lerpFloat(0.88f, 1f, easedConn)
                                        else -> baseScale
                                    }
                                    val wg = wordGlowValues[flatIdx].coerceIn(0f, 1f)
                                    val emphasisScale = 1f + 0.13f * wg
                                    val breathLiftY = -1.6.dp.toPx() * wg
                                    val reveal = phraseRevealValues[k].coerceIn(0f, 1f)
                                    val wordGate = if (reveal >= 0.998f) 1f else {
                                        val gStart = 0.38f + (wIdx.toFloat() / wordCountDenom) * 0.42f
                                        DynamicDecelEasing.transform(((reveal - gStart) / (1f - gStart).coerceAtLeast(0.18f)).coerceIn(0f, 1f))
                                    }
                                    val connAlphaBoost = when {
                                        !isBrowsing && k == motion.activeIdx && connF > 0f -> lerpFloat(1f, 0.56f, easedConn)
                                        !isBrowsing && k == motion.activeIdx + 1 && connF > 0f -> lerpFloat(0.56f, 1f, easedConn)
                                        else -> 1f
                                    }
                                    alpha = wordGate * connAlphaBoost
                                    val revealSlideY = if (wordGate < 0.998f) (1f - wordGate) * 11.dp.toPx() else 0f
                                    val revealScale = if (wordGate < 0.998f) (0.92f + 0.08f * wordGate) else 1f
                                    translationX = (phraseOriginLeft + slot.localLeftPx - smoothedCamX.floatValue) + centerSx
                                    translationY = (m.worldY - smoothedCamY.floatValue) + centerSy + railOffsetPx + breathLiftY + revealSlideY
                                    scaleX = phraseScale * emphasisScale * revealScale
                                    scaleY = phraseScale * emphasisScale * revealScale
                                    transformOrigin = TransformOrigin(0.5f, 0.0f)
                                }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSeek(word.startMs)
                                    launchSmoothResume(durationMs = 460)
                                }
                        ) {
                            Text(
                                text = word.text,
                                style = primaryStyle.copy(
                                    fontWeight = wordWeight,
                                    color = if (isWordActive) activeTextColor else Color.White.copy(alpha = wordAlpha)
                                ),
                                softWrap = false,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = isBrowsing,
            enter = fadeIn(tween(180)) + slideInVertically { it / 2 },
            exit = fadeOut(tween(180)) + slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 78.dp)
                .zIndex(15f)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.78f))
                    .border(1.dp, palette.accentEnd.copy(alpha = 0.65f), CircleShape)
                    .pressableScale(pressedScale = 0.95f)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        launchSmoothResume(durationMs = 680)
                    }
                    .padding(horizontal = 16.dp, vertical = 9.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = palette.accentEnd,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Resume Sync",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White
                )
            }
        }
    }
}

private fun buildMeasuredWorldLayout(
    phrases: List<TimelinePhrase>,
    metrics: TimelineMetrics,
    textStyle: TextStyle,
    textMeasurer: TextMeasurer,
    density: Density
): List<MeasuredPhraseNode> {
    val wordGapPx = with(density) { metrics.wordSpacingDp.toPx() }
    val railPadPx = with(density) { 12.dp.toPx() }
    val stepDropPx = with(density) { metrics.stepDropDp.toPx() }
    val connectorPx = with(density) { metrics.connectorSpanDp.toPx() }
    val gapDotStridePx = with(density) { (metrics.ringRadiusDp * 3.1f).coerceIn(36.dp, 48.dp).toPx() }
    val emptyGapTextLayout = textMeasurer.measure(text = "", style = textStyle, maxLines = 1, softWrap = false)

    val dirSign = if (phrases.any { it.isRtl }) -1f else 1f
    val out = ArrayList<MeasuredPhraseNode>(phrases.size)
    var prevExitX = 0f

    phrases.forEachIndexed { idx, phrase ->
        if (phrase.isInstrumentalGap && phrase.words.isNotEmpty()) {
            val beatCount = phrase.words.size
            val spanBetweenDots = gapDotStridePx * (beatCount - 1).coerceAtLeast(1)
            val phraseW = maxOf(spanBetweenDots + railPadPx * 3.2f, with(density) { 118.dp.toPx() })
            val entryX = if (idx == 0) 0f else prevExitX + (dirSign * connectorPx)
            val exitX = entryX + (dirSign * phraseW)
            val worldY = -idx * stepDropPx
            val firstCenter = (phraseW - spanBetweenDots) * 0.5f
            val slots = phrase.words.mapIndexed { wIdx, w ->
                val centerX = firstCenter + wIdx * gapDotStridePx
                MeasuredWordSlot(
                    word = w,
                    localLeftPx = centerX - 12f,
                    widthPx = 24f,
                    heightPx = 0f,
                    centerXPx = centerX,
                    layoutResult = emptyGapTextLayout
                )
            }
            out.add(
                MeasuredPhraseNode(
                    phrase = phrase,
                    words = slots,
                    entryWorldX = entryX,
                    exitWorldX = exitX,
                    worldY = worldY,
                    widthPx = phraseW,
                    maxWordHeightPx = 0f
                )
            )
            prevExitX = exitX
            return@forEachIndexed
        }

        val rawMeasurements = phrase.words.map { w ->
            val res = textMeasurer.measure(
                text = w.text,
                style = textStyle,
                maxLines = 1,
                softWrap = false
            )
            w to res
        }

        val totalWordsW = rawMeasurements.sumOf { it.second.size.width.toDouble() }.toFloat() +
            (wordGapPx * (rawMeasurements.size - 1).coerceAtLeast(0))
        val phraseW = maxOf(totalWordsW + railPadPx * 2f, with(density) { 96.dp.toPx() })
        val entryX = if (idx == 0) 0f else prevExitX + (dirSign * connectorPx)
        val exitX = entryX + (dirSign * phraseW)
        val worldY = -idx * stepDropPx

        val slots = ArrayList<MeasuredWordSlot>(rawMeasurements.size)
        if (phrase.isRtl) {
            var rightCursor = phraseW - railPadPx
            for ((w, res) in rawMeasurements) {
                val wPx = res.size.width.toFloat()
                val hPx = res.size.height.toFloat()
                val left = rightCursor - wPx
                slots.add(
                    MeasuredWordSlot(
                        word = w,
                        localLeftPx = left,
                        widthPx = wPx,
                        heightPx = hPx,
                        centerXPx = left + wPx * 0.5f,
                        layoutResult = res
                    )
                )
                rightCursor = left - wordGapPx
            }
        } else {
            var leftCursor = railPadPx
            for ((w, res) in rawMeasurements) {
                val wPx = res.size.width.toFloat()
                val hPx = res.size.height.toFloat()
                slots.add(
                    MeasuredWordSlot(
                        word = w,
                        localLeftPx = leftCursor,
                        widthPx = wPx,
                        heightPx = hPx,
                        centerXPx = leftCursor + wPx * 0.5f,
                        layoutResult = res
                    )
                )
                leftCursor += wPx + wordGapPx
            }
        }

        val maxH = rawMeasurements.maxOfOrNull { it.second.size.height.toFloat() } ?: with(density) { 32.dp.toPx() }
        out.add(
            MeasuredPhraseNode(
                phrase = phrase,
                words = slots,
                entryWorldX = entryX,
                exitWorldX = exitX,
                worldY = worldY,
                widthPx = phraseW,
                maxWordHeightPx = maxH
            )
        )
        prevExitX = exitX
    }
    return out
}

private fun computeVisiblePhraseRange(
    measuredLayout: List<MeasuredPhraseNode>,
    camWorldX: Float,
    vpWidthPx: Float,
    connectorSpanPx: Float
): IntRange {
    if (measuredLayout.isEmpty()) return 0..0
    val margin = maxOf(vpWidthPx * 0.65f, 260f) + connectorSpanPx
    val minX = camWorldX - vpWidthPx * 0.5f - margin
    val maxX = camWorldX + vpWidthPx * 0.5f + margin
    var firstMatch = -1
    var lastMatch = -1
    for (i in measuredLayout.indices) {
        val m = measuredLayout[i]
        val pMin = minOf(m.entryWorldX, m.exitWorldX)
        val pMax = maxOf(m.entryWorldX, m.exitWorldX)
        if (pMax >= minX && pMin <= maxX) {
            if (firstMatch == -1) firstMatch = i
            lastMatch = i
        }
    }
    if (firstMatch == -1) {
        val fallback = findClosestPhraseAtWorldX(measuredLayout, camWorldX)
        return (fallback - 2).coerceAtLeast(0)..(fallback + 2).coerceAtMost(measuredLayout.lastIndex)
    }
    return (firstMatch - 1).coerceAtLeast(0)..(lastMatch + 1).coerceAtMost(measuredLayout.lastIndex)
}

private fun findClosestPhraseAtWorldX(
    measuredLayout: List<MeasuredPhraseNode>,
    worldX: Float
): Int {
    if (measuredLayout.isEmpty()) return 0
    var bestIdx = 0
    var bestDist = Float.MAX_VALUE
    for (i in measuredLayout.indices) {
        val m = measuredLayout[i]
        val pMin = minOf(m.entryWorldX, m.exitWorldX)
        val pMax = maxOf(m.entryWorldX, m.exitWorldX)
        if (worldX in pMin..pMax) return i
        val dist = minOf(abs(worldX - pMin), abs(worldX - pMax))
        if (dist < bestDist) {
            bestDist = dist
            bestIdx = i
        }
    }
    return bestIdx
}

private fun computeNodeWorldPoint(
    sample: TimelinePlaybackSample,
    active: MeasuredPhraseNode,
    next: MeasuredPhraseNode?
): Offset {
    if (active.words.isEmpty()) return Offset(active.entryWorldX, active.worldY)
    if (sample.isLeadInBeforeStart) {
        val firstDot = active.words.firstOrNull()?.let { minOf(active.entryWorldX, active.exitWorldX) + it.centerXPx }
            ?: active.entryWorldX
        return Offset(firstDot, active.worldY)
    }

    val boxLeft = minOf(active.entryWorldX, active.exitWorldX)
    val endDotX = boxLeft + active.words.last().centerXPx

    if (sample.connectorFraction <= 0f || next == null) {
        val wIdx = sample.activeWordIndex.coerceIn(0, active.words.lastIndex)
        val curSlot = active.words[wIdx]
        val nextSlot = active.words.getOrNull(wIdx + 1)
        val startX = boxLeft + curSlot.centerXPx
        if (nextSlot == null) return Offset(startX, active.worldY)
        val exactWordPos = (sample.phraseRailFraction * active.words.size.toFloat()) - wIdx.toFloat()
        val localF = exactWordPos.coerceIn(0f, 1f)
        val hopFrac = if (localF <= 0.76f) {
            0f
        } else {
            DynamicFluidEasing.transform(((localF - 0.76f) / 0.24f).coerceIn(0f, 1f))
        }
        return Offset(lerpFloat(startX, boxLeft + nextSlot.centerXPx, hopFrac), active.worldY)
    }

    val p0x = active.exitWorldX
    val p0y = active.worldY
    val p3x = next.entryWorldX
    val p3y = next.worldY
    val dx = p3x - p0x
    val c1x = p0x + dx * 0.50f
    val c2x = p3x - dx * 0.50f

    val f = sample.connectorFraction.coerceIn(0f, 1f)
    return when {
        f <= 0.14f -> {
            val u = DynamicFluidEasing.transform((f / 0.14f).coerceIn(0f, 1f))
            Offset(lerpFloat(endDotX, p0x, u), p0y)
        }
        f <= 0.85f -> {
            val u = DynamicFluidEasing.transform(((f - 0.14f) / 0.71f).coerceIn(0f, 1f))
            evaluateCubicBezier(p0x, p0y, c1x, p0y, c2x, p3y, p3x, p3y, u)
        }
        else -> {
            val tailU = DynamicFluidEasing.transform(((f - 0.85f) / 0.15f).coerceIn(0f, 1f))
            val nextBoxLeft = minOf(next.entryWorldX, next.exitWorldX)
            val nextFirstCenter = next.words.firstOrNull()?.let { nextBoxLeft + it.centerXPx } ?: p3x
            Offset(lerpFloat(p3x, nextFirstCenter, tailU), p3y)
        }
    }
}

private fun computeCameraWorldPoint(
    measuredLayout: List<MeasuredPhraseNode>,
    staircaseSpans: List<TimelineStaircaseSpan>,
    sample: TimelinePlaybackSample,
    nodePoint: Offset,
    browsing: Boolean,
    browseWorldX: Float,
    vpWidthPx: Float
): Offset {
    if (browsing) {
        val camY = sampleTimelineStaircaseY(staircaseSpans, browseWorldX)
        return Offset(browseWorldX, camY)
    }

    val idx = sample.activePhraseIndex.coerceIn(0, measuredLayout.lastIndex)
    val cur = measuredLayout[idx]
    val next = measuredLayout.getOrNull(idx + 1)

    val dirSign = if (cur.exitWorldX >= cur.entryWorldX) 1f else -1f
    val anchorCenterX: Float
    val activeWidthPx: Float
    if (sample.connectorFraction <= 0f || next == null) {
        anchorCenterX = (cur.entryWorldX + cur.exitWorldX) * 0.5f
        activeWidthPx = cur.widthPx
    } else {
        val curCenter = (cur.entryWorldX + cur.exitWorldX) * 0.5f
        val nextCenter = (next.entryWorldX + next.exitWorldX) * 0.5f
        val eased = DynamicFluidEasing.transform(sample.connectorFraction.coerceIn(0f, 1f))
        anchorCenterX = lerpFloat(curCenter, nextCenter, eased)
        activeWidthPx = lerpFloat(cur.widthPx, next.widthPx, eased)
    }

    val followWeight = if (activeWidthPx > vpWidthPx * 0.62f) {
        0.88f
    } else {
        (activeWidthPx / (vpWidthPx * 0.62f)).coerceIn(0.45f, 0.88f)
    }
    val leadOffsetPx = dirSign * vpWidthPx * 0.04f
    val camX = lerpFloat(anchorCenterX, nodePoint.x + leadOffsetPx, followWeight)
    return Offset(camX, nodePoint.y)
}

private fun evaluateCubicBezier(
    p0x: Float, p0y: Float,
    c1x: Float, c1y: Float,
    c2x: Float, c2y: Float,
    p3x: Float, p3y: Float,
    t: Float
): Offset {
    val u = 1f - t
    val tt = t * t
    val uu = u * u
    val uuu = uu * u
    val ttt = tt * t
    val x = uuu * p0x + 3f * uu * t * c1x + 3f * u * tt * c2x + ttt * p3x
    val y = uuu * p0y + 3f * uu * t * c1y + 3f * u * tt * c2y + ttt * p3y
    return Offset(x, y)
}

private fun appendCubicSubPath(
    path: Path,
    p0x: Float, p0y: Float,
    c1x: Float, c1y: Float,
    c2x: Float, c2y: Float,
    p3x: Float, p3y: Float,
    t: Float
) {
    val ax = lerpFloat(p0x, c1x, t)
    val ay = lerpFloat(p0y, c1y, t)
    val bx = lerpFloat(c1x, c2x, t)
    val by = lerpFloat(c1y, c2y, t)
    val cx = lerpFloat(c2x, p3x, t)
    val cy = lerpFloat(c2y, p3y, t)
    val dx = lerpFloat(ax, bx, t)
    val dy = lerpFloat(ay, by, t)
    val ex = lerpFloat(bx, cx, t)
    val ey = lerpFloat(by, cy, t)
    val fx = lerpFloat(dx, ex, t)
    val fy = lerpFloat(dy, ey, t)
    path.cubicTo(ax, ay, dx, dy, fx, fy)
}

private fun lerpFloat(a: Float, b: Float, t: Float): Float = a + (b - a) * t

@Composable
private fun TimelineUnsyncedPlainList(
    lines: List<ObsidianLyricLine>,
    metrics: TimelineMetrics,
    modifier: Modifier = Modifier
) {
    val cleanLines = remember(lines) {
        lines.map { it.text.trim() }
            .filter { it.isNotBlank() && it != ". . ." && it != "..." }
    }
    LazyColumn(
        contentPadding = PaddingValues(
            top = metrics.topClearanceDp + 16.dp,
            bottom = metrics.bottomClearanceDp + 36.dp,
            start = metrics.edgePaddingDp,
            end = metrics.edgePaddingDp
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier.fillMaxSize()
    ) {
        itemsIndexed(cleanLines) { _, text ->
            Text(
                text = text,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontFamily = ObsidianDisplayFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    lineHeight = 32.sp
                ),
                color = Color.White.copy(alpha = 0.92f)
            )
        }
    }
}

@Composable
private fun TimelineEmptyState(
    isLoading: Boolean,
    syncedEnabled: Boolean,
    palette: TimelinePalette,
    modifier: Modifier = Modifier
) {
    Column(
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(CircleShape)
                .background(palette.accentEnd)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = when {
                isLoading -> "Loading Lyrics"
                !syncedEnabled -> "Synced Lyrics Disabled"
                else -> "No Lyrics Found"
            },
            style = MaterialTheme.typography.headlineSmall.copy(
                fontFamily = ObsidianDisplayFontFamily,
                fontWeight = FontWeight.Bold
            ),
            color = Color.White,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = when {
                isLoading -> "Searching across providers..."
                !syncedEnabled -> "Enable Synced Lyrics in settings"
                else -> "Try switching providers below"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.65f),
            textAlign = TextAlign.Center
        )
    }
}
