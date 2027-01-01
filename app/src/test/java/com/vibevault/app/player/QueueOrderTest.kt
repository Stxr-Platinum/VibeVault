package com.vibevault.app.player

import com.vibevault.app.domain.model.Track
import org.junit.Assert.assertEquals
import org.junit.Test

class QueueOrderTest {
    private fun track(id: String) = Track(id = id, title = id, artist = "", album = "", albumImageUrl = "", durationMs = 0)

    private val queue = listOf("x", "y", "z").map(::track).toMutableList()
    private var added = emptyList<Track>()

    private fun add(id: String, current: Int) {
        val song = track(id)
        queue.add(queueInsertIndex(queue, current, added), song)
        added = added + song
    }

    private val order get() = queue.joinToString("") { it.id }

    @Test fun `songs are added after the current one, top to bottom`() {
        add("a", current = 0)
        add("b", current = 0)
        add("c", current = 0)
        assertEquals("xabcyz", order)
    }

    @Test fun `a song that has played or was taken out no longer counts`() {
        add("a", current = 0)
        add("b", current = 0)
        add("c", current = 1)
        assertEquals("xabcyz", order)
        queue.removeAll { it.id == "b" || it.id == "c" }
        add("d", current = 1)
        assertEquals("xadyz", order)
    }

    @Test fun `the same song further down is not taken for the added one`() {
        add("z", current = 0)
        add("a", current = 0)
        assertEquals("xzayz", order)
        add("b", current = 4)
        assertEquals("xzayzb", order)
    }

    @Test fun `shuffle keeps the current song and the added ones on top`() {
        add("a", current = 1)
        add("b", current = 1)
        val shuffled = shuffledAfter(queue, queue[1], added)
        assertEquals(listOf("y", "a", "b"), shuffled.take(3).map { it.id })
        assertEquals(setOf("x", "z"), shuffled.drop(3).map { it.id }.toSet())
    }
}
