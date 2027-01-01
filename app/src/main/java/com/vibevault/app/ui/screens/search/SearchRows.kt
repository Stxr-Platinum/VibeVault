// Layout adapted from Obsidian Music (features/search/SearchScreen.kt), GPL-3.0.
package com.vibevault.app.ui.screens.search

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.music.innertube.YouTube
import com.music.innertube.models.AlbumItem
import com.music.innertube.models.ArtistItem
import com.music.innertube.models.PlaylistItem
import com.music.innertube.models.SongItem
import com.music.innertube.models.YTItem
import com.music.innertube.pages.SearchSummaryPage
import com.vibevault.app.domain.model.Track
import com.vibevault.app.ui.components.SongMenuButton
import com.vibevault.app.ui.haptics.Haptic
import com.vibevault.app.ui.haptics.rememberHaptics
import kotlin.math.abs

/** What is playing, for the rows that show it. */
data class RowPlayback(val trackId: String? = null, val isPlaying: Boolean = false, val onToggle: () -> Unit = {})

internal class ResultSection(val title: String, val filter: YouTube.SearchFilter, val items: List<YTItem>)

/** The best hit: YouTube's own when it is an artist, an album or a playlist, otherwise the first song shown. */
internal fun SearchSummaryPage.topMatch(): YTItem? =
    summaries.firstOrNull { it.title != SPOTIFY_SECTION }?.items?.firstOrNull()?.takeIf { it !is SongItem }
        ?: summaries.firstOrNull()?.items?.firstOrNull()

/** "All" as Obsidian shows it: a few of every kind, videos filling up when there are few songs. */
internal fun SearchSummaryPage.sections(): List<ResultSection> {
    val top = topMatch()?.takeIf { it !is SongItem }
    val rows = summaries.flatMap { it.items }.distinctBy { it.id }.filter { it.id != top?.id }
    val (videos, songs) = rows.filterIsInstance<SongItem>().partition { it.isVideoSong }
    val topSongs = (songs + videos).take(8)
    return listOf(
        ResultSection("Songs", YouTube.SearchFilter.FILTER_SONG, topSongs),
        ResultSection("Artists", YouTube.SearchFilter.FILTER_ARTIST, rows.filterIsInstance<ArtistItem>().take(6)),
        ResultSection("Albums", YouTube.SearchFilter.FILTER_ALBUM, rows.filterIsInstance<AlbumItem>().take(6)),
        ResultSection("Videos", YouTube.SearchFilter.FILTER_VIDEO, (videos - topSongs.toSet()).take(6)),
        ResultSection("Playlists", YouTube.SearchFilter.FILTER_FEATURED_PLAYLIST, rows.filterIsInstance<PlaylistItem>().take(6)),
    ).filter { it.items.isNotEmpty() }
}

internal const val SPOTIFY_SECTION = "Spotify"

private val FILTERS = listOf(
    null to "All",
    YouTube.SearchFilter.FILTER_SONG to "Songs",
    YouTube.SearchFilter.FILTER_VIDEO to "Videos",
    YouTube.SearchFilter.FILTER_ALBUM to "Albums",
    YouTube.SearchFilter.FILTER_ARTIST to "Artists",
    YouTube.SearchFilter.FILTER_FEATURED_PLAYLIST to "Playlists",
)

@Composable
internal fun SearchFilterTabs(selected: YouTube.SearchFilter?, onSelect: (YouTube.SearchFilter?) -> Unit) {
    val state = rememberLazyListState()
    // "See all" can pick a chip that is off the edge.
    LaunchedEffect(selected) { state.animateScrollToItem((FILTERS.indexOfFirst { it.first == selected } - 1).coerceAtLeast(0)) }
    LazyRow(
        state = state,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(FILTERS) { (filter, label) ->
            val on = filter == selected
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                color = if (on) Color(0xFF0F111A) else Color(0xFFCBD5E1),
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (on) Color.White else Color(0xFF1E212E))
                    .clickable { onSelect(filter) }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }
    }
}

/** A line to search for; the arrow puts it in the bar without searching. */
@Composable
internal fun SuggestionRow(term: String, isQueryAction: Boolean, onFill: (() -> Unit)?, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 6.dp)
            .heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Text(
            text = if (isQueryAction) "Search \"$term\"" else term,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onFill != null) {
            IconButton(onClick = onFill, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Rounded.NorthWest,
                    contentDescription = "Fill suggestion",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
internal fun SearchHeading(title: String, onSeeAll: (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        if (onSeeAll != null) {
            Text(
                text = "See all",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onSeeAll).padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
internal fun TopMatchCard(
    item: YTItem,
    playback: RowPlayback,
    onTrackClick: (String, List<Track>) -> Unit,
    onPlaylistClick: (String) -> Unit,
    onArtistClick: (String) -> Unit,
    onPlay: (SongItem) -> Unit,
) {
    val current = item is SongItem && item.id == playback.trackId
    val open = { item.open(onTrackClick, onPlaylistClick, onArtistClick, onPlay) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF22242B).copy(alpha = 0.85f))
            .clickable(onClick = open)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumbnail(item, 76.dp, 12.dp, playing = current && playback.isPlaying)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.title,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = if (current) MaterialTheme.colorScheme.primary else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(item.details(withKind = true), fontSize = 13.sp, color = Color(0xFF94A3B8), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        if (item is SongItem) {
            PlayCircle(current && playback.isPlaying, 46.dp, 24.dp, Color.White, Color.Black, onClick = if (current) playback.onToggle else open)
        } else {
            KindBadge(item.kind())
        }
    }
}

/** One result. [typing]: in the list under the bar while typing, where songs have no play button and say what they are. */
@Composable
internal fun SearchRow(
    item: YTItem,
    playback: RowPlayback,
    onTrackClick: (String, List<Track>) -> Unit,
    onPlaylistClick: (String) -> Unit,
    onArtistClick: (String) -> Unit,
    onSwipeToQueue: ((Track) -> Unit)?,
    onPlay: (SongItem) -> Unit,
    typing: Boolean = false,
) {
    val current = item is SongItem && item.id == playback.trackId
    val open = { item.open(onTrackClick, onPlaylistClick, onArtistClick, onPlay) }
    SwipeToQueueTrackRow(onSwipeToQueue = if (item is SongItem && onSwipeToQueue != null) ({ onSwipeToQueue(item.toSearchTrack()) }) else null) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable(onClick = open).padding(start = 20.dp, end = if (typing && item is SongItem) 12.dp else 20.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Thumbnail(item, 52.dp, 8.dp, playing = current && playback.isPlaying)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = item.details(withKind = typing),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(4.dp))
            if (item is SongItem) {
                SongMenuButton(item.toSearchTrack(), onSwipeToQueue)
                if (!typing) {
                    PlayCircle(
                        playing = current && playback.isPlaying,
                        size = 36.dp,
                        iconSize = 18.dp,
                        container = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                        tint = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        onClick = if (current) playback.onToggle else open,
                    )
                }
            } else {
                KindBadge(item.kind())
            }
        }
    }
}

@Composable
internal fun SearchMessage(text: String, onRetry: (() -> Unit)? = null) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 60.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (onRetry != null) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onRetry) { Text("Try again") }
        }
    }
}

private fun YTItem.open(
    onTrackClick: (String, List<Track>) -> Unit,
    onPlaylistClick: (String) -> Unit,
    onArtistClick: (String) -> Unit,
    onPlay: (SongItem) -> Unit,
) = when (this) {
    is SongItem -> {
        onPlay(this)
        onTrackClick(id, listOf(toSearchTrack()))
    }
    is AlbumItem -> onPlaylistClick("album:$id")
    is ArtistItem -> onArtistClick(title)
    is PlaylistItem -> onPlaylistClick(id)
}

private fun YTItem.kind(): String = when (this) {
    is SongItem -> if (isVideoSong) "Video" else "Song"
    is AlbumItem -> "Album"
    is ArtistItem -> "Artist"
    is PlaylistItem -> "Playlist"
}

private fun YTItem.details(withKind: Boolean): String {
    val parts = when (this) {
        is SongItem -> listOf(artists.joinToString(", ") { it.name }, viewCountText.orEmpty())
        is AlbumItem -> listOf(artists?.joinToString(", ") { it.name }.orEmpty(), year?.toString().orEmpty())
        is ArtistItem -> emptyList()
        is PlaylistItem -> listOf(author?.name.orEmpty(), songCountText.orEmpty())
    }.filter { it.isNotBlank() }
    return (if (withKind || parts.isEmpty()) listOf(kind()) + parts else parts).joinToString(" • ")
}

internal fun SongItem.toSearchTrack(): Track = Track(
    id = id,
    title = title,
    artist = artists.joinToString(", ") { it.name },
    album = if (isVideoSong) "" else album?.name.orEmpty(),
    durationMs = (duration ?: 0) * 1000L,
    albumImageUrl = thumbnail,
    source = "youtube",
    albumId = if (isVideoSong) null else album?.id,
    artistId = artists.firstOrNull()?.id,
    isVideo = isVideoSong,
)

@Composable
private fun Thumbnail(item: YTItem, size: Dp, corner: Dp, playing: Boolean) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(if (item is ArtistItem) CircleShape else RoundedCornerShape(corner))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(item.thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        if (playing) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = "Playing",
                tint = Color.White,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.52f)).padding(4.dp).size(16.dp),
            )
        }
    }
}

@Composable
private fun PlayCircle(playing: Boolean, size: Dp, iconSize: Dp, container: Color, tint: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(size).clip(CircleShape).background(container).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = if (playing) "Pause" else "Play",
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun KindBadge(kind: String) {
    Text(
        text = kind,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SwipeToQueueTrackRow(
    onSwipeToQueue: (() -> Unit)?,
    content: @Composable () -> Unit
) {
    if (onSwipeToQueue == null) {
        content()
        return
    }

    val haptics = rememberHaptics()
    val context = LocalContext.current
    var boxWidth by remember { mutableFloatStateOf(0f) }
    val swipeStateHolder = remember { mutableStateOf<SwipeToDismissBoxState?>(null) }

    val swipeState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value != SwipeToDismissBoxValue.Settled) {
                val offset = try { swipeStateHolder.value?.requireOffset() ?: 0f } catch (_: Exception) { 0f }
                if (abs(offset) >= boxWidth * 0.45f) {
                    haptics.play(Haptic.Select)
                    onSwipeToQueue()
                    Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                }
            }
            false
        },
        positionalThreshold = { distance -> distance * 0.5f },
    )
    swipeStateHolder.value = swipeState

    LaunchedEffect(swipeState, boxWidth) {
        if (boxWidth <= 0f) return@LaunchedEffect
        val armAt = boxWidth * 0.45f
        var armed = false
        snapshotFlow { try { swipeState.requireOffset() } catch (_: Exception) { 0f } }
            .collect { offset ->
                val travelled = abs(offset)
                when {
                    !armed && travelled >= armAt -> {
                        armed = true
                        haptics.play(Haptic.Tick)
                    }
                    armed && travelled < armAt * 0.8f -> armed = false
                }
            }
    }

    SwipeToDismissBox(
        state = swipeState,
        modifier = Modifier.onSizeChanged { boxWidth = it.width.toFloat() },
        backgroundContent = {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        val offset = try { swipeState.requireOffset() } catch (_: Exception) { 0f }
                        if (offset > 0f) {
                            clipRect(left = 0f, top = 0f, right = offset, bottom = size.height) {
                                this@drawWithContent.drawContent()
                            }
                        } else if (offset < 0f) {
                            clipRect(left = size.width + offset, top = 0f, right = size.width, bottom = size.height) {
                                this@drawWithContent.drawContent()
                            }
                        }
                    }
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.AutoMirrored.Rounded.PlaylistAdd,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Queue",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.AutoMirrored.Rounded.PlaylistAdd,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Queue",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    ) {
        content()
    }
}
