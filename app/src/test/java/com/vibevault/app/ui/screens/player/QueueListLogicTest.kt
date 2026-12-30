package com.vibevault.app.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueueListLogicTest {

    private val queue = queueKeys(listOf("a", "b", "c", "d", "e"))

    /** Applies the drop the way QueueManager.moveTrack does. */
    private fun drop(order: List<String>, key: String, live: List<String>, currentIndex: Int): List<String> =
        resolveDrop(order, key, live, currentIndex)?.let { (from, to) -> live.moved(from, to) } ?: live

    @Test
    fun `copies of one track get their own keys`() {
        assertEquals(listOf("a#0", "b#0", "a#1", "a#2"), queueKeys(listOf("a", "b", "a", "a")))
    }

    @Test
    fun `next up positions map to full queue indices`() {
        val nextUp = queue.drop(2)
        assertEquals(2 to 4, resolveDrop(nextUp.moved(0, 2), "c#0", queue, currentIndex = 1))
        assertEquals(4 to 2, resolveDrop(nextUp.moved(2, 0), "e#0", queue, currentIndex = 1))
        assertNull(resolveDrop(nextUp, "d#0", queue, currentIndex = 1))
    }

    @Test
    fun `every move gives the order shown on screen`() {
        for (current in -1..2) {
            val nextUp = queue.drop(current + 1)
            for (from in nextUp.indices) for (to in nextUp.indices) {
                val shown = nextUp.moved(from, to)
                assertEquals(queue.take(current + 1) + shown, drop(shown, nextUp[from], queue, current))
            }
        }
    }

    @Test
    fun `dragging a copy moves that copy`() {
        val live = queueKeys(listOf("a", "x", "a", "y"))
        assertEquals(2 to 3, resolveDrop(listOf("x#0", "y#0", "a#1"), "a#1", live, currentIndex = 0))
    }

    @Test
    fun `queue changes during the drag do not shift the drop`() {
        val shown = listOf("b#0", "d#0", "c#0", "e#0")
        // The current track moved on to b, and radio added f.
        val live = queue + "f#0"
        assertEquals(listOf("a#0", "b#0", "d#0", "c#0", "e#0", "f#0"), drop(shown, "c#0", live, currentIndex = 1))
        // The row above the drop was removed: land after the next one up.
        val withoutD = queue - "d#0"
        assertEquals(withoutD, drop(shown, "c#0", withoutD, currentIndex = 0))
    }

    @Test
    fun `a dragged track that is gone or already playing is not moved`() {
        val shown = listOf("c#0", "b#0")
        assertNull(resolveDrop(shown, "b#0", queue, currentIndex = 1))
        assertNull(resolveDrop(shown, "b#0", queue - "b#0", currentIndex = 0))
        assertNull(resolveDrop(shown, "b#0", queue - "b#0", currentIndex = -1))
    }

    @Test
    fun `drag target follows the row under the centre and ignores stale rows`() {
        val order = listOf("a#0", "b#0", "c#0")
        val rows = order.mapIndexed { i, key -> QueueRowBounds(key, top = i * 100, height = 100) }
        assertEquals(1, dragTarget(order, "a#0", center = 120f, rows = rows))
        assertEquals(0, dragTarget(order, "c#0", center = -40f, rows = rows))
        assertEquals(2, dragTarget(order, "a#0", center = 900f, rows = rows))
        assertNull(dragTarget(order, "b#0", center = 150f, rows = rows))
        // Swapped, but not measured again yet.
        assertNull(dragTarget(listOf("b#0", "a#0", "c#0"), "a#0", center = 120f, rows = rows))
    }

    @Test
    fun `edges scroll towards the pointer`() {
        assertEquals(0f, edgeScroll(pointerY = 500f, listHeight = 1000, edge = 100f), 0f)
        assertEquals(-0.5f, edgeScroll(pointerY = 50f, listHeight = 1000, edge = 100f), 0.001f)
        assertEquals(1f, edgeScroll(pointerY = 1200f, listHeight = 1000, edge = 100f), 0f)
    }
}
