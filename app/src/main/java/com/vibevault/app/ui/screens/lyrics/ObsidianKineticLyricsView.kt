package com.vibevault.app.ui.screens.lyrics

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vibevault.app.data.lyrics.LyricLineLookup
import com.vibevault.app.data.lyrics.LyricsProviderState
import com.vibevault.app.data.lyrics.ObsidianLyricLine
import com.vibevault.app.data.lyrics.ObsidianLyricsSource
import com.vibevault.app.ui.components.LyricsProviderPill
import com.vibevault.app.ui.obsidian.ObsidianDisplayFontFamily
import com.vibevault.app.ui.obsidian.backdropSource
import com.vibevault.app.ui.obsidian.pressableScale
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

private val KINETIC_SCROLL_EASING = CubicBezierEasing(0.32f, 0.0f, 0.16f, 1.0f)
private const val KINETIC_SETTLE_MS = 460
private const val KINETIC_STAGGER_STEPS = 4
private const val KINETIC_STAGGER_FRACTION = 0.06f
private const val KINETIC_SCROLL_LEAD_MIN_MS = 280L
private const val KINETIC_SCROLL_LEAD_MAX_MS = 460L

private val KINETIC_BLUR_LEVELS = arrayOf(0.dp, 2.2.dp, 3.6.dp, 5.2.dp)

private class KineticScrollRun(
    val id: Int,
    val delta: Float,
    val durationMs: Int
) {
    val spanMs: Float get() = durationMs * (1f + KINETIC_STAGGER_FRACTION * KINETIC_STAGGER_STEPS)
}

@Immutable
private data class KineticLayoutMetrics(
    val isLandscape: Boolean,
    val maxCharsPerRow: Int,
    val primaryFontSize: TextUnit,
    val primaryLineHeight: TextUnit,
    val connectorFontSize: TextUnit,
    val strokeWidthDp: Dp,
    val maxStageWidthDp: Dp,
    val topClearanceDp: Dp,
    val bottomClearanceDp: Dp,
    val horizontalPadDp: Dp,
    val rowSpacingDp: Dp,
    val wordSpacingDp: Dp,
    val cursorHeightDp: Dp
)

@Immutable
data class KineticDiscGeometry(
    val isLandscape: Boolean,
    val diameterDp: Dp,
    val minDiameterDp: Dp,
    val maxDiameterDp: Dp,
    val startXDp: Dp,
    val topYDp: Dp,
    val centerXDp: Dp,
    val centerYDp: Dp,
    val leftPaneWidthDp: Dp,
    val stageStartXDp: Dp,
    val stageWidthDp: Dp,
    val topClearanceDp: Dp,
    val bottomClearanceDp: Dp
)

private enum class KineticStageKind { WARMING, EMPTY, READY }

@Immutable
private data class KineticStageSnapshot(
    val transitionId: String,
    val kind: KineticStageKind,
    val lyrics: List<ObsidianLyricLine>,
    val isTimelineSynced: Boolean,
    val isLoading: Boolean
)

fun resolveKineticDiscGeometry(
    screenWidthDp: Dp,
    screenHeightDp: Dp,
    statusTopDp: Dp,
    navBottomDp: Dp,
    safeStartDp: Dp = 0.dp,
    safeEndDp: Dp = 0.dp,
    activeBlockHeightDp: Dp = 120.dp
): KineticDiscGeometry {
    val metrics = resolveKineticMetrics(screenWidthDp, screenHeightDp, statusTopDp, navBottomDp)
    val usableHeightDp = (screenHeightDp - metrics.topClearanceDp - metrics.bottomClearanceDp).coerceAtLeast(180.dp)

    return if (metrics.isLandscape) {
        val safeWidth = (screenWidthDp - safeStartDp - safeEndDp).coerceAtLeast(300.dp)
        val leftPaneW = (safeWidth * 0.41f).coerceAtLeast(180.dp)
        val vertAvail = (screenHeightDp - statusTopDp - navBottomDp - 64.dp).coerceAtLeast(160.dp)
        val minD = minOf(leftPaneW * 0.78f, vertAvail * 0.74f).coerceIn(160.dp, 260.dp)
        val maxD = minOf(leftPaneW * 0.86f, vertAvail * 0.84f).coerceIn(180.dp, 380.dp)
        val diameter = maxD
        val centerX = safeStartDp + leftPaneW * 0.50f
        val topBand = maxOf(statusTopDp + 44.dp, 54.dp)
        val centerY = topBand + ((screenHeightDp - topBand - navBottomDp) * 0.50f)
        val stageStart = safeStartDp + leftPaneW + 8.dp
        val stageW = (screenWidthDp - stageStart - safeEndDp).coerceAtLeast(200.dp)
        KineticDiscGeometry(
            isLandscape = true,
            diameterDp = diameter,
            minDiameterDp = minD,
            maxDiameterDp = maxD,
            startXDp = centerX - diameter * 0.5f,
            topYDp = centerY - diameter * 0.5f,
            centerXDp = centerX,
            centerYDp = centerY,
            leftPaneWidthDp = leftPaneW,
            stageStartXDp = stageStart,
            stageWidthDp = stageW,
            topClearanceDp = metrics.topClearanceDp,
            bottomClearanceDp = metrics.bottomClearanceDp
        )
    } else {
        val minD = minOf(screenWidthDp * 0.70f, usableHeightDp * 0.36f).coerceIn(195.dp, 270.dp)
        val maxD = minOf(screenWidthDp * 0.88f, usableHeightDp * 0.52f).coerceIn(220.dp, 430.dp)
        val diameter = (activeBlockHeightDp + 86.dp).coerceIn(minD, maxD)
        val centerX = screenWidthDp * 0.50f
        val centerY = metrics.topClearanceDp + (usableHeightDp * 0.50f)
        KineticDiscGeometry(
            isLandscape = false,
            diameterDp = diameter,
            minDiameterDp = minD,
            maxDiameterDp = maxD,
            startXDp = centerX - diameter * 0.5f,
            topYDp = centerY - diameter * 0.5f,
            centerXDp = centerX,
            centerYDp = centerY,
            leftPaneWidthDp = screenWidthDp,
            stageStartXDp = 0.dp,
            stageWidthDp = screenWidthDp,
            topClearanceDp = metrics.topClearanceDp,
            bottomClearanceDp = metrics.bottomClearanceDp
        )
    }
}

@Composable
fun ObsidianKineticLyricsView(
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
    openProgressProvider: () -> Float = { 1f },
    modifier: Modifier = Modifier
) {
    val effectiveHazeState = hazeState ?: remember { HazeState() }
    var isProviderMenuExpanded by remember { mutableStateOf(false) }

    val palette = rememberAnimatedKineticPalette(artworkUri)

    val lyricsSignature = remember(lyrics, displaySource, syncedLyrics) {
        if (lyrics.isEmpty()) "kinetic_empty_$syncedLyrics"
        else {
            val hasWordTimings = lyrics.any { it.words.isNotEmpty() && !it.wordsAreSynthetic }
            "${displaySource?.id}_${syncedLyrics}_${hasWordTimings}_${lyrics.size}_${lyrics.firstOrNull()?.startTimeMs}_${lyrics.firstOrNull()?.text}"
        }
    }
    val effectiveTrackId = trackKey?.takeIf { it.isNotBlank() } ?: artworkUri ?: lyricsSignature

    val isTimelineSynced = remember(lyrics, syncedLyrics) {
        syncedLyrics && KineticLyricsPlanner.isLyricsTimelineSynced(lyrics)
    }
    val hasUnavailableText = remember(lyrics) {
        KineticLyricsPlanner.isPlaceholderOrUnavailable(lyrics)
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
            !hasUnavailableText && lyrics.isNotEmpty() -> KineticStageSnapshot(
                transitionId = "${effectiveTrackId}|$lyricsSignature",
                kind = KineticStageKind.READY,
                lyrics = lyrics,
                isTimelineSynced = isTimelineSynced,
                isLoading = false
            )
            debouncedEmptyShow -> KineticStageSnapshot(
                transitionId = "${effectiveTrackId}|empty|$isStillLoading",
                kind = KineticStageKind.EMPTY,
                lyrics = emptyList(),
                isTimelineSynced = false,
                isLoading = isStillLoading
            )
            else -> KineticStageSnapshot(
                transitionId = "${effectiveTrackId}|warming",
                kind = KineticStageKind.WARMING,
                lyrics = emptyList(),
                isTimelineSynced = false,
                isLoading = true
            )
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val layoutDir = LocalLayoutDirection.current
        val horizontalSafe = WindowInsets.displayCutout.union(WindowInsets.navigationBars)
            .only(WindowInsetsSides.Horizontal)
            .asPaddingValues()
        val safeStart = horizontalSafe.calculateStartPadding(layoutDir)
        val safeEnd = horizontalSafe.calculateEndPadding(layoutDir)

        val statusTopDp = WindowInsets.statusBars.union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Top)
            .asPaddingValues()
            .calculateTopPadding()
        val navBottomDp = WindowInsets.navigationBars
            .only(WindowInsetsSides.Bottom)
            .asPaddingValues()
            .calculateBottomPadding()

        val metrics = remember(maxWidth, maxHeight, statusTopDp, navBottomDp) {
            resolveKineticMetrics(maxWidth, maxHeight, statusTopDp, navBottomDp)
        }

        var activeBlockHeightDp by remember(effectiveTrackId) { mutableStateOf(120.dp) }
        val targetGeo = remember(maxWidth, maxHeight, statusTopDp, navBottomDp, safeStart, safeEnd, activeBlockHeightDp) {
            resolveKineticDiscGeometry(
                screenWidthDp = maxWidth,
                screenHeightDp = maxHeight,
                statusTopDp = statusTopDp,
                navBottomDp = navBottomDp,
                safeStartDp = safeStart,
                safeEndDp = safeEnd,
                activeBlockHeightDp = activeBlockHeightDp
            )
        }

        val animDiscDiameterDp by animateDpAsState(
            targetValue = targetGeo.diameterDp,
            animationSpec = tween(durationMillis = KINETIC_SETTLE_MS, easing = KINETIC_SCROLL_EASING),
            label = "kinetic_disc_diameter"
        )
        val animCenterYDp by animateDpAsState(
            targetValue = targetGeo.centerYDp,
            animationSpec = tween(durationMillis = KINETIC_SETTLE_MS, easing = KINETIC_SCROLL_EASING),
            label = "kinetic_disc_center_y"
        )

        val kineticBoxHeight = maxHeight
        val stageFocalYDp = if (targetGeo.isLandscape) {
            metrics.topClearanceDp + ((kineticBoxHeight - metrics.topClearanceDp - metrics.bottomClearanceDp).coerceAtLeast(180.dp) * 0.50f)
        } else {
            animCenterYDp
        }

        // Ambient kinetic wash backdrop
        Box(
            modifier = Modifier
                .fillMaxSize()
                .backdropSource(effectiveHazeState)
                .background(palette.backdropTint.copy(alpha = 0.72f))
                .drawBehind {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                palette.secondaryGlow.copy(alpha = 0.34f),
                                palette.backdropTint.copy(alpha = 0.84f),
                                Color(0xFF040507).copy(alpha = 0.96f)
                            ),
                            center = Offset(size.width * 0.5f, size.height * 0.45f),
                            radius = size.maxDimension * 0.78f
                        )
                    )
                }
        )

        KineticArtworkDiscBackdrop(
            artworkUri = artworkUri,
            isPlaying = isPlaying,
            lyricsBlur = lyricsBlur,
            palette = palette,
            discDiameterDp = animDiscDiameterDp,
            centerXDp = targetGeo.centerXDp,
            centerYDp = animCenterYDp,
            dimForPlainReading = !isTimelineSynced && !hasUnavailableText && lyrics.isNotEmpty(),
            openProgressProvider = openProgressProvider
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .offset(x = targetGeo.stageStartXDp)
                .width(targetGeo.stageWidthDp)
        ) {
            AnimatedContent(
                targetState = stageTarget,
                contentKey = { it.transitionId },
                transitionSpec = {
                    val enter = fadeIn(tween(durationMillis = 440, delayMillis = 120, easing = KINETIC_SCROLL_EASING)) +
                        slideInVertically(tween(durationMillis = 540, delayMillis = 120, easing = KINETIC_SCROLL_EASING)) { h ->
                            (h * 0.34f).roundToInt()
                        }
                    val exit = fadeOut(tween(durationMillis = 290, easing = KINETIC_SCROLL_EASING)) +
                        slideOutVertically(tween(durationMillis = 400, easing = KINETIC_SCROLL_EASING)) { h ->
                            -(h * 0.34f).roundToInt()
                        }
                    enter togetherWith exit using SizeTransform(clip = false)
                },
                label = "kinetic_track_lyrics_transition"
            ) { stage ->
                when (stage.kind) {
                    KineticStageKind.WARMING -> Box(Modifier.fillMaxSize())
                    KineticStageKind.EMPTY -> KineticEmptyState(
                        isLoading = stage.isLoading,
                        syncedEnabled = syncedLyrics,
                        accent = palette.accent,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp)
                    )
                    KineticStageKind.READY -> {
                        if (!stage.isTimelineSynced) {
                            KineticUnsyncedDynamicStyleList(
                                lines = stage.lyrics,
                                isLandscape = targetGeo.isLandscape,
                                isTablet = metrics.maxStageWidthDp >= 600.dp,
                                metrics = metrics,
                                statusTopDp = statusTopDp,
                                navBottomDp = navBottomDp,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            val stageBlocks = remember(stage.lyrics, metrics.maxCharsPerRow, stage.isTimelineSynced) {
                                KineticLyricsPlanner.buildBlocks(
                                    lines = stage.lyrics,
                                    maxCharsPerRow = metrics.maxCharsPerRow,
                                    isSyncedTimeline = stage.isTimelineSynced
                                )
                            }
                            if (stageBlocks.isEmpty()) {
                                KineticEmptyState(
                                    isLoading = false,
                                    syncedEnabled = syncedLyrics,
                                    accent = palette.accent,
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
                                KineticStageList(
                                    blocks = stageBlocks,
                                    clockProvider = { stageClock.longValue },
                                    isPlaying = isPlaying,
                                    isTimelineSynced = stage.isTimelineSynced,
                                    lyricsBlur = lyricsBlur,
                                    palette = palette,
                                    metrics = metrics,
                                    viewportHeightDp = kineticBoxHeight,
                                    focalCenterYDp = stageFocalYDp,
                                    discDiameterDp = animDiscDiameterDp,
                                    enableDiscExclusion = !targetGeo.isLandscape,
                                    activeBlockHeightDp = activeBlockHeightDp,
                                    onActiveBlockHeightChanged = { measuredDp ->
                                        if (!targetGeo.isLandscape && abs(measuredDp.value - activeBlockHeightDp.value) > 2f) {
                                            activeBlockHeightDp = measuredDp
                                        }
                                    },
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
private fun KineticArtworkDiscBackdrop(
    artworkUri: String?,
    isPlaying: Boolean,
    lyricsBlur: Boolean,
    palette: KineticPalette,
    discDiameterDp: Dp,
    centerXDp: Dp,
    centerYDp: Dp,
    dimForPlainReading: Boolean = false,
    openProgressProvider: () -> Float
) {
    val density = LocalDensity.current

    var discRotationDeg by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nowNanos ->
                if (lastNanos != 0L) {
                    val dtSec = ((nowNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    discRotationDeg = (discRotationDeg + dtSec * 12f) % 360f
                }
                lastNanos = nowNanos
            }
        }
    }

    var displayedArtUri by remember { mutableStateOf(artworkUri) }
    var outgoingArtUri by remember { mutableStateOf<String?>(null) }
    val trackMorph = remember { Animatable(1f) }

    LaunchedEffect(artworkUri) {
        if (artworkUri == displayedArtUri) return@LaunchedEffect
        if (openProgressProvider() < 0.35f) {
            outgoingArtUri = null
            displayedArtUri = artworkUri
            trackMorph.snapTo(1f)
            return@LaunchedEffect
        }
        outgoingArtUri = displayedArtUri
        displayedArtUri = artworkUri
        trackMorph.snapTo(0f)
        trackMorph.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 720, easing = KINETIC_SCROLL_EASING)
        )
        outgoingArtUri = null
    }

    val centerXPx = with(density) { centerXDp.toPx() }
    val centerYPx = with(density) { centerYDp.toPx() }
    val diameterPx = with(density) { discDiameterDp.toPx() }
    val haloDiameterDp = discDiameterDp * 1.24f
    val haloDiameterPx = with(density) { haloDiameterDp.toPx() }

    val plainReadingDim by animateFloatAsState(
        targetValue = if (dimForPlainReading) 0.44f else 1f,
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "kinetic_plain_disc_dim"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = ((openProgressProvider() - 0.52f) / 0.26f).coerceIn(0f, 1f) * plainReadingDim
            }
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset {
                    IntOffset(
                        (centerXPx - haloDiameterPx / 2f).roundToInt(),
                        (centerYPx - haloDiameterPx / 2f).roundToInt()
                    )
                }
                .size(haloDiameterDp)
                .drawBehind {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                palette.accent.copy(alpha = 0.28f),
                                palette.secondaryGlow.copy(alpha = 0.16f),
                                Color.Transparent
                            ),
                            center = center,
                            radius = size.minDimension * 0.50f
                        )
                    )
                }
        )

        val discContainerModifier = Modifier
            .align(Alignment.TopStart)
            .offset {
                IntOffset(
                    (centerXPx - diameterPx / 2f).roundToInt(),
                    (centerYPx - diameterPx / 2f).roundToInt()
                )
            }
            .size(discDiameterDp)

        val t = trackMorph.value
        val outUri = outgoingArtUri
        if (outUri != null && t < 0.48f) {
            val outFrac = (t / 0.48f).coerceIn(0f, 1f)
            val outScale = (1f - EaseIn.transform(outFrac)).coerceIn(0f, 1f)
            val outAlpha = (1f - ((outFrac - 0.35f) / 0.65f).coerceIn(0f, 1f))
            KineticDiscLayer(
                artworkUri = outUri,
                rotationDeg = discRotationDeg,
                layerScale = outScale,
                layerAlpha = outAlpha,
                lyricsBlur = lyricsBlur,
                palette = palette,
                modifier = discContainerModifier
            )
        }

        val inFrac = ((t - 0.34f) / 0.66f).coerceIn(0f, 1f)
        val inScale = if (outgoingArtUri == null && t >= 0.999f) 1f else FastOutSlowInEasing.transform(inFrac)
        val inAlpha = if (outgoingArtUri == null && t >= 0.999f) 1f else (inFrac / 0.28f).coerceIn(0f, 1f)
        KineticDiscLayer(
            artworkUri = displayedArtUri,
            rotationDeg = discRotationDeg,
            layerScale = inScale,
            layerAlpha = inAlpha,
            lyricsBlur = lyricsBlur,
            palette = palette,
            modifier = discContainerModifier
        )
    }
}

@Composable
private fun KineticDiscLayer(
    artworkUri: String?,
    rotationDeg: Float,
    layerScale: Float,
    layerAlpha: Float,
    lyricsBlur: Boolean,
    palette: KineticPalette,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val discBlurModifier = if (lyricsBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Modifier.blur(8.dp, BlurredEdgeTreatment.Unbounded)
    } else {
        Modifier
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.graphicsLayer {
            scaleX = layerScale
            scaleY = layerScale
            alpha = layerAlpha
            transformOrigin = TransformOrigin(0.5f, 0.5f)
        }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.radialGradient(
                            0.00f to Color.Black,
                            0.62f to Color.Black,
                            0.86f to Color.Black.copy(alpha = 0.46f),
                            1.00f to Color.Transparent,
                            center = center,
                            radius = size.minDimension * 0.50f
                        ),
                        blendMode = BlendMode.DstIn
                    )
                }
        ) {
            if (!artworkUri.isNullOrBlank()) {
                AsyncImage(
                    model = remember(artworkUri) {
                        ImageRequest.Builder(context)
                            .data(artworkUri)
                            .crossfade(false)
                            .build()
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            rotationZ = rotationDeg
                            scaleX = 1.04f
                            scaleY = 1.04f
                        }
                        .then(discBlurModifier)
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.radialGradient(
                                colors = listOf(palette.accent.copy(alpha = 0.42f), palette.secondaryGlow.copy(alpha = 0.25f), Color.Transparent)
                            )
                        )
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.34f))
            )
        }
    }
}

@Composable
private fun KineticStageList(
    blocks: List<KineticLyricsBlock>,
    clockProvider: () -> Long,
    isPlaying: Boolean,
    isTimelineSynced: Boolean,
    lyricsBlur: Boolean,
    palette: KineticPalette,
    metrics: KineticLayoutMetrics,
    viewportHeightDp: Dp,
    focalCenterYDp: Dp,
    discDiameterDp: Dp,
    enableDiscExclusion: Boolean,
    activeBlockHeightDp: Dp,
    onActiveBlockHeightChanged: (Dp) -> Unit,
    statusTopDp: Dp,
    navBottomDp: Dp,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val blockLookup = remember(blocks) {
        LyricLineLookup(lines = blocks, startTimeMsOf = { it.startTimeMs })
    }

    val activeBlockIdx by remember(blocks, blockLookup, isTimelineSynced) {
        derivedStateOf {
            if (!isTimelineSynced) -1 else blockLookup.activeIndexAt(clockProvider())
        }
    }

    val leadBlockIdx by remember(blocks, blockLookup, isTimelineSynced) {
        derivedStateOf {
            if (!isTimelineSynced) -1
            else {
                val now = clockProvider()
                val lead = computeScrollLeadMs(blocks, now)
                blockLookup.activeIndexAt(now + lead)
            }
        }
    }
    val focusBlockIdx = if (leadBlockIdx >= 0) leadBlockIdx else activeBlockIdx

    var browsingByDrag by remember(blocks) { mutableStateOf(false) }
    LaunchedEffect(listState, isTimelineSynced) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start && isTimelineSynced) {
                browsingByDrag = true
            }
        }
    }
    LaunchedEffect(browsingByDrag, listState.isScrollInProgress, isPlaying) {
        if (isPlaying && browsingByDrag && !listState.isScrollInProgress) {
            delay(4_500L)
            browsingByDrag = false
        }
    }

    var scrollRun by remember(blocks) { mutableStateOf(KineticScrollRun(0, 0f, KINETIC_SETTLE_MS)) }
    val scrollSince = remember(blocks) { mutableFloatStateOf(0f) }

    LaunchedEffect(scrollRun.id) {
        if (scrollRun.id == 0) return@LaunchedEffect
        animate(
            initialValue = 0f,
            targetValue = scrollRun.spanMs,
            animationSpec = tween(scrollRun.spanMs.toInt(), easing = LinearEasing)
        ) { value, _ ->
            scrollSince.floatValue = value
        }
    }

    val circleCenterPx = with(density) { focalCenterYDp.toPx() }
    var placed by remember(blocks) { mutableStateOf(false) }

    fun computeCenterDeltaPx(item: LazyListItemInfo): Float {
        val containerTop = item.offset - listState.layoutInfo.viewportStartOffset
        return (containerTop + item.size * 0.5f) - circleCenterPx
    }

    LaunchedEffect(focusBlockIdx, browsingByDrag) {
        if (!isTimelineSynced || browsingByDrag || focusBlockIdx !in blocks.indices) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.viewportSize.height }.first { it > 0 }

        var visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusBlockIdx }
        if (!placed) {
            val preIdx = (focusBlockIdx - 1).coerceAtLeast(0)
            listState.scrollToItem(preIdx, scrollOffset = 0)
            placed = true
            visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusBlockIdx }
            if (visible != null) {
                val delta = computeCenterDeltaPx(visible)
                if (abs(delta) > 1.5f) listState.scrollBy(delta)
            }
            return@LaunchedEffect
        }

        if (visible != null) {
            val delta = computeCenterDeltaPx(visible)
            if (abs(delta) > 1.5f) {
                val span = computeScrollLeadMs(blocks, clockProvider()).toInt()
                scrollSince.floatValue = 0f
                scrollRun = KineticScrollRun(scrollRun.id + 1, delta, span)
                listState.animateScrollBy(
                    value = delta,
                    animationSpec = tween(durationMillis = span, easing = KINETIC_SCROLL_EASING)
                )
            }
        } else {
            val preIdx = (focusBlockIdx - 1).coerceAtLeast(0)
            listState.animateScrollToItem(preIdx, scrollOffset = 0)
            val itemNow = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusBlockIdx }
            if (itemNow != null) {
                val delta = computeCenterDeltaPx(itemNow)
                if (abs(delta) > 1.5f) {
                    val span = 260
                    scrollSince.floatValue = 0f
                    scrollRun = KineticScrollRun(scrollRun.id + 1, delta, span)
                    listState.animateScrollBy(
                        value = delta,
                        animationSpec = tween(durationMillis = span, easing = KINETIC_SCROLL_EASING)
                    )
                }
            }
        }

        val settled = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusBlockIdx }
        if (settled != null) {
            val residual = computeCenterDeltaPx(settled)
            if (abs(residual) > 16f) {
                listState.animateScrollBy(
                    value = residual,
                    animationSpec = tween(durationMillis = 180, easing = KINETIC_SCROLL_EASING)
                )
            }
        }
    }

    val blockSpacingDp = if (metrics.isLandscape) 24.dp else 28.dp
    val topPadDp = maxOf(metrics.topClearanceDp, focalCenterYDp - 26.dp)
    val bottomPadDp = maxOf(metrics.bottomClearanceDp + 24.dp, viewportHeightDp - focalCenterYDp + 20.dp)

    val rawExtraPushDp = if (enableDiscExclusion) {
        (discDiameterDp * 0.5f + 14.dp - (activeBlockHeightDp * 0.5f + blockSpacingDp))
            .coerceIn(0.dp, minOf(56.dp, discDiameterDp * 0.42f))
    } else 0.dp
    val extraPushPx by animateFloatAsState(
        targetValue = if (browsingByDrag || !isTimelineSynced || focusBlockIdx < 0) 0f else with(density) { rawExtraPushDp.toPx() },
        animationSpec = tween(durationMillis = KINETIC_SETTLE_MS, easing = KINETIC_SCROLL_EASING),
        label = "kinetic_extra_push"
    )
    val refFocus = if (focusBlockIdx >= 0) focusBlockIdx else activeBlockIdx
    val sharedTextMeasurer = rememberTextMeasurer()

    BoxWithConstraints(modifier = modifier) {
        val stageMaxRowWidthDp = (minOf(maxWidth - metrics.horizontalPadDp * 2, metrics.maxStageWidthDp) - 16.dp)
            .coerceAtLeast(160.dp)
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                top = topPadDp,
                bottom = bottomPadDp,
                start = metrics.horizontalPadDp,
                end = metrics.horizontalPadDp
            ),
            verticalArrangement = Arrangement.spacedBy(blockSpacingDp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .kineticSystemBarSafeMask(
                    topOpaqueStartDp = statusTopDp + 34.dp,
                    topOpaqueFullDp = metrics.topClearanceDp + 64.dp,
                    bottomOpaqueFullDp = metrics.bottomClearanceDp + 68.dp,
                    bottomOpaqueEndDp = navBottomDp + 36.dp
                )
        ) {
            itemsIndexed(
                items = blocks,
                key = { idx, item -> "${idx}_${item.startTimeMs}_${if (item.isInstrumentalGap) "gap" else item.rawText.hashCode()}" }
            ) { index, block ->
                val isWordActive = isTimelineSynced && index == activeBlockIdx
                val isFocused = isTimelineSynced && index == refFocus
                val distance = if (refFocus < 0) 1 else abs(index - refFocus)
                val isUpcoming = refFocus < 0 || index > refFocus

                val repelTarget = when {
                    browsingByDrag || !isTimelineSynced || refFocus < 0 -> 0f
                    index < refFocus -> -1f
                    index > refFocus -> 1f
                    else -> 0f
                }
                val repelFactor by animateFloatAsState(
                    targetValue = repelTarget,
                    animationSpec = tween(durationMillis = KINETIC_SETTLE_MS, easing = KINETIC_SCROLL_EASING),
                    label = "kinetic_repel_factor"
                )

                val stepBehind = if (scrollRun.delta >= 0f) (index - focusBlockIdx + 1) else (focusBlockIdx - index + 1)
                val staggerDelay = stepBehind.coerceIn(0, KINETIC_STAGGER_STEPS) * KINETIC_STAGGER_FRACTION * scrollRun.durationMs

                val cascadeModifier = Modifier.graphicsLayer {
                    val cascadeY = if (staggerDelay <= 0f || browsingByDrag) {
                        0f
                    } else {
                        val elapsed = scrollSince.floatValue
                        scrollRun.delta * (
                            KINETIC_SCROLL_EASING.transform((elapsed / scrollRun.durationMs).coerceIn(0f, 1f)) -
                                KINETIC_SCROLL_EASING.transform(((elapsed - staggerDelay) / scrollRun.durationMs).coerceIn(0f, 1f))
                            )
                    }
                    translationY = cascadeY + (repelFactor * extraPushPx)
                }

                if (block.isInstrumentalGap) {
                    KineticInstrumentalBreakRow(
                        block = block,
                        isActive = isWordActive,
                        isFocused = isFocused,
                        isBrowsing = browsingByDrag,
                        clockProvider = clockProvider,
                        palette = palette,
                        cascadeModifier = cascadeModifier,
                        onHeightMeasured = { px ->
                            if (isFocused) onActiveBlockHeightChanged(with(density) { px.toDp() })
                        },
                        onClick = {
                            if (isTimelineSynced) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                browsingByDrag = false
                                onSeek(block.startTimeMs)
                            }
                        }
                    )
                } else {
                    KineticPhraseBlock(
                        block = block,
                        isFocused = isFocused,
                        isWordActive = isWordActive,
                        distance = distance,
                        isUpcoming = isUpcoming,
                        isBrowsing = browsingByDrag,
                        isSyncedTimeline = isTimelineSynced,
                        lyricsBlur = lyricsBlur,
                        clockProvider = clockProvider,
                        palette = palette,
                        metrics = metrics,
                        stageMaxRowWidthDp = stageMaxRowWidthDp,
                        textMeasurer = sharedTextMeasurer,
                        cascadeModifier = cascadeModifier,
                        onHeightMeasured = { px ->
                            if (isFocused) onActiveBlockHeightChanged(with(density) { px.toDp() })
                        },
                        onClick = {
                            if (isTimelineSynced) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                browsingByDrag = false
                                onSeek(block.startTimeMs)
                            }
                        }
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = browsingByDrag && isTimelineSynced && activeBlockIdx >= 0,
            enter = fadeIn(tween(200)) + slideInVertically { it / 2 },
            exit = fadeOut(tween(180)) + slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 84.dp)
                .zIndex(15f)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.78f))
                    .border(1.dp, palette.accent.copy(alpha = 0.62f), CircleShape)
                    .pressableScale(pressedScale = 0.95f)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        browsingByDrag = false
                        scope.launch {
                            val targetIdx = if (activeBlockIdx in blocks.indices) activeBlockIdx else focusBlockIdx
                            if (targetIdx in blocks.indices) {
                                val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIdx }
                                if (visible != null) {
                                    val delta = computeCenterDeltaPx(visible)
                                    scrollSince.floatValue = 0f
                                    scrollRun = KineticScrollRun(scrollRun.id + 1, delta, KINETIC_SETTLE_MS)
                                    listState.animateScrollBy(
                                        delta,
                                        animationSpec = tween(KINETIC_SETTLE_MS, easing = KINETIC_SCROLL_EASING)
                                    )
                                } else {
                                    listState.animateScrollToItem(targetIdx)
                                }
                            }
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 9.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = palette.accent,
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

@Composable
private fun KineticUnsyncedDynamicStyleList(
    lines: List<ObsidianLyricLine>,
    isLandscape: Boolean,
    isTablet: Boolean,
    metrics: KineticLayoutMetrics,
    statusTopDp: Dp,
    navBottomDp: Dp,
    modifier: Modifier = Modifier
) {
    val cleanLines = remember(lines) {
        lines.map { it.text.trim() }
            .filter { it.isNotBlank() && it != ". . ." && it != "..." }
    }
    val fontSize = when {
        isTablet -> 31.sp
        isLandscape -> 24.sp
        else -> 28.sp
    }
    val lineHeight = fontSize * 1.36f
    val baseLayoutDirection = LocalLayoutDirection.current

    LazyColumn(
        contentPadding = PaddingValues(
            top = metrics.topClearanceDp + 16.dp,
            bottom = metrics.bottomClearanceDp + 36.dp,
            start = if (isLandscape) 12.dp else 26.dp,
            end = if (isLandscape) 16.dp else 26.dp
        ),
        verticalArrangement = Arrangement.spacedBy(if (isLandscape) 14.dp else 18.dp),
        modifier = modifier
            .fillMaxSize()
            .kineticSystemBarSafeMask(
                topOpaqueStartDp = statusTopDp + 34.dp,
                topOpaqueFullDp = metrics.topClearanceDp + 44.dp,
                bottomOpaqueFullDp = metrics.bottomClearanceDp + 48.dp,
                bottomOpaqueEndDp = navBottomDp + 32.dp
            )
    ) {
        itemsIndexed(
            items = cleanLines,
            key = { idx, line -> "${idx}_${line.hashCode()}" }
        ) { _, text ->
            val lineRtl = remember(text) { KineticLyricsPlanner.isRtlDominant(text) }
            val lineDir = if (lineRtl) LayoutDirection.Rtl else baseLayoutDirection
            CompositionLocalProvider(LocalLayoutDirection provides lineDir) {
                Text(
                    text = text,
                    style = TextStyle(
                        fontFamily = ObsidianDisplayFontFamily,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        letterSpacing = 0.sp,
                        textAlign = TextAlign.Start,
                        platformStyle = PlatformTextStyle(includeFontPadding = true),
                        lineHeightStyle = LineHeightStyle(
                            alignment = LineHeightStyle.Alignment.Center,
                            trim = LineHeightStyle.Trim.None
                        )
                    ),
                    color = Color.White.copy(alpha = 0.94f),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun KineticInstrumentalBreakRow(
    block: KineticLyricsBlock,
    isActive: Boolean,
    isFocused: Boolean,
    isBrowsing: Boolean,
    clockProvider: () -> Long,
    palette: KineticPalette,
    cascadeModifier: Modifier,
    onHeightMeasured: (Int) -> Unit,
    onClick: () -> Unit
) {
    val swell by animateFloatAsState(
        targetValue = if (isActive || isFocused || isBrowsing) 1f else 0f,
        animationSpec = tween(durationMillis = if (isActive || isFocused) 380 else 320, easing = KINETIC_SCROLL_EASING),
        label = "kinetic_gap_swell"
    )
    val rowHeight = 52.dp * swell
    if (swell <= 0.01f) {
        Spacer(Modifier.height(0.dp))
        return
    }

    var rowHeightPx by remember(block) { mutableIntStateOf(0) }
    LaunchedEffect(isFocused, rowHeightPx) {
        if (isFocused && rowHeightPx > 0) onHeightMeasured(rowHeightPx)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = cascadeModifier
            .fillMaxWidth()
            .height(rowHeight)
            .onSizeChanged { rowHeightPx = it.height }
            .clipToBounds()
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 18.dp, vertical = 8.dp)
                .size(width = 88.dp, height = 34.dp)
                .graphicsLayer {
                    val grow = 0.78f + 0.22f * swell
                    scaleX = grow
                    scaleY = grow
                    alpha = if (isActive) swell else 0.55f * swell
                }
                .drawBehind {
                    val barCount = 5
                    val gapPx = 8.dp.toPx()
                    val totalGaps = gapPx * (barCount - 1)
                    val barW = ((size.width - totalGaps) / barCount).coerceAtLeast(4.dp.toPx())
                    val spanMs = (block.endTimeMs - block.startTimeMs).coerceAtLeast(1L)
                    val now = clockProvider()
                    val progress = ((now - block.startTimeMs).toFloat() / spanMs.toFloat()).coerceIn(0f, 1f)
                    val pulsePhase = (now % 1_600L) / 1_600f * (2f * PI.toFloat())

                    repeat(barCount) { idx ->
                        val lit = (progress * barCount - idx).coerceIn(0f, 1f)
                        val wave = 0.5f + 0.5f * sin(pulsePhase - idx * 0.72f)
                        val fracHeight = (0.32f + 0.42f * wave + 0.26f * lit).coerceIn(0.26f, 1f)
                        val barH = size.height * fracHeight
                        val x = idx * (barW + gapPx)
                        val y = (size.height - barH) / 2f
                        drawRoundRect(
                            color = palette.accent.copy(alpha = 0.28f + 0.72f * lit),
                            topLeft = Offset(x, y),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        )
                    }
                }
                .semantics { contentDescription = "Instrumental Break" }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KineticPhraseBlock(
    block: KineticLyricsBlock,
    isFocused: Boolean,
    isWordActive: Boolean,
    distance: Int,
    isUpcoming: Boolean,
    isBrowsing: Boolean,
    isSyncedTimeline: Boolean,
    lyricsBlur: Boolean,
    clockProvider: () -> Long,
    palette: KineticPalette,
    metrics: KineticLayoutMetrics,
    stageMaxRowWidthDp: Dp,
    textMeasurer: TextMeasurer,
    cascadeModifier: Modifier,
    onHeightMeasured: (Int) -> Unit,
    onClick: () -> Unit
) {
    val step = distance.coerceAtMost(KINETIC_BLUR_LEVELS.lastIndex)

    val blockBlur by animateDpAsState(
        targetValue = when {
            !isSyncedTimeline || !lyricsBlur || isBrowsing || isFocused -> 0.dp
            else -> KINETIC_BLUR_LEVELS[step]
        },
        animationSpec = tween(durationMillis = KINETIC_SETTLE_MS, easing = KINETIC_SCROLL_EASING),
        label = "kinetic_block_blur"
    )

    val blockAlpha by animateFloatAsState(
        targetValue = when {
            !isSyncedTimeline -> 0.92f
            isFocused -> 1f
            isBrowsing -> 0.80f
            distance <= 1 -> if (isUpcoming) 0.46f else 0.36f
            distance == 2 -> 0.26f
            else -> 0.14f
        },
        animationSpec = tween(durationMillis = if (isFocused) 260 else KINETIC_SETTLE_MS, easing = KINETIC_SCROLL_EASING),
        label = "kinetic_block_alpha"
    )

    val blockScale by animateFloatAsState(
        targetValue = when {
            !isSyncedTimeline -> 0.90f
            isFocused -> if (block.isBackgroundVocal) 0.88f else 1f
            isBrowsing -> 0.88f
            distance <= 1 -> 0.85f
            distance == 2 -> 0.78f
            else -> 0.72f
        },
        animationSpec = tween(durationMillis = KINETIC_SETTLE_MS, easing = KINETIC_SCROLL_EASING),
        label = "kinetic_block_scale"
    )

    val preBeatDipFactor by animateFloatAsState(
        targetValue = if (isSyncedTimeline && (isFocused || isWordActive)) 1f else 0f,
        animationSpec = tween(durationMillis = 360, easing = KINETIC_SCROLL_EASING),
        label = "kinetic_pre_beat_dip"
    )
    val highlightExitAlpha by animateFloatAsState(
        targetValue = if (!isSyncedTimeline || isWordActive) 1f else 0f,
        animationSpec = tween(durationMillis = if (isWordActive) 160 else 360, easing = KINETIC_SCROLL_EASING),
        label = "kinetic_highlight_exit"
    )

    var blockHeightPx by remember(block) { mutableIntStateOf(0) }
    LaunchedEffect(isFocused, blockHeightPx) {
        if (isFocused && blockHeightPx > 0) onHeightMeasured(blockHeightPx)
    }

    val density = LocalDensity.current
    val strokePx = with(density) { metrics.strokeWidthDp.toPx() }
    val blurMod = if (lyricsBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blockBlur > 0.05.dp) {
        Modifier.blur(blockBlur, BlurredEdgeTreatment.Unbounded)
    } else {
        Modifier
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(metrics.rowSpacingDp),
        modifier = cascadeModifier
            .widthIn(max = metrics.maxStageWidthDp)
            .fillMaxWidth()
            .onSizeChanged { blockHeightPx = it.height }
            .then(blurMod)
            .graphicsLayer {
                alpha = blockAlpha
                scaleX = blockScale
                scaleY = blockScale
                transformOrigin = TransformOrigin(0.5f, 0.5f)
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = isSyncedTimeline,
                onClick = onClick
            )
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        val baseDir = LocalLayoutDirection.current
        val blockDir = if (block.isRtl) LayoutDirection.Rtl else baseDir
        val maxTokenWidthPx = with(density) { stageMaxRowWidthDp.toPx() }

        CompositionLocalProvider(LocalLayoutDirection provides blockDir) {
            block.rows.forEachIndexed { rowIdx, row ->
                val isFinalRow = rowIdx == block.rows.lastIndex
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(metrics.wordSpacingDp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    row.tokens.forEach { token ->
                        KineticWordView(
                            token = token,
                            isFocused = isFocused,
                            isActiveBlock = isWordActive,
                            isDoneBlock = isSyncedTimeline && !isUpcoming && !isWordActive,
                            isSyncedTimeline = isSyncedTimeline,
                            preBeatDipProvider = { preBeatDipFactor },
                            highlightAlphaProvider = { highlightExitAlpha },
                            clockProvider = clockProvider,
                            palette = palette,
                            metrics = metrics,
                            strokePx = strokePx,
                            maxTokenWidthPx = maxTokenWidthPx,
                            textMeasurer = textMeasurer
                        )
                    }
                    if (isFinalRow && block.scriptProfile == KineticScriptProfile.LATIN_EDITORIAL) {
                        KineticTrailingCursorBar(
                            block = block,
                            isActiveBlock = isWordActive,
                            isDoneBlock = isSyncedTimeline && !isUpcoming && !isWordActive,
                            isSyncedTimeline = isSyncedTimeline,
                            highlightAlphaProvider = { highlightExitAlpha },
                            clockProvider = clockProvider,
                            accentColor = palette.accent,
                            cursorHeightDp = metrics.cursorHeightDp,
                            isLandscape = metrics.isLandscape
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun KineticWordView(
    token: KineticToken,
    isFocused: Boolean,
    isActiveBlock: Boolean,
    isDoneBlock: Boolean,
    isSyncedTimeline: Boolean,
    preBeatDipProvider: () -> Float,
    highlightAlphaProvider: () -> Float,
    clockProvider: () -> Long,
    palette: KineticPalette,
    metrics: KineticLayoutMetrics,
    strokePx: Float,
    maxTokenWidthPx: Float,
    textMeasurer: TextMeasurer
) {
    val isConnector = token.role == KineticTokenRole.CONNECTOR_ITALIC
    val baseFontSize = if (isConnector) metrics.connectorFontSize else metrics.primaryFontSize
    val baseLineHeight = if (isConnector) (metrics.connectorFontSize * 1.15f) else metrics.primaryLineHeight

    val wordRevealProvider: () -> Float = remember(token, isFocused, isActiveBlock, isSyncedTimeline) {
        {
            when {
                !isSyncedTimeline -> 1f
                !isActiveBlock && !isFocused -> 0.85f
                else -> {
                    val now = clockProvider()
                    val leadInMs = 95L
                    val effectiveStart = token.startTimeMs - leadInMs
                    val span = (token.endTimeMs - effectiveStart).coerceAtLeast(160L)
                    ((now - effectiveStart).toFloat() / span.toFloat()).coerceIn(0f, 1.35f)
                }
            }
        }
    }

    val boxFillProvider: () -> Float = remember(token, isActiveBlock, isDoneBlock, isSyncedTimeline) {
        {
            when {
                !isSyncedTimeline -> 1f
                isActiveBlock -> {
                    val now = clockProvider()
                    val rampMs = ((token.endTimeMs - token.startTimeMs).coerceIn(140L, 260L)).toFloat()
                    ((now - token.startTimeMs).toFloat() / rampMs).coerceIn(0f, 1f)
                }
                isDoneBlock -> if (highlightAlphaProvider() > 0.01f) 1f else 0f
                else -> 0f
            }
        }
    }

    val textTransformModifier = Modifier.graphicsLayer {
        val raw = wordRevealProvider()
        val enterP = EaseOutCubic.transform(raw.coerceIn(0f, 1f))
        if ((isActiveBlock || isFocused) && isSyncedTimeline) {
            val dipScale = preBeatDipProvider()
            val pending = (1f - enterP) * dipScale
            alpha = 1f - (0.48f * pending)
            translationY = pending * if (isConnector) 6.dp.toPx() else 10.dp.toPx()
            val punchScale = when {
                raw in 0.01f..0.35f -> 0.95f + 0.07f * (raw / 0.35f)
                else -> 1f
            }
            scaleX = punchScale
            scaleY = punchScale
        } else {
            alpha = 1f
        }
    }

    val density = LocalDensity.current
    val useNativeScriptTypography = token.scriptProfile != KineticScriptProfile.LATIN_EDITORIAL || token.hasCombiningMarks

    fun fitWordStyle(base: TextStyle, horizontalPadDp: Dp = 0.dp): TextStyle {
        val padPx = with(density) { horizontalPadDp.toPx() }
        val budgetPx = (maxTokenWidthPx - padPx).coerceAtLeast(48f)
        val measured = textMeasurer.measure(
            text = token.displayText,
            style = base,
            maxLines = 1,
            softWrap = false
        )
        val w = measured.size.width.toFloat()
        if (w <= budgetPx || w <= 1f) return base
        val scale = (budgetPx / w).coerceIn(0.55f, 1f)
        return base.copy(
            fontSize = base.fontSize * scale,
            lineHeight = base.lineHeight * scale
        )
    }

    fun buildDisplayStyle(drawStyle: DrawStyle? = null): TextStyle {
        return if (useNativeScriptTypography) {
            val weight = if (token.scriptProfile == KineticScriptProfile.CJK_HANGUL) FontWeight.Bold else FontWeight.ExtraBold
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = weight,
                fontSize = baseFontSize,
                lineHeight = baseFontSize * 1.38f,
                letterSpacing = 0.sp,
                platformStyle = PlatformTextStyle(includeFontPadding = true),
                lineHeightStyle = LineHeightStyle(
                    alignment = LineHeightStyle.Alignment.Center,
                    trim = LineHeightStyle.Trim.None
                ),
                drawStyle = drawStyle
            )
        } else {
            TextStyle(
                fontFamily = ObsidianDisplayFontFamily,
                fontWeight = FontWeight.Black,
                fontSize = baseFontSize,
                lineHeight = baseLineHeight,
                letterSpacing = (-1.1).sp,
                drawStyle = drawStyle
            )
        }
    }

    when (token.role) {
        KineticTokenRole.CONNECTOR_ITALIC -> {
            val style = remember(token, baseFontSize, baseLineHeight, maxTokenWidthPx) {
                fitWordStyle(
                    TextStyle(
                        fontFamily = FontFamily.Serif,
                        fontStyle = FontStyle.Italic,
                        fontWeight = FontWeight.Medium,
                        fontSize = baseFontSize,
                        lineHeight = baseLineHeight,
                        letterSpacing = 0.2.sp
                    )
                )
            }
            Text(
                text = token.displayText,
                style = style,
                softWrap = false,
                maxLines = 1,
                color = Color.White.copy(alpha = 0.92f),
                modifier = textTransformModifier.padding(top = 2.dp)
            )
        }

        KineticTokenRole.DISPLAY_BOXED -> {
            val isCovered by remember(token, isActiveBlock, isDoneBlock, isSyncedTimeline) {
                derivedStateOf {
                    val hl = highlightAlphaProvider()
                    !isSyncedTimeline || (hl > 0.35f && boxFillProvider() > 0.42f)
                }
            }
            val boxHPad = if (useNativeScriptTypography) 10.dp else 8.dp
            val boxVPad = if (useNativeScriptTypography) 4.dp else 3.dp
            val style = remember(token, baseFontSize, useNativeScriptTypography, maxTokenWidthPx) {
                fitWordStyle(buildDisplayStyle(), horizontalPadDp = boxHPad * 2)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = textTransformModifier
                    .drawBehind {
                        val hl = if (!isSyncedTimeline) 1f else highlightAlphaProvider()
                        val wipe = EaseOutCubic.transform(boxFillProvider())
                        if (wipe > 0.01f && hl > 0.01f) {
                            drawRoundRect(
                                color = palette.accent.copy(alpha = hl),
                                topLeft = Offset.Zero,
                                size = Size(width = size.width * wipe, height = size.height),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                            )
                        }
                    }
                    .padding(horizontal = boxHPad, vertical = boxVPad)
            ) {
                Text(
                    text = token.displayText,
                    style = style,
                    softWrap = false,
                    maxLines = 1,
                    color = if (isCovered) palette.onAccent else Color.White
                )
            }
        }

        KineticTokenRole.DISPLAY_OUTLINED -> {
            val isLit by remember(token, isActiveBlock, isDoneBlock, isSyncedTimeline) {
                derivedStateOf {
                    val hl = highlightAlphaProvider()
                    !isSyncedTimeline || (hl > 0.2f && boxFillProvider() > 0.15f)
                }
            }
            val style = remember(token, baseFontSize, strokePx, useNativeScriptTypography, maxTokenWidthPx) {
                fitWordStyle(
                    buildDisplayStyle(
                        drawStyle = if (useNativeScriptTypography) null else Stroke(width = strokePx, join = androidx.compose.ui.graphics.StrokeJoin.Round)
                    )
                )
            }
            Text(
                text = token.displayText,
                style = style,
                softWrap = false,
                maxLines = 1,
                color = if (isLit) palette.outlineStroke else Color.White.copy(alpha = 0.72f),
                modifier = textTransformModifier
            )
        }

        KineticTokenRole.DISPLAY_SOLID -> {
            val style = remember(token, baseFontSize, useNativeScriptTypography, maxTokenWidthPx) {
                fitWordStyle(buildDisplayStyle())
            }
            Text(
                text = token.displayText,
                style = style,
                softWrap = false,
                maxLines = 1,
                color = Color.White,
                modifier = textTransformModifier
            )
        }
    }
}

@Composable
private fun KineticTrailingCursorBar(
    block: KineticLyricsBlock,
    isActiveBlock: Boolean,
    isDoneBlock: Boolean,
    isSyncedTimeline: Boolean,
    highlightAlphaProvider: () -> Float,
    clockProvider: () -> Long,
    accentColor: Color,
    cursorHeightDp: Dp,
    isLandscape: Boolean = false
) {
    Box(
        modifier = Modifier
            .height(cursorHeightDp)
            .width(if (isLandscape) 42.dp else 52.dp)
            .drawBehind {
                val hl = if (!isSyncedTimeline) 1f else highlightAlphaProvider()
                if (hl <= 0.01f) return@drawBehind
                val baseW = 7.dp.toPx()
                val maxW = size.width
                val holdStretch = when {
                    !isSyncedTimeline -> 0.35f
                    !isActiveBlock && isDoneBlock -> 1f
                    !isActiveBlock -> 0f
                    else -> {
                        val now = clockProvider()
                        val lastEnd = block.rows.lastOrNull()?.tokens?.lastOrNull()?.endTimeMs ?: block.startTimeMs
                        val span = (block.endTimeMs - block.startTimeMs).coerceAtLeast(300L).toFloat()
                        val lineProg = ((now - block.startTimeMs) / span).coerceIn(0f, 1f)
                        val tailHold = ((now - lastEnd) / 420f).coerceIn(0f, 1f)
                        EaseOutCubic.transform((0.18f * lineProg + 0.82f * tailHold).coerceIn(0f, 1f))
                    }
                }
                val barW = baseW + (maxW - baseW) * holdStretch
                drawRoundRect(
                    color = accentColor.copy(alpha = hl),
                    topLeft = Offset.Zero,
                    size = Size(width = barW, height = size.height),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                )
            }
    )
}

@Composable
private fun KineticEmptyState(
    isLoading: Boolean,
    syncedEnabled: Boolean,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .width(36.dp)
                .height(6.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Spacer(Modifier.height(18.dp))
        Text(
            text = when {
                isLoading -> "LOADING LYRICS"
                !syncedEnabled -> "SYNCED LYRICS OFF"
                else -> "NO LYRICS FOUND"
            },
            style = TextStyle(
                fontFamily = ObsidianDisplayFontFamily,
                fontWeight = FontWeight.Black,
                fontSize = 26.sp,
                letterSpacing = (-0.6).sp
            ),
            color = Color.White,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = when {
                isLoading -> "Searching across lyric providers..."
                !syncedEnabled -> "Enable Synced Lyrics in Appearance Settings"
                else -> "Try switching providers below"
            },
            style = MaterialTheme.typography.bodyLarge,
            color = Color.White.copy(alpha = 0.65f),
            textAlign = TextAlign.Center
        )
    }
}

private fun computeScrollLeadMs(blocks: List<KineticLyricsBlock>, positionMs: Long): Long {
    val current = blocks.indexOfLast { it.startTimeMs <= positionMs }
    if (current < 0) return KINETIC_SCROLL_LEAD_MIN_MS
    val next = blocks.getOrNull(current + 1) ?: return KINETIC_SCROLL_LEAD_MIN_MS
    val gap = next.startTimeMs - blocks[current].endTimeMs
    return gap.coerceIn(KINETIC_SCROLL_LEAD_MIN_MS, KINETIC_SCROLL_LEAD_MAX_MS)
}

private fun resolveKineticMetrics(
    maxWidth: Dp,
    maxHeight: Dp,
    statusTopDp: Dp,
    navBottomDp: Dp
): KineticLayoutMetrics {
    val isLandscape = maxWidth > maxHeight
    val isTabletPortrait = !isLandscape && maxWidth >= 600.dp
    val isTabletLandscape = isLandscape && maxWidth >= 840.dp && maxHeight >= 500.dp

    return when {
        isTabletLandscape -> KineticLayoutMetrics(
            isLandscape = true,
            maxCharsPerRow = 18,
            primaryFontSize = 38.sp,
            primaryLineHeight = 42.sp,
            connectorFontSize = 22.sp,
            strokeWidthDp = 2.dp,
            maxStageWidthDp = 640.dp,
            topClearanceDp = maxOf(74.dp, statusTopDp + 48.dp),
            bottomClearanceDp = maxOf(96.dp, navBottomDp + 72.dp),
            horizontalPadDp = 24.dp,
            rowSpacingDp = 4.dp,
            wordSpacingDp = 10.dp,
            cursorHeightDp = 36.dp
        )
        isTabletPortrait -> KineticLayoutMetrics(
            isLandscape = false,
            maxCharsPerRow = 16,
            primaryFontSize = 44.sp,
            primaryLineHeight = 48.sp,
            connectorFontSize = 25.sp,
            strokeWidthDp = 2.dp,
            maxStageWidthDp = 620.dp,
            topClearanceDp = maxOf(108.dp, statusTopDp + 64.dp),
            bottomClearanceDp = maxOf(112.dp, navBottomDp + 78.dp),
            horizontalPadDp = 28.dp,
            rowSpacingDp = 5.dp,
            wordSpacingDp = 10.dp,
            cursorHeightDp = 40.dp
        )
        isLandscape -> KineticLayoutMetrics(
            isLandscape = true,
            maxCharsPerRow = 17,
            primaryFontSize = 27.sp,
            primaryLineHeight = 30.sp,
            connectorFontSize = 15.sp,
            strokeWidthDp = 1.5.dp,
            maxStageWidthDp = 480.dp,
            topClearanceDp = maxOf(68.dp, statusTopDp + 48.dp),
            bottomClearanceDp = maxOf(84.dp, navBottomDp + 64.dp),
            horizontalPadDp = 14.dp,
            rowSpacingDp = 3.dp,
            wordSpacingDp = 8.dp,
            cursorHeightDp = 25.dp
        )
        else -> KineticLayoutMetrics(
            isLandscape = false,
            maxCharsPerRow = 16,
            primaryFontSize = 31.sp,
            primaryLineHeight = 35.sp,
            connectorFontSize = 18.sp,
            strokeWidthDp = 1.75.dp,
            maxStageWidthDp = 460.dp,
            topClearanceDp = maxOf(112.dp, statusTopDp + 68.dp),
            bottomClearanceDp = maxOf(108.dp, navBottomDp + 76.dp),
            horizontalPadDp = 18.dp,
            rowSpacingDp = 3.dp,
            wordSpacingDp = 8.dp,
            cursorHeightDp = 28.dp
        )
    }
}

private fun Modifier.kineticSystemBarSafeMask(
    topOpaqueStartDp: Dp,
    topOpaqueFullDp: Dp,
    bottomOpaqueFullDp: Dp,
    bottomOpaqueEndDp: Dp
): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val h = size.height.coerceAtLeast(1f)
        val s0 = (topOpaqueStartDp.toPx() / h).coerceIn(0f, 0.30f)
        val s1 = (topOpaqueFullDp.toPx() / h).coerceIn(s0 + 0.02f, 0.42f)
        val e0 = (1f - bottomOpaqueFullDp.toPx() / h).coerceIn(s1 + 0.12f, 0.90f)
        val e1 = (1f - bottomOpaqueEndDp.toPx() / h).coerceIn(e0 + 0.02f, 0.99f)

        drawRect(
            brush = Brush.verticalGradient(
                0.00f to Color.Transparent,
                s0 to Color.Transparent,
                s1 to Color.Black,
                e0 to Color.Black,
                e1 to Color.Transparent,
                1.00f to Color.Transparent
            ),
            blendMode = BlendMode.DstIn
        )
    }
