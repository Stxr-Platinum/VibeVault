package com.vibevault.app.ui.screens.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import com.vibevault.app.domain.model.Track
import com.vibevault.app.ui.haptics.Haptic
import com.vibevault.app.ui.haptics.rememberHaptics
import com.vibevault.app.ui.obsidian.LiquidPopup
import com.vibevault.app.ui.obsidian.LiquidPopupState
import com.vibevault.app.ui.theme.rememberReduceMotion
import dev.chrisbanes.haze.HazeState
import kotlin.math.abs
import kotlinx.coroutines.delay

private const val UPCOMING_ROW = "upcoming"
private const val QUEUE_SETTLE_MS = 300L
private const val PICK_UP_MS = 95L
private const val SWIPE_AWAY_FRACTION = 0.28f
private val ListInset = 6.dp
private val RowInset = 4.dp
private val HandleSize = 52.dp
private val RowShape = RoundedCornerShape(12.dp)
private val Muted = Color(0xFF9CA3AF)
private val Faint = Color(0xFF6B7280)
private val RemoveRed = Color(0xFFDC2626)
private val RemoveText = Color(0xFFFCA5A5)

/** [onMoveTrack] takes full-queue (from, to) indices. Without it the rows have no drag handle. */
@Composable
fun QueueBottomSheet(
    visible: Boolean,
    popup: LiquidPopupState,
    hazeState: HazeState,
    queue: List<Track>,
    currentIndex: Int,
    isPlaying: Boolean,
    onDismiss: () -> Unit,
    onTrackIndexClick: (Int) -> Unit,
    onRemoveTrack: (Int) -> Unit,
    onMoveTrack: ((Int, Int) -> Unit)? = null
) {
    LiquidPopup(
        visible = visible,
        state = popup,
        name = "Queue",
        hazeState = hazeState,
        onDismissRequest = onDismiss,
        triggerIcon = {
            Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        },
        modifier = Modifier.fillMaxWidth(0.9f).fillMaxHeight(0.85f)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Queue",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black, fontSize = 22.sp),
                    color = Color.White,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = if (queue.size == 1) "1 track in queue" else "${queue.size} tracks in queue",
                    style = MaterialTheme.typography.labelMedium,
                    color = Muted
                )
            }
            IconButton(onClick = onDismiss) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(Color.White.copy(alpha = 0.09f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = Color(0xFFD1D5DB),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
        Spacer(Modifier.height(10.dp))
        QueueList(
            queue = queue,
            playingIndex = if (currentIndex in queue.indices) currentIndex else -1,
            isPlaying = isPlaying,
            onPlay = { index ->
                onTrackIndexClick(index)
                onDismiss()
            },
            onPlayingClick = onDismiss,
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
    isPlaying: Boolean,
    onPlay: (Int) -> Unit,
    onPlayingClick: () -> Unit,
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
            if (fromStart > (ListInset + RowInset + HandleSize).toPx() || !awaitPickUp(down)) return@awaitEachGesture
            val row = listState.upcomingRows()
                .firstOrNull { down.position.y >= it.top && down.position.y < it.top + it.height }
                ?: return@awaitEachGesture
            drag.order = liveShown
            drag.pointerY = down.position.y
            drag.grabOffset = down.position.y - row.top
            drag.rowHeight = row.height
            drag.key = row.key
            haptics.play(Haptic.Select)
            try {
                while (true) {
                    // Initial pass, so the list and the row's swipe never see the drag.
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
        contentPadding = PaddingValues(start = ListInset, end = ListInset, bottom = 4.dp),
        userScrollEnabled = drag.key == null
    ) {
        queue.getOrNull(playingIndex)?.let { track ->
            item(key = "now_playing") {
                QueueSectionHeader(title = "Now Playing", color = MaterialTheme.colorScheme.primary)
                NowPlayingCard(track, isPlaying, onPlayingClick)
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
                    color = Muted,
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
                QueueSectionHeader(title = "Previously Played", color = Faint)
            }
            items(keys.take(playingIndex), key = { it }) { key ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(RowShape)
                        .clickable { withIndex(key, onPlay) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${keys.indexOf(key) + 1}",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color(0xFF4B5563),
                        modifier = Modifier.widthIn(min = 24.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    QueueTrack(trackByKey.getValue(key), modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/** True once the handle is held for a moment or pulled up or down; false for a tap or a sideways swipe. */
private suspend fun AwaitPointerEventScope.awaitPickUp(down: PointerInputChange): Boolean =
    withTimeoutOrNull(PICK_UP_MS) {
        var pickedUp: Boolean? = null
        while (pickedUp == null) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
            val moved = if (change != null && change.pressed) change.position - down.position else null
            if (moved == null) {
                pickedUp = false
            } else if (maxOf(abs(moved.x), abs(moved.y)) > viewConfiguration.touchSlop * 0.4f) {
                pickedUp = abs(moved.y) >= abs(moved.x)
                if (pickedUp) change?.consume()
            }
        }
        pickedUp
    } ?: true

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
private fun QueueSectionHeader(title: String, color: Color = Muted, hint: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 6.dp, top = 12.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp),
            color = color,
            modifier = Modifier.semantics { heading() }
        )
        if (hint != null) {
            Text(
                text = hint,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = Faint
            )
        }
    }
}

@Composable
private fun NowPlayingCard(track: Track, isPlaying: Boolean, onClick: () -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RowShape)
            .background(primary.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        QueueTrack(track, active = true, modifier = Modifier.weight(1f))
        if (isPlaying) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Playing",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = primary
            )
        }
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
        SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, density, positionalThreshold = { it * SWIPE_AWAY_FRACTION })
    }
    val swiping by remember { derivedStateOf { swipe.dismissDirection != SwipeToDismissBoxValue.Settled } }
    val willRemove by remember { derivedStateOf { swipe.targetValue != SwipeToDismissBoxValue.Settled } }
    val primary = MaterialTheme.colorScheme.primary
    LaunchedEffect(swipe.currentValue) {
        if (swipe.currentValue == SwipeToDismissBoxValue.Settled) return@LaunchedEffect
        onRemove()
        // Still here: the track stayed, or another copy of it took over this row.
        delay(QUEUE_SETTLE_MS)
        swipe.reset()
    }

    SwipeToDismissBox(
        state = swipe,
        modifier = modifier.padding(vertical = 4.dp),
        enableDismissFromEndToStart = false,
        backgroundContent = {
            if (swiping) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = (abs(swipe.requireOffset()) / 48.dp.toPx()).coerceAtMost(1f) }
                        .background(RemoveRed.copy(alpha = if (willRemove) 0.42f else 0.24f), RowShape)
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = RemoveText)
                    Spacer(Modifier.width(10.dp))
                    Text("Remove", color = RemoveText, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (lifted) {
                        Modifier
                            .scale(1.012f)
                            .background(primary.copy(alpha = 0.24f), RowShape)
                            .border(1.dp, primary.copy(alpha = 0.55f), RowShape)
                    } else {
                        Modifier
                    }
                )
                .padding(start = if (movable) RowInset else 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (movable) {
                Box(Modifier.size(HandleSize), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.DragHandle,
                        contentDescription = null,
                        tint = if (lifted) primary else Muted,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(Modifier.width(4.dp))
            }
            QueueTrack(
                track = track,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onClick)
                    .semantics {
                        customActions = buildList {
                            fun action(label: String, run: () -> Unit) = add(CustomAccessibilityAction(label) { run(); true })
                            if (movable && canMoveUp) action("Move up") { onMoveBy(-1) }
                            if (movable && canMoveDown) action("Move down") { onMoveBy(1) }
                            action("Remove from queue", onRemove)
                        }
                    }
                    .padding(vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun QueueTrack(track: Track, modifier: Modifier = Modifier, active: Boolean = false) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(
            model = track.albumImageUrl,
            contentDescription = null,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF1E212E)),
            contentScale = ContentScale.Crop
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold),
                color = if (active) MaterialTheme.colorScheme.primary else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = track.artist,
                style = MaterialTheme.typography.bodyMedium,
                color = Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
