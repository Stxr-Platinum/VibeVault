package com.vibevault.app.ui.screens.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHistoryTest {
    private fun song(id: String) = SearchHistoryItem("Song $id", SearchHistoryType.SONG, id)

    @Test fun `only played songs are read back, not what earlier versions stored besides them`() {
        val stored = """["party",{"title":"party after party"},{"title":"Starboy","type":"ALBUM","id":"a1"},
            {"title":"The Weeknd","type":"ARTIST","id":"c1"},
            {"title":"The Party & The After Party","type":"SONG","id":"v1","artist":"The Weeknd","artworkUrl":"https://x/y.jpg"}]"""
        val items = decodeSearchHistory(stored)
        assertEquals(listOf("The Party & The After Party"), items.map { it.title })
        assertEquals("https://x/y.jpg", items.first().toTrack().albumImageUrl)
        assertEquals("The Weeknd", items.first().artist)
        assertTrue(decodeSearchHistory("not json").isEmpty())
    }

    @Test fun `the newest is first, once, and the list stays short`() {
        val many = (1..25).fold(emptyList<SearchHistoryItem>()) { items, i -> items.withNewest(song("$i")) }
        assertEquals(20, many.size)
        val again = many.withNewest(song("10"))
        assertEquals("10", again.first().id)
        assertEquals(20, again.size)
    }
}
