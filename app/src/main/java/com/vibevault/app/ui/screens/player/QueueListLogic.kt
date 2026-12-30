package com.vibevault.app.ui.screens.player

/** A visible Next Up row: its key plus its top edge and height in list pixels. */
internal data class QueueRowBounds(val key: String, val top: Int, val height: Int)

/** One key per queue slot. Copies of a track are told apart by occurrence, so a key survives moves around it. */
internal fun queueKeys(trackIds: List<String>): List<String> {
    val seen = HashMap<String, Int>()
    return trackIds.map { id ->
        val occurrence = seen[id] ?: 0
        seen[id] = occurrence + 1
        "$id#$occurrence"
    }
}

/**
 * Full-queue (from, to) for dropping [draggedKey] where [order] shows it, or null when nothing moves.
 * [order] is the Next Up order on screen. [liveKeys] is the queue now, which may have changed during the drag,
 * so the drop is placed after the closest row above it that is still upcoming.
 */
internal fun resolveDrop(
    order: List<String>,
    draggedKey: String,
    liveKeys: List<String>,
    currentIndex: Int,
): Pair<Int, Int>? {
    val from = liveKeys.indexOf(draggedKey)
    if (from <= currentIndex) return null
    val above = order.take(order.indexOf(draggedKey).coerceAtLeast(0))
        .asReversed()
        .firstNotNullOfOrNull { key -> liveKeys.indexOf(key).takeIf { it > currentIndex } }
        ?: currentIndex
    val to = if (above < from) above + 1 else above
    return if (to == from) null else from to to
}

/**
 * New position in [order] for the dragged row whose centre is at [center], or null to leave it.
 * Beyond the visible rows it aims for the closest one.
 */
internal fun dragTarget(
    order: List<String>,
    draggedKey: String,
    center: Float,
    rows: List<QueueRowBounds>,
): Int? {
    val from = order.indexOf(draggedKey)
    if (from < 0 || rows.isEmpty()) return null
    val row = when {
        center < rows.first().top -> rows.first()
        center > rows.last().let { it.top + it.height } -> rows.last()
        else -> rows.firstOrNull { center >= it.top && center <= it.top + it.height }
    } ?: return null
    val to = order.indexOf(row.key)
    if (to < 0 || to == from) return null
    // Rows measured before the last swap would send the row straight back.
    val dragged = rows.firstOrNull { it.key == draggedKey }
    if (dragged != null && (row.top > dragged.top) != (to > from)) return null
    return to
}

/** Auto-scroll speed from -1 (up) to 1 (down) for a pointer inside the top or bottom [edge] of the list. */
internal fun edgeScroll(pointerY: Float, listHeight: Int, edge: Float): Float = when {
    pointerY < edge -> -((edge - pointerY) / edge).coerceAtMost(1f)
    pointerY > listHeight - edge -> ((pointerY - (listHeight - edge)) / edge).coerceAtMost(1f)
    else -> 0f
}

internal fun <T> List<T>.moved(from: Int, to: Int): List<T> =
    toMutableList().apply { add(to, removeAt(from)) }
