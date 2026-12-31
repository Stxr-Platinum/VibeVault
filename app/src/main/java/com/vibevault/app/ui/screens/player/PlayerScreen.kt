package com.vibevault.app.ui.screens.player

import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.vibevault.app.constants.*
import com.vibevault.app.ui.components.BitChordThinSlider
import com.vibevault.app.ui.components.FloatingFrostedDialog
import com.vibevault.app.ui.components.StartingSpinner
import com.vibevault.app.ui.icons.BitChordIcons
import com.vibevault.app.ui.obsidian.LiquidPopupState
import com.vibevault.app.ui.obsidian.LiquidTrigger
import com.vibevault.app.ui.obsidian.PopupAnchor
import com.vibevault.app.ui.obsidian.backdropSource
import com.vibevault.app.ui.obsidian.liquidTrigger
import com.vibevault.app.ui.obsidian.optimizedHazeEffect
import com.vibevault.app.ui.obsidian.pressableScale
import com.vibevault.app.ui.screens.player.components.BitChordLiveLyricStrip
import com.vibevault.app.ui.theme.PlayerColorExtractor
import com.vibevault.app.ui.theme.rememberReduceMotion
import com.vibevault.app.ui.utils.resize
import com.vibevault.app.ui.viewmodel.PlayerViewModel
import com.vibevault.app.utils.rememberEnumPreference
import com.vibevault.app.utils.rememberPreference
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    trackId: String?,
    onBackClick: () -> Unit,
    onListenTogetherClick: () -> Unit,
    onArtistClick: (String) -> Unit = {},
    onAlbumClick: (String) -> Unit = {},
    viewModel: PlayerViewModel = hiltViewModel()
) {
    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val isStarting by viewModel.isStarting.collectAsStateWithLifecycle()
    val duration by viewModel.duration.collectAsStateWithLifecycle()
    val audioFormatInfo by viewModel.audioFormatInfo.collectAsStateWithLifecycle()
    val listenTogetherRole by viewModel.listenTogetherRole.collectAsStateWithLifecycle()
    val isListenTogetherGuest = listenTogetherRole == com.vibevault.app.data.listentogether.RoomRole.GUEST
    val isMuted by viewModel.isMuted.collectAsStateWithLifecycle()

    var showPlaylistMenu by remember { mutableStateOf(false) }
    var showAddToPlaylistDialog by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    var showLyricsSheet by remember { mutableStateOf(false) }
    var showInlineLyrics by remember { mutableStateOf(false) }
    var showSongDetailsDialog by remember { mutableStateOf(false) }
    var showEqualizerDialog by remember { mutableStateOf(false) }
    var localIsLiked by remember(currentTrack?.id, currentTrack?.isLiked) {
        mutableStateOf(currentTrack?.isLiked ?: false)
    }

    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val currentIndex by viewModel.currentIndex.collectAsStateWithLifecycle()
    val shuffleModeEnabled by viewModel.shuffleModeEnabled.collectAsStateWithLifecycle()
    val repeatMode by viewModel.repeatMode.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val lyricsList by viewModel.lyricsList.collectAsStateWithLifecycle()
    val isLoadingLyrics by viewModel.isLoadingLyrics.collectAsStateWithLifecycle()
    val obsidianLyricsState by viewModel.obsidianLyricsState.collectAsStateWithLifecycle()
    val sleepTimerActive by viewModel.sleepTimerActive.collectAsStateWithLifecycle()

    // Preferences
    val (useNewPlayerDesign) = rememberPreference(UseNewPlayerDesignKey, defaultValue = true)
    val (useMinimalisticPlayerDesign) = rememberPreference(UseMinimalisticPlayerDesignKey, defaultValue = false)
    val (sliderStyle) = rememberEnumPreference(SliderStyleKey, SliderStyle.WAVY)
    val (squigglySlider) = rememberPreference(SquigglySliderKey, defaultValue = false)
    val (playerBackground) = rememberEnumPreference(PlayerBackgroundStyleKey, PlayerBackgroundStyle.LIVE_MESH)
    val (trackTransitionStyle) = rememberEnumPreference(TrackTransitionStyleKey, TrackTransitionStyle.SKETCH)
    val (animatedCoverArt) = rememberPreference(AnimatedCoverArtKey, defaultValue = true)
    val artworkZoom = rememberArtworkZoom(isPlaying)
    val (obsidianLyricsStyle, onObsidianLyricsStyleChange) = rememberEnumPreference(ObsidianLyricsStyleKey, ObsidianLyricsStyle.OBSIDIAN)
    val (appleMusicLyricsBlur) = rememberPreference(AppleMusicLyricsBlurKey, defaultValue = true)

    val isKineticOrTimeline = obsidianLyricsStyle == ObsidianLyricsStyle.KINETIC || obsidianLyricsStyle == ObsidianLyricsStyle.TIMELINE
    val lyricsAnimProgress by animateFloatAsState(
        targetValue = if (showInlineLyrics) 1f else 0f,
        animationSpec = if (isKineticOrTimeline) {
            spring(dampingRatio = 0.88f, stiffness = 235f)
        } else {
            spring(dampingRatio = 0.98f, stiffness = 600f)
        },
        label = "obsidian_lyrics_morph"
    )
    val isLyricsVisible by remember { derivedStateOf { showInlineLyrics || lyricsAnimProgress > 0.005f } }
    val lyricsHazeState = remember { HazeState() }
    val popupHazeState = remember { HazeState() }
    val topOptionsButton = remember { LiquidTrigger(PopupAnchor.TOP_END) }
    val bottomOptionsButton = remember { LiquidTrigger(PopupAnchor.BOTTOM_CENTER) }
    val queueButton = remember { LiquidTrigger(PopupAnchor.BOTTOM_CENTER) }
    val optionsPopup = remember { LiquidPopupState(topOptionsButton) }
    val queuePopup = remember { LiquidPopupState(queueButton) }
    val openOptions = { button: LiquidTrigger ->
        optionsPopup.trigger = button
        showPlaylistMenu = true
    }

    if (showInlineLyrics) {
        BackHandler { showInlineLyrics = false }
    }

    val fallbackColor = com.vibevault.app.ui.theme.LocalSolidColorScheme.current.surfaceContainer.toArgb()
    val (gradientColors, onGradientColorsChange) = remember { mutableStateOf<List<Color>>(emptyList()) }
    val context = LocalContext.current

    val audioManager = remember(context) {
        context.getSystemService(android.content.Context.AUDIO_SERVICE) as? AudioManager
    }
    val maxVolume = remember(audioManager) {
        audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
    }
    var systemVolume by remember {
        mutableFloatStateOf(
            (audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0).toFloat() / maxVolume
        )
    }

    DisposableEffect(audioManager) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val current = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: return
                systemVolume = (current.toFloat() / maxVolume).coerceIn(0f, 1f)
            }
        }
        try {
            context.contentResolver.registerContentObserver(
                Settings.System.CONTENT_URI,
                true,
                observer
            )
        } catch (_: Exception) {}
        onDispose {
            try {
                context.contentResolver.unregisterContentObserver(observer)
            } catch (_: Exception) {}
        }
    }

    LaunchedEffect(currentTrack?.id) {
        val track = currentTrack
        if (track?.albumImageUrl != null) {
            withContext(Dispatchers.IO) {
                val request = ImageRequest.Builder(context)
                    .data(track.albumImageUrl)
                    .size(100)
                    .allowHardware(false)
                    .build()

                val result = runCatching { context.imageLoader.execute(request) }.getOrNull()
                if (result != null) {
                    val drawable = (result as? SuccessResult)?.drawable
                    val bitmap = (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                    if (bitmap != null) {
                        val palette = withContext(Dispatchers.Default) {
                            androidx.palette.graphics.Palette.from(bitmap)
                                .maximumColorCount(8)
                                .resizeBitmapArea(100 * 100)
                                .generate()
                        }
                        val extractedColors = PlayerColorExtractor.extractGradientColors(
                            palette = palette,
                            fallbackColor = fallbackColor
                        )
                        withContext(Dispatchers.Main) { onGradientColorsChange(extractedColors) }
                    }
                }
            }
        }
    }

    if (showAddToPlaylistDialog && currentTrack != null) {
        var showCreateDialog by remember { mutableStateOf(false) }
        var newPlaylistName by remember { mutableStateOf("") }
        val addContext = LocalContext.current

        if (showCreateDialog) {
            FloatingFrostedDialog(onDismissRequest = { showCreateDialog = false; newPlaylistName = "" }) {
                Column(Modifier.padding(24.dp)) {
                    Text("Create Playlist", color = Color.White, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(16.dp))
                    OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        placeholder = { Text("Playlist name") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            cursorColor = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                            focusedBorderColor = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color.Gray
                        )
                    )
                    Spacer(Modifier.height(24.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { showCreateDialog = false; newPlaylistName = "" }) {
                            Text("Cancel", color = Color.White)
                        }
                        TextButton(
                            onClick = {
                                if (newPlaylistName.isNotBlank()) {
                                    viewModel.createPlaylist(newPlaylistName.trim())
                                    android.widget.Toast.makeText(addContext, "Playlist \"${newPlaylistName.trim()}\" created", android.widget.Toast.LENGTH_SHORT).show()
                                    newPlaylistName = ""
                                    showCreateDialog = false
                                }
                            },
                            enabled = newPlaylistName.isNotBlank()
                        ) {
                            Text("Create", color = if (newPlaylistName.isNotBlank()) androidx.compose.material3.MaterialTheme.colorScheme.primary else Color.Gray)
                        }
                    }
                }
            }
        }

        FloatingFrostedDialog(onDismissRequest = { showAddToPlaylistDialog = false }) {
            Column(Modifier.padding(vertical = 24.dp)) {
                Text(
                    "Add to Playlist",
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = 24.dp)
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.weight(1f, fill = false).padding(horizontal = 8.dp)) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showCreateDialog = true }
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, tint = androidx.compose.material3.MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                            Spacer(Modifier.width(12.dp))
                            Text("Create new playlist", color = androidx.compose.material3.MaterialTheme.colorScheme.primary, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                        }
                    }
                    items(playlists, key = { it.id }) { playlist ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.addTrackToPlaylistWithCheck(playlist.id, currentTrack!!.id, addContext)
                                    showAddToPlaylistDialog = false
                                }
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.QueueMusic, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(24.dp))
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(text = playlist.title, color = Color.White, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
                                Text(text = "${playlist.trackCount} tracks", color = Color.White.copy(alpha = 0.5f), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (playlists.isEmpty()) {
                        item {
                            Text("No playlists available", color = Color.Gray, modifier = Modifier.padding(16.dp))
                        }
                    }
                }
                TextButton(
                    onClick = { showAddToPlaylistDialog = false },
                    modifier = Modifier.align(Alignment.End).padding(horizontal = 24.dp)
                ) {
                    Text("Close", color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }

    LaunchedEffect(trackId) {
        if (trackId != null && currentTrack?.id != trackId) {
            viewModel.playTrack(trackId)
        }
    }

    if (currentTrack == null) {
        Box(modifier = Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = androidx.compose.material3.MaterialTheme.colorScheme.primary)
        }
        return
    }

    val track = currentTrack!!

    val isSpotifyConnected by viewModel.isSpotifyConnected.collectAsStateWithLifecycle()
    val canvasUrl = rememberCanvasUrl(
        track = track,
        enabled = animatedCoverArt && isSpotifyConnected && !rememberReduceMotion(),
        lookup = viewModel::canvasUrl
    )
    var canvasVisible by remember(canvasUrl) { mutableStateOf(false) }
    val canvasOpen by animateFloatAsState(if (canvasVisible) 1f else 0f, tween(500), label = "canvasOpen")

    // Shared by the artwork and the controls, which move out of the way of the lyrics as one.
    val lyricsMorph = Modifier.graphicsLayer {
        val lp = lyricsAnimProgress.coerceIn(0f, 1f)
        alpha = 1f - lp
        translationY = size.height * 0.12f * lp
    }

    val popupVisible = showQueueSheet || showPlaylistMenu
    Box(Modifier.fillMaxSize()) {
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .then(if (popupVisible) Modifier.clearAndSetSemantics {} else Modifier)
            // Only while a popup needs it: capturing the whole player costs time in every frame.
            .then(if (popupVisible || queuePopup.mounted || optionsPopup.mounted) Modifier.backdropSource(popupHazeState) else Modifier)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, dragAmount ->
                        if (dragAmount < -30f) {
                            showQueueSheet = true
                        }
                    }
                }
        ) {
            Box(modifier = Modifier.fillMaxSize().backdropSource(lyricsHazeState)) {
                PlayerBackground(
                    style = playerBackground,
                    artworkUrl = track.albumImageUrl,
                    isPlaying = isPlaying && !canvasVisible,
                    showLyrics = showInlineLyrics,
                    backdrop = { artworkZoom.progress }
                )
            }
            SpotifyCanvas(
                url = canvasUrl,
                playing = isPlaying && !showInlineLyrics,
                shade = { canvasOpen },
                onVisibleChange = { canvasVisible = it },
                modifier = Modifier.graphicsLayer { alpha = 1f - lyricsAnimProgress.coerceIn(0f, 1f) }
            )
            PlayerArtwork(
                track = track,
                zoom = artworkZoom,
                slotCornerRadius = if (useMinimalisticPlayerDesign) 20.dp else 10.dp,
                transitionStyle = trackTransitionStyle,
                animatedCover = animatedCoverArt && canvasUrl == "",
                coverVisible = !showInlineLyrics,
                directionFrom = { previousId -> trackChangeDirection(queue.map { it.id }, previousId, currentIndex) },
                modifier = lyricsMorph.graphicsLayer { alpha = 1f - canvasOpen }
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(lyricsMorph)
                    .onPlaced { artworkZoom.container = it }
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp)
                    .pointerInput(showInlineLyrics) {
                        var totalDragDistance = 0f
                        detectVerticalDragGestures(
                            onDragStart = { totalDragDistance = 0f },
                            onDragCancel = { totalDragDistance = 0f },
                            onVerticalDrag = { _, dragAmount ->
                                if (!showInlineLyrics) totalDragDistance += dragAmount
                            },
                            onDragEnd = {
                                if (!showInlineLyrics && totalDragDistance > 100f) {
                                    onBackClick()
                                }
                            }
                        )
                    }
            ) {
                // Top Bar
                if (true) {
                    if (useMinimalisticPlayerDesign) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp, bottom = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Now Playing",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.7f)
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = track.album.ifBlank { track.title },
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else if (!useNewPlayerDesign) {
                        // BitChord / Apple Music top drag handle
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp, bottom = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(36.dp)
                                    .height(5.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.35f))
                                    .clickable(onClick = onBackClick)
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            IconButton(onClick = onBackClick) {
                                Icon(Icons.Default.KeyboardArrowDown, "Close", tint = Color.White)
                            }
                            Text(
                                text = track.album,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White
                            )
                            IconButton(onClick = { openOptions(topOptionsButton) }, modifier = Modifier.liquidTrigger(topOptionsButton)) {
                                Icon(Icons.Default.MoreVert, "More Options", tint = Color.White)
                            }
                        }

                        Spacer(Modifier.height(12.dp))
                    }
                }

                val primaryGradientColor = gradientColors.firstOrNull() ?: MaterialTheme.colorScheme.primary
                val dynamicActiveLyricColor = remember(primaryGradientColor) {
                    val argb = primaryGradientColor.toArgb()
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(argb, hsv)
                    val textHsv = floatArrayOf(
                        hsv[0],
                        (hsv[1] * 0.55f).coerceIn(0.25f, 0.5f),
                        0.96f
                    )
                    Color(android.graphics.Color.HSVToColor(textHsv))
                }
                val dynamicInactiveLyricColor = remember(primaryGradientColor, dynamicActiveLyricColor) {
                    dynamicActiveLyricColor.copy(alpha = 0.35f)
                }
                val dynamicButtonContainerColor = remember(primaryGradientColor) {
                    val argb = primaryGradientColor.toArgb()
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(argb, hsv)
                    val bgHsv = floatArrayOf(
                        hsv[0],
                        (hsv[1] * 0.45f).coerceIn(0.18f, 0.55f),
                        (hsv[2] * 0.4f).coerceIn(0.15f, 0.35f)
                    )
                    Color(android.graphics.Color.HSVToColor(bgHsv))
                }

                // Reserves the square; PlayerArtwork draws the cover behind the controls and may outgrow it.
                val insetArtwork = useMinimalisticPlayerDesign || !useNewPlayerDesign
                Box(
                    modifier = if (insetArtwork) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (insetArtwork) 24.dp else 0.dp)
                            .aspectRatio(1f)
                            .onGloballyPositioned(artworkZoom::onSlotPlaced)
                            .clickable(
                                interactionSource = null,
                                indication = null,
                                onClickLabel = if (artworkZoom.expanded) "Shrink artwork" else "Expand artwork",
                                role = Role.Button,
                                onClick = artworkZoom::toggle
                            )
                            .semantics { contentDescription = track.album.ifBlank { track.title } }
                    )
                }
                Spacer(Modifier.height(if (insetArtwork) 14.dp else 24.dp))

                // Title and Actions
                Row(
                    modifier = Modifier.fillMaxWidth().onGloballyPositioned(artworkZoom::onTitlePlaced),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.basicMarquee()
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White.copy(alpha = 0.65f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.basicMarquee()
                        )
                    }
                    
                    if (useMinimalisticPlayerDesign) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                onClick = {
                                    val intent = android.content.Intent().apply {
                                        action = android.content.Intent.ACTION_SEND
                                        type = "text/plain"
                                        putExtra(android.content.Intent.EXTRA_TEXT, "https://music.youtube.com/watch?v=${track.id}")
                                    }
                                    context.startActivity(android.content.Intent.createChooser(intent, null))
                                },
                                shape = RoundedCornerShape(14.dp),
                                color = Color.White.copy(alpha = 0.12f),
                                modifier = Modifier.size(width = 44.dp, height = 44.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                    Icon(
                                        painter = androidx.compose.ui.res.painterResource(com.vibevault.app.R.drawable.share),
                                        contentDescription = "Share",
                                        tint = Color.White,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }

                            Surface(
                                onClick = {
                                    localIsLiked = !localIsLiked
                                    viewModel.toggleLike()
                                },
                                shape = RoundedCornerShape(14.dp),
                                color = if (localIsLiked) MaterialTheme.colorScheme.error.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.12f),
                                modifier = Modifier.size(width = 44.dp, height = 44.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                    Icon(
                                        if (localIsLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = "Like",
                                        tint = if (localIsLiked) MaterialTheme.colorScheme.error else Color.White,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }

                            Surface(
                                onClick = { openOptions(topOptionsButton) },
                                shape = RoundedCornerShape(14.dp),
                                color = Color.White.copy(alpha = 0.12f),
                                modifier = Modifier.liquidTrigger(topOptionsButton).size(width = 44.dp, height = 44.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                    Icon(
                                        painter = androidx.compose.ui.res.painterResource(com.vibevault.app.R.drawable.more_horiz),
                                        contentDescription = "More options",
                                        tint = Color.White,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                    } else if (!useNewPlayerDesign) {
                        Box(
                            modifier = Modifier
                                .liquidTrigger(topOptionsButton)
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.15f))
                                .clickable { openOptions(topOptionsButton) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreHoriz,
                                contentDescription = "More",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    } else {
                        val shareShape = RoundedCornerShape(
                            topStart = 50.dp, bottomStart = 50.dp,
                            topEnd = 3.dp, bottomEnd = 3.dp
                        )

                        val favShape = RoundedCornerShape(
                            topStart = 3.dp, bottomStart = 3.dp,
                            topEnd = 50.dp, bottomEnd = 50.dp
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val buttonColor = dynamicButtonContainerColor
                            val iconColor = Color.White
                            
                            FilledIconButton(
                                onClick = { showAddToPlaylistDialog = true },
                                shape = shareShape,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = buttonColor,
                                    contentColor = iconColor,
                                ),
                                modifier = Modifier.size(width = 50.dp, height = 42.dp),
                            ) {
                                Icon(Icons.Default.Add, contentDescription = "Add to playlist", modifier = Modifier.size(24.dp))
                            }
                            FilledIconButton(
                                onClick = { 
                                    localIsLiked = !localIsLiked
                                    viewModel.toggleLike() 
                                },
                                shape = favShape,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = buttonColor,
                                    contentColor = iconColor,
                                ),
                                modifier = Modifier.size(width = 50.dp, height = 42.dp),
                            ) {
                                Icon(
                                    if (localIsLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder, 
                                    contentDescription = "Like", 
                                    modifier = Modifier.size(24.dp),
                                    tint = if (localIsLiked) MaterialTheme.colorScheme.primary else iconColor
                                )
                            }
                        }
                    }
                }

                if (!useNewPlayerDesign && !useMinimalisticPlayerDesign && !showInlineLyrics) {
                    Spacer(Modifier.height(6.dp))
                    PlayerLiveLyricStripSection(
                        lyricsList = lyricsList,
                        isLoadingLyrics = isLoadingLyrics,
                        positionFlow = viewModel.currentPosition,
                        isPlaying = isPlaying,
                        durationMs = duration,
                        trackKey = track.id,
                        onClick = { showInlineLyrics = true }
                    )
                    Spacer(Modifier.height(2.dp))
                } else {
                    Spacer(Modifier.height(if (useMinimalisticPlayerDesign) 12.dp else if (!useNewPlayerDesign) 6.dp else 16.dp))
                }

                // Isolated Progress Bar so 250ms position ticks never recompose PlayerScreen/backgrounds
                PlayerProgressSection(
                    positionFlow = viewModel.currentPosition,
                    durationMs = duration,
                    trackDurationMs = track.durationMs,
                    isPlaying = isPlaying,
                    isListenTogetherGuest = isListenTogetherGuest,
                    useNewPlayerDesign = useNewPlayerDesign,
                    useMinimalisticPlayerDesign = useMinimalisticPlayerDesign,
                    sliderStyle = sliderStyle,
                    squigglySlider = squigglySlider,
                    playerBackground = playerBackground,
                    audioFormatInfo = audioFormatInfo,
                    onSeekTo = { viewModel.seekTo(it) },
                    onShowSongDetails = { showSongDetailsDialog = true }
                )

                Spacer(Modifier.height(if (useMinimalisticPlayerDesign) 12.dp else if (!useNewPlayerDesign) 14.dp else 20.dp))

                // Playback Controls
                if (useMinimalisticPlayerDesign) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        val baseLarge = 56.dp
                        val baseSmall = 46.dp
                        val baseGap = 12.dp
                        val baseLargeIcon = 28.dp
                        val baseSmallIcon = 22.dp
                        val baseLargeRadius = 18.dp
                        val baseSmallRadius = 16.dp
                        val centerSize = 88.dp
                        val centerPadding = 40.dp
                        val sideTotal = (maxWidth - centerSize - centerPadding) / 2f
                        val scale = ((sideTotal - baseGap) / (baseLarge + baseSmall)).coerceAtMost(1f).coerceAtLeast(0.6f)
                        val large = baseLarge * scale
                        val small = baseSmall * scale
                        val gap = baseGap * scale
                        val largeIcon = baseLargeIcon * scale
                        val smallIcon = baseSmallIcon * scale
                        val largeRadius = baseLargeRadius * scale
                        val smallRadius = baseSmallRadius * scale

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    onClick = { viewModel.toggleShuffle() },
                                    shape = RoundedCornerShape(smallRadius),
                                    color = Color.White.copy(alpha = if (shuffleModeEnabled) 0.2f else 0.08f),
                                    modifier = Modifier.size(small)
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                        Icon(
                                            painter = androidx.compose.ui.res.painterResource(com.vibevault.app.R.drawable.shuffle),
                                            contentDescription = "Shuffle",
                                            tint = Color.White.copy(alpha = if (shuffleModeEnabled) 1f else 0.6f),
                                            modifier = Modifier.size(smallIcon)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.width(gap))

                                Surface(
                                    onClick = { if (!isListenTogetherGuest) viewModel.skipPrevious() },
                                    shape = RoundedCornerShape(largeRadius),
                                    color = Color.White.copy(alpha = if (isListenTogetherGuest) 0.05f else 0.15f),
                                    modifier = Modifier.size(large)
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                        Icon(
                                            painter = androidx.compose.ui.res.painterResource(com.vibevault.app.R.drawable.skip_previous),
                                            contentDescription = "Previous",
                                            tint = if (isListenTogetherGuest) Color.White.copy(alpha = 0.38f) else Color.White,
                                            modifier = Modifier.size(largeIcon)
                                        )
                                    }
                                }
                            }

                            Surface(
                                onClick = {
                                    if (isListenTogetherGuest) {
                                        viewModel.toggleMute()
                                    } else {
                                        viewModel.togglePlayPause()
                                    }
                                },
                                shape = RoundedCornerShape(28.dp),
                                color = dynamicActiveLyricColor,
                                modifier = Modifier
                                    .padding(horizontal = 20.dp)
                                    .size(88.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                    if (isStarting && !isListenTogetherGuest) StartingSpinner(36.dp, Color.Black)
                                    else Icon(
                                        painter = androidx.compose.ui.res.painterResource(
                                            if (isListenTogetherGuest) {
                                                if (isMuted) com.vibevault.app.R.drawable.volume_off else com.vibevault.app.R.drawable.volume_up
                                            } else {
                                                if (isPlaying) com.vibevault.app.R.drawable.pause else com.vibevault.app.R.drawable.play
                                            }
                                        ),
                                        contentDescription = if (isListenTogetherGuest) {
                                            if (isMuted) "Unmute" else "Mute"
                                        } else {
                                            if (isPlaying) "Pause" else "Play"
                                        },
                                        tint = Color.Black,
                                        modifier = Modifier.size(44.dp)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.Start,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    onClick = { if (!isListenTogetherGuest) viewModel.skipNext() },
                                    shape = RoundedCornerShape(largeRadius),
                                    color = Color.White.copy(alpha = if (isListenTogetherGuest) 0.05f else 0.15f),
                                    modifier = Modifier.size(large)
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                        Icon(
                                            painter = androidx.compose.ui.res.painterResource(com.vibevault.app.R.drawable.skip_next),
                                            contentDescription = "Next",
                                            tint = if (isListenTogetherGuest) Color.White.copy(alpha = 0.38f) else Color.White,
                                            modifier = Modifier.size(largeIcon)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.width(gap))

                                Surface(
                                    onClick = { viewModel.cycleRepeatMode() },
                                    shape = RoundedCornerShape(smallRadius),
                                    color = Color.White.copy(alpha = if (repeatMode != 0) 0.2f else 0.08f),
                                    modifier = Modifier.size(small)
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                        Icon(
                                            painter = androidx.compose.ui.res.painterResource(com.vibevault.app.R.drawable.repeat),
                                            contentDescription = "Repeat",
                                            tint = Color.White.copy(alpha = if (repeatMode != 0) 1f else 0.6f),
                                            modifier = Modifier.size(smallIcon)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))

                    // Bottom Action Row (Queue, Sleep Timer, Lyrics)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Queue Pill
                        Surface(
                            onClick = { showQueueSheet = true },
                            shape = RoundedCornerShape(16.dp),
                            color = Color.White.copy(alpha = 0.12f),
                            modifier = Modifier
                                .weight(1f)
                                .liquidTrigger(queueButton)
                                .height(48.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.QueueMusic,
                                    contentDescription = "Queue",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "Queue",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White
                                )
                            }
                        }

                        // Sleep Timer Button
                        val isSleepTimerActive = sleepTimerActive || showSleepTimerDialog
                        Surface(
                            onClick = { showSleepTimerDialog = true },
                            shape = CircleShape,
                            color = if (isSleepTimerActive) dynamicActiveLyricColor else Color.White.copy(alpha = 0.12f),
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                Icon(
                                    Icons.Default.NightsStay,
                                    contentDescription = "Sleep Timer",
                                    tint = if (isSleepTimerActive) Color.Black else Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // Lyrics Pill
                        Surface(
                            onClick = { showInlineLyrics = !showInlineLyrics },
                            shape = RoundedCornerShape(16.dp),
                            color = if (showInlineLyrics) Color.White else Color.White.copy(alpha = 0.12f),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.GraphicEq,
                                    contentDescription = "Lyrics",
                                    tint = if (showInlineLyrics) Color.Black else Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "Lyrics",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (showInlineLyrics) Color.Black else Color.White
                                )
                            }
                        }
                    }
                } else if (useNewPlayerDesign) {
                    val playPauseShape = RoundedCornerShape(50)
                    val sideShape = RoundedCornerShape(50)
                    val playPauseColor = Color.White
                    val playPauseIconColor = Color.Black
                    val sideButtonColor = dynamicButtonContainerColor
                    val sideIconColor = Color.White

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledIconButton(
                            onClick = { viewModel.skipPrevious() },
                            enabled = !isListenTogetherGuest,
                            shape = sideShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = sideButtonColor,
                                contentColor = sideIconColor,
                                disabledContainerColor = sideButtonColor.copy(alpha = 0.4f),
                                disabledContentColor = sideIconColor.copy(alpha = 0.38f)
                            ),
                            modifier = Modifier
                                .height(68.dp)
                                .weight(0.45f)
                        ) {
                            Icon(Icons.Default.SkipPrevious, "Previous", modifier = Modifier.size(32.dp))
                        }

                        Spacer(modifier = Modifier.width(16.dp))

                        FilledIconButton(
                            onClick = {
                                if (isListenTogetherGuest) {
                                    viewModel.toggleMute()
                                } else {
                                    viewModel.togglePlayPause()
                                }
                            },
                            shape = playPauseShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = playPauseColor,
                                contentColor = playPauseIconColor,
                            ),
                            modifier = Modifier
                                .height(68.dp)
                                .weight(1.3f)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                if (isListenTogetherGuest) {
                                    Icon(
                                        painter = androidx.compose.ui.res.painterResource(
                                            if (isMuted) com.vibevault.app.R.drawable.volume_off else com.vibevault.app.R.drawable.volume_up
                                        ),
                                        contentDescription = if (isMuted) "Unmute" else "Mute",
                                        modifier = Modifier.size(32.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (isMuted) "Unmute" else "Mute",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        color = playPauseIconColor
                                    )
                                } else {
                                    if (isStarting) StartingSpinner(26.dp, playPauseIconColor)
                                    else Icon(
                                        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = "Play/Pause",
                                        modifier = Modifier.size(32.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (isStarting) "Loading" else if (isPlaying) "Pause" else "Play",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        color = playPauseIconColor
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(16.dp))

                        FilledIconButton(
                            onClick = { viewModel.skipNext() },
                            enabled = !isListenTogetherGuest,
                            shape = sideShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = sideButtonColor,
                                contentColor = sideIconColor,
                                disabledContainerColor = sideButtonColor.copy(alpha = 0.4f),
                                disabledContentColor = sideIconColor.copy(alpha = 0.38f)
                            ),
                            modifier = Modifier
                                .height(68.dp)
                                .weight(0.45f)
                        ) {
                            Icon(Icons.Default.SkipNext, "Next", modifier = Modifier.size(32.dp))
                        }
                    }

                    Spacer(Modifier.height(32.dp))
                    
                    // Bottom buttons (Queue, Sleep, Lyrics, Shuffle, Repeat)
                    // Bottom buttons (Queue, Sleep, Listen Together, Lyrics, Shuffle, Repeat, More)
                    val buttonSize = 40.dp
                    val iconSize = 22.dp
                    val queueShape = RoundedCornerShape(
                        topStart = 50.dp, bottomStart = 50.dp,
                        topEnd = 3.dp, bottomEnd = 3.dp
                    )
                    val bottomMiddleShape = RoundedCornerShape(3.dp)
                    val moreShape = RoundedCornerShape(
                        topStart = 3.dp, bottomStart = 3.dp,
                        topEnd = 50.dp, bottomEnd = 50.dp
                    )
                    
                    val bottomButtonColor = dynamicButtonContainerColor
                    val activeColor = dynamicActiveLyricColor
                    val bottomIconColor = Color.White
                    
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledIconButton(
                            onClick = { showQueueSheet = true },
                            shape = queueShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = bottomButtonColor,
                                contentColor = bottomIconColor
                            ),
                            modifier = Modifier.liquidTrigger(queueButton).size(buttonSize)
                        ) {
                            Icon(Icons.Default.QueueMusic, "Queue", modifier = Modifier.size(iconSize))
                        }
                        
                        val isSleepTimerActive = sleepTimerActive || showSleepTimerDialog
                        FilledIconButton(
                            onClick = { showSleepTimerDialog = true },
                            shape = bottomMiddleShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = if (isSleepTimerActive) activeColor else bottomButtonColor,
                                contentColor = if (isSleepTimerActive) Color.Black else bottomIconColor
                            ),
                            modifier = Modifier.size(buttonSize)
                        ) {
                            Icon(Icons.Default.AccessTime, "Sleep Timer", modifier = Modifier.size(iconSize))
                        }

                        FilledIconButton(
                            onClick = onListenTogetherClick,
                            shape = bottomMiddleShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = bottomButtonColor,
                                contentColor = bottomIconColor
                            ),
                            modifier = Modifier.size(buttonSize)
                        ) {
                            Icon(
                                painter = androidx.compose.ui.res.painterResource(com.vibevault.app.R.drawable.group),
                                contentDescription = "Listen Together",
                                modifier = Modifier.size(iconSize)
                            )
                        }
                        
                        FilledIconButton(
                            onClick = { showInlineLyrics = !showInlineLyrics },
                            shape = bottomMiddleShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = if (showInlineLyrics) Color.White else bottomButtonColor,
                                contentColor = if (showInlineLyrics) Color.Black else bottomIconColor
                            ),
                            modifier = Modifier.size(buttonSize)
                        ) {
                            Icon(Icons.Default.GraphicEq, "Lyrics", modifier = Modifier.size(iconSize))
                        }
                        
                        FilledIconButton(
                            onClick = { viewModel.toggleShuffle() },
                            shape = bottomMiddleShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = if (shuffleModeEnabled) activeColor else bottomButtonColor,
                                contentColor = if (shuffleModeEnabled) Color.Black else bottomIconColor
                            ),
                            modifier = Modifier.size(buttonSize)
                        ) {
                            Icon(Icons.Default.Shuffle, "Shuffle", modifier = Modifier.size(iconSize))
                        }
                        
                        FilledIconButton(
                            onClick = { viewModel.cycleRepeatMode() },
                            shape = bottomMiddleShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = if (repeatMode != 0) activeColor else bottomButtonColor,
                                contentColor = if (repeatMode != 0) Color.Black else bottomIconColor
                            ),
                            modifier = Modifier.size(buttonSize)
                        ) {
                            Icon(
                                if (repeatMode == 2) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                "Repeat",
                                modifier = Modifier.size(iconSize)
                            )
                        }
                        
                        FilledIconButton(
                            onClick = { openOptions(bottomOptionsButton) },
                            shape = moreShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = bottomButtonColor,
                                contentColor = bottomIconColor
                            ),
                            modifier = Modifier.liquidTrigger(bottomOptionsButton).size(buttonSize)
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "More Options",
                                modifier = Modifier.size(iconSize)
                            )
                        }
                    }
                } else {
                    // ---- BitChord Classic Playback Controls ----
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Previous (<<)
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .clickable(enabled = !isListenTogetherGuest) { viewModel.skipPrevious() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FastRewind,
                                contentDescription = "Previous",
                                tint = if (isListenTogetherGuest) Color.White.copy(alpha = 0.38f) else Color.White,
                                modifier = Modifier.size(44.dp)
                            )
                        }

                        // Play/Pause (or Sound/Mute toggle for guest)
                        Box(
                            modifier = Modifier
                                .size(74.dp)
                                .clip(CircleShape)
                                .clickable {
                                    if (isListenTogetherGuest) {
                                        viewModel.toggleMute()
                                    } else {
                                        viewModel.togglePlayPause()
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (isListenTogetherGuest) {
                                Icon(
                                    painter = androidx.compose.ui.res.painterResource(
                                        if (isMuted) com.vibevault.app.R.drawable.volume_off else com.vibevault.app.R.drawable.volume_up
                                    ),
                                    contentDescription = if (isMuted) "Unmute" else "Mute",
                                    tint = Color.White,
                                    modifier = Modifier.size(54.dp)
                                )
                            } else if (isStarting) {
                                StartingSpinner(46.dp, Color.White)
                            } else {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (isPlaying) "Pause" else "Play",
                                    tint = Color.White,
                                    modifier = Modifier.size(62.dp)
                                )
                            }
                        }

                        // Next (>>)
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .clickable(enabled = !isListenTogetherGuest) { viewModel.skipNext() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FastForward,
                                contentDescription = "Next",
                                tint = if (isListenTogetherGuest) Color.White.copy(alpha = 0.38f) else Color.White,
                                modifier = Modifier.size(44.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(18.dp))

                    // ---- BitChord Volume Slider ----
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeDown,
                            contentDescription = "Volume Down",
                            tint = Color.White.copy(alpha = 0.5f),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        BitChordThinSlider(
                            value = systemVolume,
                            onValueChange = {
                                systemVolume = it
                                audioManager?.let { am ->
                                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                    am.setStreamVolume(AudioManager.STREAM_MUSIC, (it * max).toInt(), 0)
                                }
                            },
                            idleHeight = 6.dp,
                            activeHeight = 10.dp,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(10.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Volume Up",
                            tint = Color.White.copy(alpha = 0.5f),
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Spacer(Modifier.height(22.dp))

                    // ---- BitChord Bottom Action Bar (Shuffle · Repeat · Infinity · Queue) ----
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Shuffle
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(if (shuffleModeEnabled) Color.White.copy(alpha = 0.20f) else Color.Transparent)
                                .clickable { viewModel.toggleShuffle() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = BitChordIcons.Shuffle,
                                contentDescription = "Shuffle",
                                tint = Color.White.copy(alpha = if (shuffleModeEnabled) 1f else 0.75f),
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        // Repeat
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(if (repeatMode != 0) Color.White.copy(alpha = 0.20f) else Color.Transparent)
                                .clickable { viewModel.cycleRepeatMode() },
                            contentAlignment = Alignment.Center
                        ) {
                            if (repeatMode == 2) {
                                Text(
                                    text = "1",
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            } else {
                                Icon(
                                    imageVector = BitChordIcons.Repeat,
                                    contentDescription = "Repeat",
                                    tint = Color.White.copy(alpha = if (repeatMode != 0) 1f else 0.75f),
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }

                        // AutoPlay / Infinity
                        var autoPlayActive by remember { mutableStateOf(true) }
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(if (autoPlayActive) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f))
                                .clickable { autoPlayActive = !autoPlayActive },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = BitChordIcons.Infinity,
                                contentDescription = "AutoPlay",
                                tint = Color.White.copy(alpha = if (autoPlayActive) 1f else 0.7f),
                                modifier = Modifier.size(26.dp)
                            )
                        }

                        // Queue
                        Box(
                            modifier = Modifier
                                .liquidTrigger(queueButton)
                                .size(44.dp)
                                .clip(CircleShape)
                                .clickable { showQueueSheet = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = "Queue",
                                tint = Color.White.copy(alpha = 0.75f),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
            }

            // Fullscreen Obsidian-Music Lyrics Morph Overlay (Obsidian / Kinetic / Timeline)
            if (isLyricsVisible) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(14f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                ) {
                    // Kinetic Hero Artwork Morph (blooms artwork into Kinetic center disc during spring open)
                    if (obsidianLyricsStyle == ObsidianLyricsStyle.KINETIC && lyricsAnimProgress < 0.96f) {
                        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                            val statusTopDp = WindowInsets.statusBars.union(WindowInsets.displayCutout)
                                .only(WindowInsetsSides.Top).asPaddingValues().calculateTopPadding()
                            val navBottomDp = WindowInsets.navigationBars
                                .only(WindowInsetsSides.Bottom).asPaddingValues().calculateBottomPadding()
                            val discGeo = com.vibevault.app.ui.screens.lyrics.resolveKineticDiscGeometry(
                                screenWidthDp = maxWidth,
                                screenHeightDp = maxHeight,
                                statusTopDp = statusTopDp,
                                navBottomDp = navBottomDp
                            )
                            val p = lyricsAnimProgress.coerceIn(0f, 1f)
                            val eased = FastOutSlowInEasing.transform(p)
                            val spinP = ((p - 0.42f) / 0.58f).coerceIn(0f, 1f)
                            val fadeOut = ((p - 0.72f) / 0.24f).coerceIn(0f, 1f)
                            val morphSize = androidx.compose.ui.unit.lerp(maxWidth - 48.dp, discGeo.diameterDp, eased)
                            val morphOffsetY = androidx.compose.ui.unit.lerp(
                                statusTopDp + 84.dp,
                                discGeo.topYDp,
                                eased
                            )
                            val heroZoom = 1f + (0.04f * eased) + (0.06f * sin(spinP * PI.toFloat()))
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = morphOffsetY.coerceAtLeast(0.dp))
                                    .size(morphSize)
                                    .graphicsLayer {
                                        alpha = ((p / 0.22f).coerceIn(0f, 1f)) * (1f - fadeOut)
                                        rotationZ = spinP * 10f
                                        scaleX = heroZoom
                                        scaleY = heroZoom
                                        compositingStrategy = CompositingStrategy.Offscreen
                                    }
                                    .clip(RoundedCornerShape(morphSize * (0.10f + 0.40f * eased)))
                            ) {
                                AsyncImage(
                                    model = track.albumImageUrl.resize(1200, 1200),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }

                    // Full-bleed Obsidian Lyrics Host (matches Obsidian PlayerScreen L3594 transform)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val lp = lyricsAnimProgress.coerceIn(0f, 1f)
                                alpha = lp
                                translationY = size.height * 0.12f * (1f - lp)
                            }
                    ) {
                        com.vibevault.app.ui.screens.lyrics.ObsidianLyricsHost(
                            style = obsidianLyricsStyle,
                            trackId = track.id,
                            lyrics = obsidianLyricsState.lines,
                            currentPositionFlow = viewModel.currentPosition,
                            isPlaying = isPlaying,
                            onSeek = { viewModel.seekTo(it) },
                            artworkUri = track.albumImageUrl,
                            lyricsBlur = appleMusicLyricsBlur,
                            syncedLyrics = true,
                            currentSource = obsidianLyricsState.currentSource,
                            displaySource = obsidianLyricsState.displaySource,
                            isLoading = obsidianLyricsState.isLoading,
                            lyricsProviderStates = obsidianLyricsState.providerStates,
                            onSelectLyricsProvider = { viewModel.selectLyricsProvider(it) },
                            onRefreshLyricsProviders = { viewModel.refreshLyricsProviders() },
                            showProviderPill = true,
                            revealOpen = showInlineLyrics,
                            hazeState = lyricsHazeState,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    // Obsidian Floating Top Header (Close X button + Style Pill)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(horizontal = 24.dp)
                            .height(72.dp)
                            .graphicsLayer { alpha = lyricsAnimProgress.coerceIn(0f, 1f) }
                            .zIndex(20f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .pressableScale(enabled = showInlineLyrics)
                                .clip(CircleShape)
                                .optimizedHazeEffect(
                                    state = lyricsHazeState,
                                    style = HazeStyle(
                                        backgroundColor = Color.Transparent,
                                        tints = listOf(HazeTint(Color.White.copy(alpha = 0.08f))),
                                        blurRadius = 24.dp,
                                        noiseFactor = 0f,
                                        fallbackTint = HazeTint(Color.Transparent)
                                    )
                                ) {
                                    inputScale = HazeInputScale.Fixed(0.5f)
                                    canDrawArea = { true }
                                }
                                .background(Color.White.copy(alpha = 0.08f), CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    enabled = showInlineLyrics,
                                    onClick = { showInlineLyrics = false }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close Lyrics",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            com.vibevault.app.ui.screens.lyrics.ObsidianLyricsStyleSwitcher(
                                selectedStyle = obsidianLyricsStyle,
                                onSelectStyle = { onObsidianLyricsStyleChange(it) }
                            )
                        }
                    }
                }
            }
        }
    }

    QueueBottomSheet(
        visible = showQueueSheet,
        popup = queuePopup,
        hazeState = popupHazeState,
        queue = queue,
        currentIndex = currentIndex,
        isPlaying = isPlaying,
        onDismiss = { showQueueSheet = false },
        onTrackIndexClick = viewModel::playTrackAtIndex,
        onRemoveTrack = viewModel::removeTrackAt,
        onMoveTrack = viewModel::moveQueueItem
    )

    val webState = viewModel.webState.collectAsStateWithLifecycle()
    // Spotify's own player decides the source and quality of its songs.
    val hasSources by remember { derivedStateOf { webState.value.track == null } }
    PlayerMenuBottomSheet(
        visible = showPlaylistMenu,
        popup = optionsPopup,
        hazeState = popupHazeState,
        triggerIcon = if (useNewPlayerDesign && !useMinimalisticPlayerDesign) Icons.Default.MoreVert else Icons.Rounded.MoreHoriz,
        track = track,
        isLiked = localIsLiked,
        onToggleLike = {
            localIsLiked = !localIsLiked
            viewModel.toggleLike()
        },
        onDismiss = { showPlaylistMenu = false },
        onViewArtist = { artistName ->
            onBackClick()
            onArtistClick(artistName)
        },
        onViewAlbum = { albumTarget ->
            onBackClick()
            onAlbumClick(albumTarget)
        },
        onOpenEqualizer = {
            showEqualizerDialog = true
        },
        onAddToPlaylist = {
            showAddToPlaylistDialog = true
        },
        onPlayNext = { t ->
            viewModel.playNext(t)
        },
        onAddToQueue = { t ->
            viewModel.addToQueue(t)
        },
        onShowDetails = {
            showSongDetailsDialog = true
        },
        sleepTimerActive = sleepTimerActive,
        onStartSleepTimer = viewModel::startSleepTimer,
        onStopSleepTimer = viewModel::clearSleepTimer,
        onDownloadToFolder = viewModel::downloadToFolder,
        onUpgradeQuality = if (hasSources) viewModel::upgradeQuality else null,
        onOriginalAudio = if (hasSources) viewModel::useOriginalAudio else null,
        audioFormat = audioFormatInfo
    )
    }

    if (showSleepTimerDialog) {
        SleepTimerDialog(
            onDismiss = { showSleepTimerDialog = false },
            onConfirm = { minutes ->
                viewModel.startSleepTimer(minutes)
            }
        )
    }

    if (showLyricsSheet) {
        LyricsBottomSheet(
            track = track,
            viewModel = viewModel,
            onDismiss = { showLyricsSheet = false }
        )
    }

    if (showSongDetailsDialog) {
        SongDetailsDialog(
            track = track,
            onDismiss = { showSongDetailsDialog = false }
        )
    }

    if (showEqualizerDialog) {
        EqualizerModalDialog(
            track = track,
            onDismiss = { showEqualizerDialog = false }
        )
    }
}

fun formatTime(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
}

@Composable
private fun PlayerLiveLyricStripSection(
    lyricsList: List<com.vibevault.app.data.lyrics.LyricsEntry>,
    isLoadingLyrics: Boolean,
    positionFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    isPlaying: Boolean,
    durationMs: Long,
    trackKey: String,
    onClick: () -> Unit,
) {
    val position by positionFlow.collectAsStateWithLifecycle()
    BitChordLiveLyricStrip(
        lyricsList = lyricsList,
        isLoadingLyrics = isLoadingLyrics,
        positionMs = position,
        isPlaying = isPlaying,
        durationMs = durationMs,
        trackKey = trackKey,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerProgressSection(
    positionFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    durationMs: Long,
    trackDurationMs: Long,
    isPlaying: Boolean,
    isListenTogetherGuest: Boolean,
    useNewPlayerDesign: Boolean,
    useMinimalisticPlayerDesign: Boolean,
    sliderStyle: SliderStyle,
    squigglySlider: Boolean,
    playerBackground: PlayerBackgroundStyle,
    audioFormatInfo: String,
    onSeekTo: (Long) -> Unit,
    onShowSongDetails: () -> Unit,
    onScrubbingPositionMs: ((Long?) -> Unit)? = null,
) {
    val position by positionFlow.collectAsStateWithLifecycle()
    var isDragging by remember { mutableStateOf(false) }
    var dragPosition by remember { mutableStateOf(0f) }

    val safeDuration = (if (durationMs > 0) durationMs else trackDurationMs).toFloat().coerceAtLeast(1f)
    val displayPosition = if (isDragging) dragPosition else position.toFloat()

    val activeSliderColor = if (useNewPlayerDesign) Color.White else Color.White.copy(alpha = 0.7f)
    val inactiveSliderColor = if (useNewPlayerDesign) Color.White.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.3f)

    if (!useNewPlayerDesign && !useMinimalisticPlayerDesign && sliderStyle == SliderStyle.DEFAULT) {
        BitChordThinSlider(
            value = (displayPosition / safeDuration).coerceIn(0f, 1f),
            onValueChange = { fraction ->
                isDragging = true
                dragPosition = fraction * safeDuration
            },
            onValueChangeFinished = {
                isDragging = false
                if (!isListenTogetherGuest) {
                    onSeekTo(dragPosition.toLong())
                }
            },
            idleHeight = 6.dp,
            activeHeight = 10.dp,
            activeColor = Color.White.copy(alpha = 0.95f),
            inactiveColor = Color.White.copy(alpha = 0.25f)
        )
    } else {
        when (sliderStyle) {
            SliderStyle.DEFAULT -> {
                Slider(
                    value = displayPosition.coerceIn(0f, safeDuration),
                    onValueChange = {
                        isDragging = true
                        dragPosition = it
                    },
                    onValueChangeFinished = {
                        isDragging = false
                        if (!isListenTogetherGuest) {
                            onSeekTo(dragPosition.toLong())
                        }
                    },
                    valueRange = 0f..safeDuration,
                    colors = SliderDefaults.colors(
                        thumbColor = activeSliderColor,
                        activeTrackColor = activeSliderColor,
                        inactiveTrackColor = inactiveSliderColor
                    )
                )
            }
            SliderStyle.SLIM -> {
                val trackInteractionSource = remember { MutableInteractionSource() }
                val isTrackDragged by trackInteractionSource.collectIsDraggedAsState()
                val isTrackPressed by trackInteractionSource.collectIsPressedAsState()
                val isTrackActive = (isTrackDragged || isTrackPressed) && !useNewPlayerDesign

                val trackHeight by animateDpAsState(
                    targetValue = if (isTrackActive) 16.dp else 10.dp,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium
                    ),
                    label = "trackHeight"
                )

                Slider(
                    value = displayPosition.coerceIn(0f, safeDuration),
                    onValueChange = {
                        isDragging = true
                        dragPosition = it
                    },
                    onValueChangeFinished = {
                        isDragging = false
                        if (!isListenTogetherGuest) {
                            onSeekTo(dragPosition.toLong())
                        }
                    },
                    valueRange = 0f..safeDuration,
                    interactionSource = trackInteractionSource,
                    thumb = { Spacer(modifier = Modifier.size(0.dp)) },
                    track = { sliderState ->
                        com.vibevault.app.ui.components.PlayerSliderTrack(
                            sliderState = sliderState,
                            trackHeight = trackHeight,
                            colors = com.vibevault.app.ui.theme.PlayerSliderColors.getSliderColors(
                                activeColor = activeSliderColor,
                                playerBackground = playerBackground,
                                useDarkTheme = true
                            )
                        )
                    }
                )
            }
            SliderStyle.WAVY -> {
                if (squigglySlider) {
                    com.vibevault.app.ui.components.SquigglySlider(
                        value = displayPosition.coerceIn(0f, safeDuration),
                        onValueChange = {
                            isDragging = true
                            dragPosition = it
                        },
                        onValueChangeFinished = {
                            isDragging = false
                            if (!isListenTogetherGuest) {
                                onSeekTo(dragPosition.toLong())
                            }
                        },
                        valueRange = 0f..safeDuration,
                        isPlaying = isPlaying,
                        colors = com.vibevault.app.ui.theme.PlayerSliderColors.getSliderColors(
                            activeColor = activeSliderColor,
                            playerBackground = playerBackground,
                            useDarkTheme = true
                        )
                    )
                } else {
                    com.vibevault.app.ui.components.WavySlider(
                        value = displayPosition.coerceIn(0f, safeDuration),
                        onValueChange = {
                            isDragging = true
                            dragPosition = it
                        },
                        onValueChangeFinished = {
                            isDragging = false
                            if (!isListenTogetherGuest) {
                                onSeekTo(dragPosition.toLong())
                            }
                        },
                        valueRange = 0f..safeDuration,
                        isPlaying = isPlaying,
                        colors = com.vibevault.app.ui.theme.PlayerSliderColors.getSliderColors(
                            activeColor = activeSliderColor,
                            playerBackground = playerBackground,
                            useDarkTheme = true
                        )
                    )
                }
            }
            SliderStyle.OBSIDIAN -> {
                com.vibevault.app.ui.components.ObsidianSlider(
                    value = (displayPosition / safeDuration).coerceIn(0f, 1f),
                    onValueChange = { progress ->
                        val targetMs = (progress * safeDuration).toLong()
                        isDragging = false
                        dragPosition = targetMs.toFloat()
                        onScrubbingPositionMs?.invoke(null)
                        if (!isListenTogetherGuest) {
                            onSeekTo(targetMs)
                        }
                    },
                    activeColor = Color.White,
                    inactiveColor = Color.White.copy(alpha = 0.15f),
                    thumbColor = Color.White,
                    enabled = !isListenTogetherGuest,
                    onScrubbingChange = { scrubbing, progress ->
                        isDragging = scrubbing
                        val targetMs = (progress * safeDuration).toLong()
                        dragPosition = targetMs.toFloat()
                        onScrubbingPositionMs?.invoke(if (scrubbing) targetMs else null)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            formatTime(displayPosition.toLong()),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.55f)
        )

        if (!useMinimalisticPlayerDesign) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onShowSongDetails() }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.size(13.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = audioFormatInfo,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White.copy(alpha = 0.55f)
                )
            }
        }

        Text(
            formatTime(safeDuration.toLong()),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.55f)
        )
    }
}
