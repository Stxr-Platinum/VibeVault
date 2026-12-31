package com.vibevault.app.ui.screens.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHistoryTest {
    @Test fun `words stored by an earlier version become searches`() {
        assertEquals(
            listOf(SearchHistoryItem("coldplay"), SearchHistoryItem("Yellow")),
            decodeSearchHistory("""["coldplay","Yellow","COLDPLAY",""]"""),
        )
    }

    @Test fun `an opened song is read back with its cover, a broken entry is skipped`() {
        val stored = """[{"title":"Yellow","type":"SONG","id":"v1","artist":"Coldplay","artworkUrl":"https://x/y.jpg"},{"type":"NOPE"},"coldplay"]"""
        val items = decodeSearchHistory(stored)
        assertEquals(listOf("Yellow", "coldplay"), items.map { it.title })
        assertEquals("https://x/y.jpg", items.first().toTrack().albumImageUrl)
        assertEquals("Song • Coldplay", items.first().subtitle)
        assertTrue(decodeSearchHistory("not json").isEmpty())
    }

    @Test fun `the newest is first, once, and the list stays short`() {
        val many = (1..25).fold(emptyList<SearchHistoryItem>()) { items, i -> items.withNewest(SearchHistoryItem("song $i")) }
        assertEquals(20, many.size)
        val again = many.withNewest(SearchHistoryItem("Song 10"))
        assertEquals("Song 10", again.first().title)
        assertEquals(20, again.size)
    }
}
