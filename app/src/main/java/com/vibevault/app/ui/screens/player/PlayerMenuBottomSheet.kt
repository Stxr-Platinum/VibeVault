package com.vibevault.app.ui.screens.player

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.vibevault.app.R
import com.vibevault.app.domain.model.Track
import com.vibevault.app.ui.components.LocalAddToSpotify
import com.vibevault.app.ui.obsidian.LiquidPopup
import com.vibevault.app.ui.obsidian.LiquidPopupState
import dev.chrisbanes.haze.HazeState

private enum class OptionsPage(val title: String) {
    MAIN("Options"),
    TIMER("Sleep Timer"),
    CUSTOM_TIMER("Sleep Timer"),
    STOP_TIMER("Cancel Sleep Timer"),
}

/** A null callback hides its row. [onStartSleepTimer] takes minutes, or [SLEEP_AT_SONG_END]. */
@Composable
fun PlayerMenuBottomSheet(
    visible: Boolean,
    popup: LiquidPopupState,
    hazeState: HazeState,
    triggerIcon: ImageVector,
    track: Track,
    isLiked: Boolean,
    onToggleLike: () -> Unit,
    onDismiss: () -> Unit,
    onViewArtist: (String) -> Unit,
    onViewAlbum: (String) -> Unit,
    onOpenEqualizer: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onShowDetails: () -> Unit,
    sleepTimerActive: Boolean,
    onStartSleepTimer: (Int) -> Unit,
    onStopSleepTimer: () -> Unit,
    onDownloadToFolder: (Track, Uri) -> Unit,
    onUpgradeQuality: (() -> Unit)? = null,
    onOriginalAudio: (() -> Unit)? = null,
    audioFormat: String? = null
) {
    val context = LocalContext.current
    val isLocal = track.source == "local" || track.localPath != null
    // The song can change while the folder picker is open.
    var trackToDownload by remember { mutableStateOf(track) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) {
            onDownloadToFolder(trackToDownload, folder)
            onDismiss()
        }
    }

    fun thenClose(action: () -> Unit) = {
        onDismiss()
        action()
    }

    LiquidPopup(
        visible = visible,
        state = popup,
        name = "Options",
        hazeState = hazeState,
        onDismissRequest = onDismiss,
        triggerIcon = { Icon(triggerIcon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp)) },
        modifier = Modifier
            .fillMaxWidth(0.85f)
            .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.85f).dp)
    ) {
        var page by remember { mutableStateOf(OptionsPage.MAIN) }
        BackHandler(enabled = visible && page != OptionsPage.MAIN) {
            page = if (page == OptionsPage.CUSTOM_TIMER) OptionsPage.TIMER else OptionsPage.MAIN
        }

        Text(
            text = page.title,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp),
            color = Color.White,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .semantics { heading() }
        )
        Spacer(modifier = Modifier.height(12.dp))
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                val side = if (targetState > initialState) 1 else -1
                (fadeIn(spring(stiffness = 300f)) + slideInHorizontally(spring(stiffness = 300f)) { side * it / 2 }) togetherWith
                    (fadeOut(spring(stiffness = 300f)) + slideOutHorizontally(spring(stiffness = 300f)) { -side * it / 2 })
            },
            modifier = Modifier.weight(1f, fill = false),
            label = "optionsPage"
        ) { shownPage ->
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                when (shownPage) {
                    OptionsPage.TIMER -> SleepTimerPresets(
                        onStart = { minutes -> thenClose { onStartSleepTimer(minutes) }() },
                        onCustom = { page = OptionsPage.CUSTOM_TIMER }
                    )
                    OptionsPage.CUSTOM_TIMER -> CustomSleepTimer { minutes -> thenClose { onStartSleepTimer(minutes) }() }
                    OptionsPage.STOP_TIMER -> StopSleepTimer(
                        onKeep = { page = OptionsPage.MAIN },
                        onStop = thenClose(onStopSleepTimer)
                    )
                    OptionsPage.MAIN -> {
                        MenuItemRow(
                            icon = rememberVectorPainter(if (sleepTimerActive) Icons.Rounded.Close else Icons.Rounded.Bedtime),
                            title = if (sleepTimerActive) "Cancel Sleep Timer" else "Sleep Timer",
                            tint = if (sleepTimerActive) MaterialTheme.colorScheme.primary else Color.White,
                            onClick = { page = if (sleepTimerActive) OptionsPage.STOP_TIMER else OptionsPage.TIMER }
                        )
                        MenuItemRow(
                            icon = rememberVectorPainter(Icons.Rounded.FileDownload),
                            title = "Download to Folder",
                            subtitle = "Not available for local files".takeIf { isLocal },
                            enabled = !isLocal,
                            onClick = {
                                trackToDownload = track
                                try {
                                    folderPicker.launch(null)
                                } catch (e: ActivityNotFoundException) {
                                    Toast.makeText(context, "This device has no folder picker", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                        if (onUpgradeQuality != null) {
                            MenuItemRow(
                                icon = rememberVectorPainter(Icons.Rounded.AutoAwesome),
                                title = "Upgrade Quality",
                                subtitle = when {
                                    isLocal -> "Not available for local files"
                                    audioFormat.isNullOrBlank() -> "Retry lossless / Hi-Res audio"
                                    else -> "Playing $audioFormat · Retry lossless"
                                },
                                enabled = !isLocal,
                                tint = MaterialTheme.colorScheme.primary,
                                onClick = thenClose(onUpgradeQuality)
                            )
                        }
                        if (onOriginalAudio != null) {
                            MenuItemRow(
                                icon = rememberVectorPainter(Icons.Rounded.MusicNote),
                                title = "Original Audio",
                                subtitle = if (isLocal) "Already using local audio" else "Switch to real audio without upgrade",
                                enabled = !isLocal,
                                onClick = thenClose(onOriginalAudio)
                            )
                        }

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.08f),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )

                        SongRow(track, isLiked, onToggleLike)
                        MenuItemRow(
                            icon = painterResource(R.drawable.person),
                            title = "View Artist",
                            subtitle = track.artist,
                            onClick = thenClose { onViewArtist(track.artist) }
                        )
                        if (!track.isVideo && (!track.albumId.isNullOrBlank() || (track.album.isNotBlank() && track.album != "Unknown Album" && track.album != "Unknown"))) {
                            MenuItemRow(
                                icon = painterResource(R.drawable.album),
                                title = "View Album",
                                subtitle = track.album.ifBlank { "View album details" },
                                onClick = thenClose { onViewAlbum(track.albumId?.takeIf { it.isNotBlank() } ?: track.album) }
                            )
                        }
                        MenuItemRow(
                            icon = painterResource(R.drawable.playlist_add),
                            title = "Add to Playlist",
                            onClick = thenClose(onAddToPlaylist)
                        )
                        LocalAddToSpotify.current?.let { addToSpotify ->
                            MenuItemRow(
                                icon = painterResource(R.drawable.spotify),
                                title = "Add to Spotify Playlist",
                                onClick = thenClose { addToSpotify(track) }
                            )
                        }
                        MenuItemRow(
                            icon = painterResource(R.drawable.queue_music),
                            title = "Play Next",
                            onClick = thenClose {
                                onPlayNext(track)
                                Toast.makeText(context, "Playing next in queue", Toast.LENGTH_SHORT).show()
                            }
                        )
                        MenuItemRow(
                            icon = painterResource(R.drawable.add),
                            title = "Add to Queue",
                            onClick = thenClose {
                                onAddToQueue(track)
                                Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                            }
                        )
                        MenuItemRow(
                            icon = painterResource(R.drawable.viviequlizer),
                            title = "Equalizer",
                            onClick = thenClose(onOpenEqualizer)
                        )
                        MenuItemRow(
                            icon = painterResource(R.drawable.share),
                            title = "Share",
                            onClick = thenClose {
                                val shareUrl = "https://music.youtube.com/watch?v=${track.id}"
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, track.title)
                                    putExtra(Intent.EXTRA_TEXT, "Listen to \"${track.title}\" by ${track.artist}: $shareUrl")
                                }
                                context.startActivity(Intent.createChooser(sendIntent, "Share Track"))
                            }
                        )
                        MenuItemRow(
                            icon = painterResource(R.drawable.info),
                            title = "Song Info / Details",
                            onClick = thenClose(onShowDetails)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SongRow(track: Track, isLiked: Boolean, onToggleLike: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = track.albumImageUrl,
            contentDescription = null,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(6.dp)),
            contentScale = ContentScale.Crop
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = track.artist,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.65f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onToggleLike) {
            Icon(
                imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                contentDescription = "Like Song",
                tint = if (isLiked) MaterialTheme.colorScheme.primary else Color.White,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun MenuItemRow(
    icon: Painter,
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    tint: Color = Color.White,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = icon,
            contentDescription = null,
            tint = if (enabled) tint else Color.White.copy(alpha = 0.4f),
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White.copy(alpha = if (enabled) 1f else 0.4f)
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = if (enabled) 0.65f else 0.3f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private const val SLEEP_AT_SONG_END = -1

@Composable
private fun SleepTimerPresets(onStart: (Int) -> Unit, onCustom: () -> Unit) {
    val presets = listOf(
        "5 minutes" to 5,
        "15 minutes" to 15,
        "30 minutes" to 30,
        "45 minutes" to 45,
        "1 hour" to 60,
        "Stop at end of track" to SLEEP_AT_SONG_END,
    )
    presets.forEach { (label, minutes) -> TimerRow(label, onClick = { onStart(minutes) }) }
    HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 16.dp))
    TimerRow("Custom", onClick = onCustom) {
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = Color.Gray)
    }
}

@Composable
private fun TimerRow(label: String, onClick: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = Color.White,
            modifier = Modifier.weight(1f)
        )
        trailing()
    }
}

@Composable
private fun ColumnScope.CustomSleepTimer(onStart: (Int) -> Unit) {
    var text by remember { mutableStateOf("15") }
    val minutes = text.toIntOrNull()?.takeIf { it > 0 }
    OutlinedTextField(
        value = text,
        onValueChange = { typed -> if (typed.length <= 4 && typed.all { it in '0'..'9' }) text = typed },
        textStyle = TextStyle(color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        suffix = { Text("min", color = Color.Gray, fontSize = 20.sp) },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = Color.White.copy(alpha = 0.3f)
        ),
        modifier = Modifier
            .align(Alignment.CenterHorizontally)
            .padding(vertical = 24.dp)
            .width(160.dp)
            .semantics { contentDescription = "Minutes" }
    )
    Button(
        onClick = { minutes?.let(onStart) },
        enabled = minutes != null,
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(vertical = 16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text("Start Timer", fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}

@Composable
private fun StopSleepTimer(onKeep: () -> Unit, onStop: () -> Unit) {
    Text(
        text = "Are you sure you want to turn off the sleep timer?",
        style = MaterialTheme.typography.bodyLarge,
        color = Color.White.copy(alpha = 0.8f)
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp),
        horizontalArrangement = Arrangement.End
    ) {
        TextButton(onClick = onKeep) { Text("Cancel", color = Color.White) }
        Spacer(Modifier.width(8.dp))
        Button(
            onClick = onStop,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626), contentColor = Color.White)
        ) {
            Text("Stop Timer")
        }
    }
}
