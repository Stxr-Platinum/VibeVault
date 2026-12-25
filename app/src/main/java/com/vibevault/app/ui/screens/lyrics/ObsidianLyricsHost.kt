package com.vibevault.app.ui.screens.lyrics

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibevault.app.constants.ObsidianLyricsStyle
import com.vibevault.app.data.lyrics.LyricsProviderState
import com.vibevault.app.data.lyrics.ObsidianLyricLine
import com.vibevault.app.data.lyrics.ObsidianLyricsSource
import com.vibevault.app.ui.components.CrossfadingLyricsContainer
import com.vibevault.app.ui.obsidian.ObsidianDisplayFontFamily
import com.vibevault.app.ui.obsidian.pressableScale
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.flow.StateFlow

/**
 * Ping-pong double-buffered lyrics host supporting Obsidian (Dynamic swept), Kinetic,
 * and Timeline lyrics modes with exact Obsidian reveal springs and 3D crossfade track transitions.
 */
@Composable
fun ObsidianLyricsHost(
    style: ObsidianLyricsStyle,
    trackId: String?,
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
    revealOpen: Boolean = true,
    hazeState: HazeState = remember { HazeState() },
    modifier: Modifier = Modifier
) {
    val isKineticOrTimeline = style == ObsidianLyricsStyle.KINETIC || style == ObsidianLyricsStyle.TIMELINE

    val lyricsAnimProgress by animateFloatAsState(
        targetValue = if (revealOpen) 1f else 0f,
        animationSpec = if (isKineticOrTimeline) {
            spring(dampingRatio = 0.88f, stiffness = 235f)
        } else {
            spring(dampingRatio = 0.98f, stiffness = 600f)
        },
        label = "obsidian_lyrics_reveal"
    )

    // Ping-pong double buffer for track-to-track 3D crossfade transitions
    var activeSlot by remember { mutableIntStateOf(0) }
    var lastTrackId by remember { mutableStateOf(trackId) }
    var slot0TrackId by remember { mutableStateOf(trackId) }
    var slot1TrackId by remember { mutableStateOf(trackId) }
    var slot0Lyrics by remember { mutableStateOf(lyrics) }
    var slot1Lyrics by remember { mutableStateOf(lyrics) }
    var slot0Artwork by remember { mutableStateOf(artworkUri) }
    var slot1Artwork by remember { mutableStateOf(artworkUri) }
    var isTransitioning by remember { mutableStateOf(false) }
    val xfadeAnim = remember { Animatable(1f) }

    LaunchedEffect(lyrics, artworkUri, trackId) {
        if (trackId != null && trackId != lastTrackId && lastTrackId != null) {
            val nextSlot = if (activeSlot == 0) 1 else 0
            if (nextSlot == 0) {
                slot0TrackId = trackId
                slot0Lyrics = lyrics
                slot0Artwork = artworkUri
            } else {
                slot1TrackId = trackId
                slot1Lyrics = lyrics
                slot1Artwork = artworkUri
            }
            activeSlot = nextSlot
            lastTrackId = trackId
            isTransitioning = true
            xfadeAnim.snapTo(0f)
            xfadeAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing)
            )
            isTransitioning = false
        } else {
            lastTrackId = trackId
            if (activeSlot == 0) {
                slot0TrackId = trackId
                slot0Lyrics = lyrics
                slot0Artwork = artworkUri
            } else {
                slot1TrackId = trackId
                slot1Lyrics = lyrics
                slot1Artwork = artworkUri
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = lyricsAnimProgress.coerceIn(0f, 1f)
                val s = 0.94f + 0.06f * lyricsAnimProgress.coerceIn(0f, 1f)
                scaleX = s
                scaleY = s
                translationY = (1f - lyricsAnimProgress) * 28.dp.toPx()
                transformOrigin = TransformOrigin(0.5f, 0.45f)
            }
    ) {
        CrossfadingLyricsContainer(
            isTransitioning = isTransitioning,
            progress = xfadeAnim.value,
            activeSlot = activeSlot,
            slot0Content = {
                LyricsStyleSlotContent(
                    style = style,
                    trackId = slot0TrackId,
                    lyrics = slot0Lyrics,
                    currentPositionFlow = currentPositionFlow,
                    isPlaying = isPlaying,
                    onSeek = onSeek,
                    artworkUri = slot0Artwork,
                    lyricsBlur = lyricsBlur,
                    syncedLyrics = syncedLyrics,
                    currentSource = currentSource,
                    displaySource = displaySource,
                    isLoading = isLoading && slot0Lyrics.isEmpty(),
                    lyricsProviderStates = lyricsProviderStates,
                    onSelectLyricsProvider = onSelectLyricsProvider,
                    onRefreshLyricsProviders = onRefreshLyricsProviders,
                    showProviderPill = showProviderPill,
                    revealProgressProvider = { lyricsAnimProgress },
                    hazeState = hazeState
                )
            },
            slot1Content = {
                LyricsStyleSlotContent(
                    style = style,
                    trackId = slot1TrackId,
                    lyrics = slot1Lyrics,
                    currentPositionFlow = currentPositionFlow,
                    isPlaying = isPlaying,
                    onSeek = onSeek,
                    artworkUri = slot1Artwork,
                    lyricsBlur = lyricsBlur,
                    syncedLyrics = syncedLyrics,
                    currentSource = currentSource,
                    displaySource = displaySource,
                    isLoading = isLoading && slot1Lyrics.isEmpty(),
                    lyricsProviderStates = lyricsProviderStates,
                    onSelectLyricsProvider = onSelectLyricsProvider,
                    onRefreshLyricsProviders = onRefreshLyricsProviders,
                    showProviderPill = showProviderPill,
                    revealProgressProvider = { lyricsAnimProgress },
                    hazeState = hazeState
                )
            }
        )
    }
}

@Composable
private fun LyricsStyleSlotContent(
    style: ObsidianLyricsStyle,
    trackId: String?,
    lyrics: List<ObsidianLyricLine>,
    currentPositionFlow: StateFlow<Long>,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    artworkUri: String?,
    lyricsBlur: Boolean,
    syncedLyrics: Boolean,
    currentSource: ObsidianLyricsSource?,
    displaySource: ObsidianLyricsSource?,
    isLoading: Boolean,
    lyricsProviderStates: Map<ObsidianLyricsSource, LyricsProviderState>,
    onSelectLyricsProvider: (ObsidianLyricsSource) -> Unit,
    onRefreshLyricsProviders: (() -> Unit)?,
    showProviderPill: Boolean,
    revealProgressProvider: () -> Float,
    hazeState: HazeState,
) {
    AnimatedContent(
        targetState = style,
        transitionSpec = {
            (fadeIn(spring(dampingRatio = 0.90f, stiffness = Spring.StiffnessMediumLow)) +
                scaleIn(
                    initialScale = 0.96f,
                    animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow)
                )) togetherWith
                (fadeOut(tween(180)) + scaleOut(targetScale = 0.97f, animationSpec = tween(180)))
        },
        label = "obsidian_style_switch"
    ) { targetStyle ->
        when (targetStyle) {
            ObsidianLyricsStyle.APPLE_MUSIC -> {
                ObsidianDynamicLyricsView(
                    lyrics = lyrics,
                    currentPositionFlow = currentPositionFlow,
                    isPlaying = isPlaying,
                    onSeek = onSeek,
                    artworkUri = artworkUri,
                    lyricsBlur = lyricsBlur,
                    showFluidBackground = false,
                    syncedLyrics = syncedLyrics,
                    currentSource = currentSource,
                    displaySource = displaySource,
                    isLoading = isLoading,
                    lyricsProviderStates = lyricsProviderStates,
                    onSelectLyricsProvider = onSelectLyricsProvider,
                    onRefreshLyricsProviders = onRefreshLyricsProviders,
                    showProviderPill = showProviderPill,
                    hazeState = hazeState,
                    modifier = Modifier.fillMaxSize()
                )
            }
            ObsidianLyricsStyle.OBSIDIAN -> {
                ObsidianNeonLyricsView(
                    lyrics = lyrics,
                    currentPositionFlow = currentPositionFlow,
                    isPlaying = isPlaying,
                    onSeek = onSeek,
                    artworkUri = artworkUri,
                    lyricsBlur = lyricsBlur,
                    currentSource = currentSource,
                    displaySource = displaySource,
                    isLoading = isLoading,
                    lyricsProviderStates = lyricsProviderStates,
                    onSelectLyricsProvider = onSelectLyricsProvider,
                    onRefreshLyricsProviders = onRefreshLyricsProviders,
                    showProviderPill = showProviderPill,
                    hazeState = hazeState,
                    modifier = Modifier.fillMaxSize()
                )
            }
            ObsidianLyricsStyle.KINETIC -> {
                ObsidianKineticLyricsView(
                    lyrics = lyrics,
                    currentPositionFlow = currentPositionFlow,
                    isPlaying = isPlaying,
                    onSeek = onSeek,
                    artworkUri = artworkUri,
                    lyricsBlur = lyricsBlur,
                    syncedLyrics = syncedLyrics,
                    currentSource = currentSource,
                    displaySource = displaySource,
                    isLoading = isLoading,
                    lyricsProviderStates = lyricsProviderStates,
                    onSelectLyricsProvider = onSelectLyricsProvider,
                    onRefreshLyricsProviders = onRefreshLyricsProviders,
                    showProviderPill = showProviderPill,
                    hazeState = hazeState,
                    trackKey = trackId,
                    openProgressProvider = revealProgressProvider,
                    modifier = Modifier.fillMaxSize()
                )
            }
            ObsidianLyricsStyle.TIMELINE -> {
                ObsidianTimelineLyricsView(
                    lyrics = lyrics,
                    currentPositionFlow = currentPositionFlow,
                    isPlaying = isPlaying,
                    onSeek = onSeek,
                    artworkUri = artworkUri,
                    lyricsBlur = lyricsBlur,
                    syncedLyrics = syncedLyrics,
                    currentSource = currentSource,
                    displaySource = displaySource,
                    isLoading = isLoading,
                    lyricsProviderStates = lyricsProviderStates,
                    onSelectLyricsProvider = onSelectLyricsProvider,
                    onRefreshLyricsProviders = onRefreshLyricsProviders,
                    showProviderPill = showProviderPill,
                    hazeState = hazeState,
                    trackKey = trackId,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

/**
 * Compact frosted pill switcher for Obsidian / Kinetic / Timeline styles.
 */
@Composable
fun ObsidianLyricsStyleSwitcher(
    selectedStyle: ObsidianLyricsStyle,
    onSelectStyle: (ObsidianLyricsStyle) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.10f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
            .horizontalScroll(rememberScrollState())
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ObsidianLyricsStyle.entries.forEach { option ->
            val selected = option == selectedStyle
            val horizontalPad by animateDpAsState(
                targetValue = if (selected) 10.dp else 8.dp,
                animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
                label = "style_pad"
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (selected) Color.White else Color.Transparent)
                    .pressableScale(pressedScale = 0.94f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onSelectStyle(option) }
                    )
                    .padding(horizontal = horizontalPad, vertical = 5.dp)
            ) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = ObsidianDisplayFontFamily,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 11.sp
                    ),
                    color = if (selected) Color.Black else Color.White.copy(alpha = 0.78f),
                    maxLines = 1
                )
            }
        }
    }
}
