package com.vibevault.app.ui.screens.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import com.vibevault.app.domain.model.Track
import com.vibevault.app.ui.components.FloatingFrostedBottomSheet
import com.vibevault.app.ui.haptics.Haptic
import com.vibevault.app.ui.haptics.rememberHaptics
import com.vibevault.app.ui.theme.rememberReduceMotion
import kotlinx.coroutines.delay
import java.util.Locale

private const val UPCOMING_ROW = "upcoming"
private const val QUEUE_SETTLE_MS = 300L
private val HandleWidth = 48.dp
private val LiftedRowFill = Color(0xFF2A2A2E)

/** [onMoveTrack] takes full-queue (from, to) indices. Without it the rows have no drag handle. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueBottomSheet(
    queue: List<Track>,
    currentIndex: Int,
    onDismiss: () -> Unit,
    onTrackClick: (Track) -> Unit,
    onRemoveTrack: (Int) -> Unit,
    onTrackIndexClick: ((Int) -> Unit)? = null,
    onMoveTrack: ((Int, Int) -> Unit)? = null
) {
    FloatingFrostedBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxHeight(0.85f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Queue",
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = if (queue.size == 1) "1 track" else "${queue.size} tracks",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.6f)
                )
            }
            IconButton(onClick = onDismiss) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(Color.White.copy(alpha = 0.12f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
        QueueList(
            queue = queue,
            playingIndex = if (currentIndex in queue.indices) currentIndex else -1,
            onPlay = { index ->
                if (onTrackIndexClick != null) onTrackIndexClick(index) else onTrackClick(queue[index])
            },
            onRemove = onRemoveTrack,
            onMove = onMoveTrack,
            modifier = Modifier.weight(1f)
        )
    }
}

/** The row being dragged. [order] is the Next Up order on screen until the real queue has caught up with the drop. */
private class QueueDrag {
    var key by mutableStateOf<String?>(null)
    var order by mutableStateOf<List<String>?>(null)
    var pointerY by mutableFloatStateOf(0f)
    var grabOffset = 0f
    var rowHeight = 0
}

@Composable
private fun QueueList(
    queue: List<Track>,
    playingIndex: Int,
    onPlay: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: ((Int, Int) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val drag = remember { QueueDrag() }
    val haptics = rememberHaptics()
    val reduceMotion = rememberReduceMotion()
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current

    val keys = remember(queue) { queueKeys(queue.map { it.id }) }
    val trackByKey = remember(queue) { keys.zip(queue).toMap() }
    val upcoming = remember(keys, playingIndex) { keys.drop(playingIndex + 1) }
    // The queue can change mid-drag: gone rows leave, new ones join at the end.
    val shown = remember(upcoming, drag.order) {
        drag.order?.let { order ->
            val live = upcoming.toSet()
            order.filter { it in live } + (live - order.toSet())
        } ?: upcoming
    }

    // Rows and gestures outlive a composition, so they look indices up when they act.
    val liveKeys by rememberUpdatedState(keys)
    val liveShown by rememberUpdatedState(shown)
    val livePlayingIndex by rememberUpdatedState(playingIndex)
    val liveOnMove by rememberUpdatedState(onMove)
    fun withIndex(key: String, action: (Int) -> Unit) {
        val index = liveKeys.indexOf(key)
        if (index >= 0) action(index)
    }

    LaunchedEffect(drag.key) {
        val key = drag.key
        if (key == null) {
            delay(QUEUE_SETTLE_MS)
            drag.order = null
            return@LaunchedEffect
        }
        val edge = with(density) { 72.dp.toPx() }
        val maxSpeed = with(density) { 900.dp.toPx() }
        var lastFrame = withFrameNanos { it }
        while (true) {
            val frame = withFrameNanos { it }
            val seconds = (frame - lastFrame) / 1_000_000_000f
            lastFrame = frame
            val speed = edgeScroll(drag.pointerY, listState.layoutInfo.viewportSize.height, edge) * maxSpeed
            listState.scrollAtEdge(speed * seconds, liveShown)
            val center = drag.pointerY - drag.grabOffset + drag.rowHeight / 2f
            val to = dragTarget(liveShown, key, center, listState.upcomingRows()) ?: continue
            drag.order = liveShown.moved(liveShown.indexOf(key), to)
            // Otherwise the list follows its first visible row to that row's new place.
            listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
            haptics.play(Haptic.Tick)
        }
    }

    val dragGesture = if (onMove == null) Modifier else Modifier.pointerInput(layoutDirection) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val fromStart = if (layoutDirection == LayoutDirection.Ltr) down.position.x else size.width - down.position.x
            if (fromStart > HandleWidth.toPx()) return@awaitEachGesture
            val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val row = listState.upcomingRows()
                .firstOrNull { held.position.y >= it.top && held.position.y < it.top + it.height }
                ?: return@awaitEachGesture
            drag.order = liveShown
            drag.pointerY = held.position.y
            drag.grabOffset = held.position.y - row.top
            drag.rowHeight = row.height
            drag.key = row.key
            haptics.play(Haptic.Select)
            try {
                while (true) {
                    // Initial pass, so the list, the row's swipe and the sheet never see the drag.
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    val released = change.changedToUp()
                    event.changes.forEach { it.consume() }
                    if (released) {
                        resolveDrop(drag.order ?: liveShown, row.key, liveKeys, livePlayingIndex)
                            ?.let { (from, to) -> liveOnMove?.invoke(from, to) }
                    }
                    if (!change.pressed) break
                    drag.pointerY = change.position.y
                }
            } finally {
                drag.key = null
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .then(dragGesture),
        contentPadding = PaddingValues(bottom = 24.dp),
        userScrollEnabled = drag.key == null
    ) {
        queue.getOrNull(playingIndex)?.let { track ->
            item(key = "now_playing") {
                QueueSectionHeader(title = "Now Playing")
                NowPlayingCard(track)
            }
        }

        item(key = "header_next_up") {
            QueueSectionHeader(
                title = "Next Up",
                hint = when {
                    shown.isEmpty() -> null
                    onMove == null -> "Swipe →"
                    else -> "Hold ≡ to move • Swipe →"
                }
            )
        }
        if (shown.isEmpty()) {
            item(key = "next_up_empty") {
                Text(
                    text = "No upcoming tracks",
                    color = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp),
                    textAlign = TextAlign.Center
                )
            }
        }
        items(shown, key = { it }, contentType = { UPCOMING_ROW }) { key ->
            val dragged = drag.key == key
            UpcomingRow(
                track = trackByKey.getValue(key),
                lifted = dragged,
                movable = onMove != null,
                canMoveUp = key != shown.first(),
                canMoveDown = key != shown.last(),
                onClick = { withIndex(key, onPlay) },
                onRemove = { withIndex(key, onRemove) },
                onMoveBy = { step -> withIndex(key) { index -> onMove?.invoke(index, index + step) } },
                modifier = Modifier
                    .animateItem(
                        fadeInSpec = null,
                        placementSpec = if (dragged || reduceMotion) {
                            null
                        } else {
                            spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset(1, 1))
                        },
                        fadeOutSpec = null
                    )
                    .zIndex(if (dragged) 1f else 0f)
                    .graphicsLayer {
                        if (dragged) {
                            val top = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset
                            if (top != null) translationY = drag.pointerY - drag.grabOffset - top
                        }
                    }
            )
        }

        if (playingIndex > 0) {
            item(key = "header_previously_played") {
                QueueSectionHeader(title = "Previously Played")
            }
            items(keys.take(playingIndex), key = { it }) { key ->
                QueueTrackRow(
                    track = trackByKey.getValue(key),
                    modifier = Modifier
                        .alpha(0.55f)
                        .clickable { withIndex(key, onPlay) }
                        .padding(start = 20.dp)
                )
            }
        }
    }
}

private fun LazyListState.upcomingRows(): List<QueueRowBounds> =
    layoutInfo.visibleItemsInfo
        .filter { it.contentType == UPCOMING_ROW }
        .map { QueueRowBounds(it.key as String, it.offset, it.size) }

/** Scrolls by [delta], but not past the first or last Next Up row. */
private fun LazyListState.scrollAtEdge(delta: Float, order: List<String>) {
    val rows = upcomingRows()
    if (delta == 0f || rows.isEmpty()) return
    val atEnd = if (delta < 0f) {
        rows.first().let { it.key == order.firstOrNull() && it.top >= 0 }
    } else {
        rows.last().let { it.key == order.lastOrNull() && it.top + it.height <= layoutInfo.viewportSize.height }
    }
    if (!atEnd) dispatchRawDelta(delta)
}

@Composable
private fun QueueSectionHeader(title: String, hint: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
            modifier = Modifier.semantics { heading() }
        )
        if (hint != null) {
            Text(
                text = hint,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.5f)
            )
        }
    }
}

@Composable
private fun NowPlayingCard(track: Track) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.1f))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(12.dp))
        QueueArtwork(track)
        Spacer(Modifier.width(14.dp))
        QueueTrackText(track, titleColor = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UpcomingRow(
    track: Track,
    lifted: Boolean,
    movable: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    onMoveBy: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    // Not saveable: a restored "swiped away" state would remove the row again.
    val swipe = remember {
        SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, density, positionalThreshold = { it * 0.4f })
    }
    val swiping by remember { derivedStateOf { swipe.dismissDirection != SwipeToDismissBoxValue.Settled } }
    LaunchedEffect(swipe.currentValue) {
        if (swipe.currentValue == SwipeToDismissBoxValue.Settled) return@LaunchedEffect
        onRemove()
        // Still here: the track stayed, or another copy of it took over this row.
        delay(QUEUE_SETTLE_MS)
        swipe.reset()
    }

    SwipeToDismissBox(
        state = swipe,
        modifier = modifier,
        enableDismissFromEndToStart = false,
        backgroundContent = {
            if (swiping) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFFD93A3A))
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = Color.White)
                    Spacer(Modifier.width(10.dp))
                    Text("Remove", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (lifted || swiping) LiftedRowFill else Color.Transparent),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (movable) {
                Box(Modifier.size(HandleWidth), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.DragHandle,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.5f)
                    )
                }
            }
            QueueTrackRow(
                track = track,
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onClick)
                    .semantics {
                        customActions = buildList {
                            fun action(label: String, run: () -> Unit) = add(CustomAccessibilityAction(label) { run(); true })
                            if (movable && canMoveUp) action("Move up") { onMoveBy(-1) }
                            if (movable && canMoveDown) action("Move down") { onMoveBy(1) }
                            action("Remove from queue", onRemove)
                        }
                    }
                    .padding(start = if (movable) 0.dp else 20.dp)
            )
        }
    }
}

@Composable
private fun QueueTrackRow(track: Track, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 9.dp, bottom = 9.dp, end = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        QueueArtwork(track)
        Spacer(Modifier.width(14.dp))
        QueueTrackText(track, titleColor = Color.White, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(
            text = formatDuration(track.durationMs),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.6f)
        )
    }
}

@Composable
private fun QueueArtwork(track: Track) {
    AsyncImage(
        model = track.albumImageUrl,
        contentDescription = null,
        modifier = Modifier
            .size(46.dp)
            .clip(RoundedCornerShape(8.dp)),
        contentScale = ContentScale.Crop
    )
}

@Composable
private fun QueueTrackText(track: Track, titleColor: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = track.title,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            color = titleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = track.artist,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.6f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun formatDuration(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}
