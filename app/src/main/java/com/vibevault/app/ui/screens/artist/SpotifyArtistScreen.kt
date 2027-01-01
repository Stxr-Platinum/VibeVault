// Adapted from myspoti (ui/immersive/screens/ImmersiveArtistScreen.kt and its parts), GPL-3.0.
package com.vibevault.app.ui.screens.artist

import android.icu.text.CompactDecimalFormat
import android.os.Build
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.vibevault.app.domain.model.ArtistRelease
import com.vibevault.app.domain.model.SpotifyArtistPage
import com.vibevault.app.domain.model.Track
import com.vibevault.app.ui.components.LocalBottomBarPadding
import com.vibevault.app.ui.components.SongMenuButton
import com.vibevault.app.ui.components.detailSkeleton
import com.vibevault.app.ui.immersive.Immersive
import com.vibevault.app.ui.immersive.shell.ImmersiveTopGlass
import com.vibevault.app.ui.immersive.shell.LocalImmersiveBackdrop
import com.vibevault.app.ui.immersive.shell.LocalImmersiveFrostPage
import com.vibevault.app.ui.immersive.shell.LocalImmersiveHaze
import com.vibevault.app.ui.immersive.shell.immersiveChromeScroll
import com.vibevault.app.ui.immersive.shell.immersiveGlassSurface
import com.vibevault.app.ui.immersive.shell.immersiveHazeSource
import com.vibevault.app.ui.immersive.shell.rememberImmersiveBackdrop
import com.vibevault.app.ui.immersive.shell.rememberImmersiveHazeState
import com.vibevault.app.ui.obsidian.pressableScale
import java.util.Locale
import kotlin.math.roundToInt

private const val MAX_ARTIST_SONGS = 20
private const val SONGS_PER_COLUMN = 4

/** The artist photo, very slightly taller than it is wide. */
private const val ARTIST_PHOTO_RATIO = 0.95f

/** How far past the foot of the photo the name hangs. */
private val HeaderDrop = (-20).dp
private val TopBarHeight = 52.dp
private val PlayButton = 70.dp
private val SideButton = 52.dp
private val TrackColumnMaxWidth = 400.dp
private val SoftFootBlur = 48.dp
private val SoftFootMask = Brush.verticalGradient(0.35f to Color.Transparent, 0.75f to Color.Black)

/** The artist screen while Spotify is connected. [page] is null while it loads. */
@Composable
internal fun SpotifyArtistScreen(
    artistName: String,
    page: SpotifyArtistPage?,
    likedByArtist: List<Track>,
    isFollowing: Boolean,
    currentTrackId: String?,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    onToggleFollow: () -> Unit,
    onTrackClick: (String, List<Track>) -> Unit,
    onAddToQueue: ((Track) -> Unit)?,
    onPlaylistClick: (String) -> Unit,
    onArtistClick: (String) -> Unit,
    onBack: () -> Unit,
) {
    val listState = rememberLazyListState()
    val pageHaze = rememberImmersiveHazeState()
    val pageBackdrop = rememberImmersiveBackdrop()
    val liquidGlass = LocalImmersiveBackdrop.current != null
    val pageFrost = LocalImmersiveFrostPage.current != null
    val name = page?.name ?: artistName

    BoxWithConstraints(Modifier.fillMaxSize().background(Immersive.Page)) {
        // Capped so a landscape window still shows the songs under the photo.
        val artHeight = (maxWidth / ARTIST_PHOTO_RATIO).coerceAtMost(maxHeight * 0.6f)
        CompositionLocalProvider(
            LocalImmersiveHaze provides pageHaze,
            LocalImmersiveBackdrop provides pageBackdrop.takeIf { liquidGlass },
            LocalImmersiveFrostPage provides pageBackdrop.takeIf { pageFrost },
        ) {
            Box(Modifier.fillMaxSize().immersiveHazeSource()) {
                ArtistBackdrop(page?.headerImage.orEmpty(), artHeight, listState, Modifier.matchParentSize())
                LazyColumn(
                    state = listState,
                    userScrollEnabled = page != null,
                    contentPadding = PaddingValues(bottom = LocalBottomBarPadding.current + 16.dp),
                    modifier = Modifier.fillMaxSize().immersiveChromeScroll(),
                ) {
                    item(key = "header") { ArtistNameHeader(name, artHeight, page) }
                    if (page == null) {
                        detailSkeleton(isArtist = true)
                    } else {
                        artistContent(
                            page, likedByArtist, isFollowing, currentTrackId, isPlaying, onTogglePlay, onToggleFollow,
                            onTrackClick, onAddToQueue, onPlaylistClick, onArtistClick,
                        )
                    }
                }
            }
            ArtistTopBar(name, listState, onBack)
        }
    }
}

private fun LazyListScope.artistContent(
    page: SpotifyArtistPage,
    likedByArtist: List<Track>,
    isFollowing: Boolean,
    currentTrackId: String?,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    onToggleFollow: () -> Unit,
    onTrackClick: (String, List<Track>) -> Unit,
    onAddToQueue: ((Track) -> Unit)?,
    onPlaylistClick: (String) -> Unit,
    onArtistClick: (String) -> Unit,
) {
    val tracks = page.topTracks.take(MAX_ARTIST_SONGS)
    val current = tracks.any { it.id == currentTrackId }

    item(key = "actions") {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleButton(Icons.Rounded.Shuffle, "Shuffle", SideButton) {
                val shuffled = tracks.shuffled()
                shuffled.firstOrNull()?.let { onTrackClick(it.id, shuffled) }
            }
            CircleButton(
                icon = if (current && isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                description = if (current && isPlaying) "Pause" else "Play",
                size = PlayButton,
                container = Color.White,
                tint = Color.Black,
                iconSize = 40.dp,
            ) {
                if (current) onTogglePlay() else tracks.firstOrNull()?.let { onTrackClick(it.id, tracks) }
            }
            CircleButton(
                icon = if (isFollowing) Icons.Rounded.Check else Icons.Rounded.PersonAdd,
                description = if (isFollowing) "Unfollow" else "Follow",
                size = SideButton,
                tint = if (isFollowing) Immersive.Accent else Immersive.Text,
                onClick = onToggleFollow,
            )
        }
    }

    if (likedByArtist.isNotEmpty()) item(key = "liked") {
        LikedRow(likedByArtist.size, page.name) { onTrackClick(likedByArtist.first().id, likedByArtist) }
    }

    page.latest?.let { latest ->
        item(key = "latest") { LatestReleaseCard(latest) { onPlaylistClick(latest.album.id) } }
    }

    if (tracks.isNotEmpty()) item(key = "popular") {
        ShelfTitle("Popular")
        BoxWithConstraints(Modifier.padding(bottom = 26.dp)) {
            val columnWidth = minOf(maxWidth * 0.88f, TrackColumnMaxWidth)
            ShelfRow(spacing = 12.dp) {
                items(tracks.chunked(SONGS_PER_COLUMN)) { column ->
                    Column(Modifier.width(columnWidth)) {
                        column.forEach { track ->
                            CompactSongRow(
                                track = track,
                                subtitle = page.playCounts[track.id]?.let { "%,d".format(it) } ?: track.artist,
                                current = track.id == currentTrackId,
                                playing = track.id == currentTrackId && isPlaying,
                                onAddToQueue = onAddToQueue,
                                onClick = { onTrackClick(track.id, tracks) },
                            )
                        }
                    }
                }
            }
        }
    }

    val albums = page.releases.filter { it.type == "ALBUM" || it.type == "COMPILATION" }
    val singles = page.releases.filter { it.type == "SINGLE" || it.type == "EP" }
    releaseShelf("Albums", albums, onPlaylistClick)
    releaseShelf("Singles & EPs", singles, onPlaylistClick)
    releaseShelf("Popular releases", page.releases - albums.toSet() - singles.toSet(), onPlaylistClick)

    if (page.playlists.isNotEmpty()) item(key = "playlists") {
        Shelf("Playlists") {
            items(page.playlists) { playlist ->
                ShelfCard(playlist.title, playlist.owner.ifBlank { "Playlist" }, playlist.coverUrl) { onPlaylistClick(playlist.id) }
            }
        }
    }

    if (page.appearsOn.isNotEmpty()) item(key = "appears-on") {
        Shelf("Appears on") {
            items(page.appearsOn) { release ->
                ShelfCard(release.album.title, release.album.artist, release.album.coverUrl) { onPlaylistClick(release.album.id) }
            }
        }
    }

    if (page.relatedArtists.isNotEmpty()) item(key = "related") {
        Shelf("Fans also like") {
            items(page.relatedArtists) { artist ->
                ShelfCard(artist.name, "Artist", artist.imageUrl, round = true) { onArtistClick(artist.name) }
            }
        }
    }

    if (page.biography.isNotBlank()) item(key = "about") {
        ShelfTitle("About")
        Column(Modifier.padding(horizontal = Immersive.Gutter)) {
            if (page.avatarImage.isNotBlank()) {
                Cover(page.avatarImage, Modifier.fillMaxWidth().height(200.dp), Immersive.Card)
                Spacer(Modifier.height(12.dp))
            }
            AboutText(page.biography)
        }
    }
}

private fun LazyListScope.releaseShelf(title: String, releases: List<ArtistRelease>, onOpen: (String) -> Unit) {
    if (releases.isEmpty()) return
    item(key = "releases:$title") {
        Shelf(title) {
            items(releases) { release ->
                ShelfCard(release.album.title, release.detail(), release.album.coverUrl) { onOpen(release.album.id) }
            }
        }
    }
}

/** "2024 · Single" */
private fun ArtistRelease.detail(): String {
    val kind = when (type) {
        "" -> ""
        "EP" -> "EP"
        else -> type.lowercase().replaceFirstChar { it.uppercase() }
    }
    return listOf(album.releaseDate.take(4), kind).filter { it.isNotBlank() }.joinToString(" · ")
}

/** Where the top of the photo is: it follows the list while the header is on screen, then waits out of sight. */
private fun LazyListState.headerTop(artHeightPx: Float): Float =
    if (firstVisibleItemIndex == 0) -firstVisibleItemScrollOffset.toFloat() else -artHeightPx * 2f

/** The photo, full bleed up under the bar, its foot blurred and faded into the page. */
@Composable
private fun ArtistBackdrop(imageUrl: String, artHeight: Dp, listState: LazyListState, modifier: Modifier) {
    val artHeightPx = with(LocalDensity.current) { artHeight.toPx() }
    Box(modifier.clipToBounds()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(artHeight)
                .offset { IntOffset(0, listState.headerTop(artHeightPx).roundToInt()) },
        ) {
            Box(Modifier.matchParentSize().background(Immersive.Raised))
            if (imageUrl.isNotBlank()) {
                AsyncImage(imageUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    AsyncImage(
                        model = imageUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .matchParentSize()
                            // Offscreen so the mask cuts the blurred result rather than each draw beneath it.
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .drawWithContent {
                                drawContent()
                                drawRect(SoftFootMask, blendMode = BlendMode.DstIn)
                            }
                            .blur(SoftFootBlur, BlurredEdgeTreatment.Rectangle),
                    )
                }
            }
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.00f to Color.Black.copy(alpha = 0.35f),
                            0.22f to Color.Transparent,
                            0.45f to Color.Transparent,
                            0.65f to Immersive.Page.copy(alpha = 0.30f),
                            0.82f to Immersive.Page.copy(alpha = 0.72f),
                            0.94f to Immersive.Page.copy(alpha = 0.95f),
                            1.00f to Immersive.Page,
                        ),
                    ),
            )
        }
    }
}

@Composable
private fun ArtistNameHeader(name: String, artHeight: Dp, page: SpotifyArtistPage?) {
    Box(Modifier.fillMaxWidth()) {
        Spacer(Modifier.fillMaxWidth().height(artHeight + HeaderDrop))
        Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = name,
                style = Immersive.LargeTitle,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = Immersive.Gutter + 8.dp, end = Immersive.Gutter + 8.dp, top = 14.dp, bottom = 7.dp),
            )
            if (page?.verified == true) Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Verified, contentDescription = null, tint = Immersive.Accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Verified Artist", style = Immersive.Subhead.copy(color = Immersive.Text, fontWeight = FontWeight.SemiBold))
            }
            page?.monthlyListeners?.let {
                val compact = remember(it) {
                    CompactDecimalFormat.getInstance(Locale.getDefault(), CompactDecimalFormat.CompactStyle.SHORT).format(it)
                }
                Text("$compact monthly listeners", style = Immersive.Subhead, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** Back on a glass disc; the small title and the frost take over once the name has scrolled under the bar. */
@Composable
private fun ArtistTopBar(title: String, listState: LazyListState, onBack: () -> Unit) {
    val barHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + TopBarHeight
    val barPx = with(LocalDensity.current) { barHeight.toPx() }
    val fadePx = with(LocalDensity.current) { 40.dp.toPx() }
    val collapse: () -> Float = remember(listState, barPx, fadePx) {
        {
            val header = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.toFloat() ?: 0f
            when {
                listState.firstVisibleItemIndex > 0 -> 1f
                header <= 0f -> 0f
                else -> ((listState.firstVisibleItemScrollOffset - (header - barPx - fadePx)) / fadePx).coerceIn(0f, 1f)
            }
        }
    }
    Box(Modifier.fillMaxWidth()) {
        ImmersiveTopGlass(collapse, Modifier.matchParentSize(), LocalImmersiveHaze.current)
        Box(Modifier.fillMaxWidth().statusBarsPadding().height(TopBarHeight)) {
            Text(
                text = title,
                style = Immersive.Headline.copy(fontSize = 17.sp, lineHeight = 22.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 72.dp).graphicsLayer { alpha = collapse() },
            )
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = Immersive.Gutter)
                    .size(44.dp)
                    .immersiveGlassSurface(CircleShape)
                    .clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "Back", tint = Immersive.Text, modifier = Modifier.size(28.dp))
            }
        }
    }
}

@Composable
private fun CircleButton(
    icon: ImageVector,
    description: String,
    size: Dp,
    container: Color = Immersive.Raised,
    tint: Color = Immersive.Text,
    iconSize: Dp = 22.dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .pressableScale()
            .size(size)
            .clip(CircleShape)
            .background(container)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(iconSize))
    }
}

/** A heart on the Liked Songs gradient, the count under it. */
@Composable
private fun LikedRow(count: Int, artist: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Immersive.Gutter, vertical = 8.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(52.dp)
                .clip(Immersive.CoverSmall)
                .background(Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFF8E8EE5), Color(0xFFC4EFD9)))),
        ) {
            Icon(Icons.Rounded.Favorite, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Liked songs", style = Immersive.Body.copy(fontWeight = FontWeight.Medium), maxLines = 1)
            Text(
                text = "$count ${if (count == 1) "song" else "songs"} by $artist",
                style = Immersive.Subhead,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LatestReleaseCard(release: ArtistRelease, onClick: () -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Immersive.Gutter, end = Immersive.Gutter, top = 8.dp, bottom = 22.dp)
            .pressableScale(hapticsEnabled = false)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.10f), shape)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(release.album.coverUrl, Modifier.size(88.dp), RoundedCornerShape(12.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Latest release", style = Immersive.Subhead, maxLines = 1)
            Text(release.album.title, style = Immersive.Headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
            release.detail().takeIf { it.isNotBlank() }?.let { Text(it, style = Immersive.Subhead, maxLines = 1) }
        }
    }
}

@Composable
private fun CompactSongRow(
    track: Track,
    subtitle: String,
    current: Boolean,
    playing: Boolean,
    onAddToQueue: ((Track) -> Unit)?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Cover(track.albumImageUrl, Modifier.matchParentSize(), Immersive.CoverSmall)
            if (playing) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.clip(Immersive.CoverSmall).background(Color.Black.copy(alpha = 0.52f)).padding(4.dp).size(16.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = Immersive.Body.copy(fontWeight = FontWeight.Medium, color = if (current) Immersive.Accent else Immersive.Text),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(subtitle, style = Immersive.Subhead, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        SongMenuButton(track, onAddToQueue)
    }
}

@Composable
private fun ShelfTitle(title: String) {
    Text(
        text = title,
        style = Immersive.Title,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 10.dp),
    )
}

@Composable
private fun ShelfRow(spacing: Dp = 14.dp, content: LazyListScope.() -> Unit) {
    val state = rememberLazyListState()
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = Immersive.Gutter),
        horizontalArrangement = Arrangement.spacedBy(spacing),
        flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start),
        content = content,
    )
}

@Composable
private fun Shelf(title: String, content: LazyListScope.() -> Unit) {
    Column(Modifier.padding(bottom = 26.dp)) {
        ShelfTitle(title)
        ShelfRow(content = content)
    }
}

@Composable
private fun ShelfCard(title: String, subtitle: String, imageUrl: String?, round: Boolean = false, onClick: () -> Unit) {
    val align = if (round) TextAlign.Center else TextAlign.Start
    Column(
        Modifier
            .width(150.dp)
            .pressableScale(hapticsEnabled = false)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Cover(imageUrl, Modifier.fillMaxWidth().aspectRatio(1f), if (round) CircleShape else Immersive.CoverMedium)
        Spacer(Modifier.height(10.dp))
        Text(
            text = title,
            style = Immersive.Body.copy(fontWeight = FontWeight.Medium),
            textAlign = align,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        if (subtitle.isNotBlank()) {
            Text(subtitle, style = Immersive.Subhead, textAlign = align, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Cover(url: String?, modifier: Modifier, shape: Shape) {
    AsyncImage(
        model = url?.ifBlank { null },
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(shape).background(Immersive.Raised).border(1.dp, Color.White.copy(alpha = 0.12f), shape),
    )
}

/** A few lines that open on a tap; the link shows only when there is more to read. */
@Composable
private fun AboutText(text: String) {
    var expanded by remember(text) { mutableStateOf(false) }
    var clipped by remember(text) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable(enabled = clipped || expanded) { expanded = !expanded }) {
        Text(
            text = text,
            style = Immersive.Body.copy(color = Immersive.TextSecondary),
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow },
            modifier = Modifier.fillMaxWidth().animateContentSize(),
        )
        if (clipped || expanded) {
            Text(
                text = if (expanded) "Less" else "More",
                style = Immersive.Subhead.copy(color = Immersive.Accent),
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }
    }
}
