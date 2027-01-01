package com.vibevault.app.ui.screens.search

import com.music.innertube.models.Artist
import com.music.innertube.models.ArtistItem
import com.music.innertube.models.SongItem
import com.music.innertube.pages.SearchSummary
import com.music.innertube.pages.SearchSummaryPage
import com.vibevault.app.domain.model.Track
import com.vibevault.app.ui.viewmodel.withSpotifyFirst
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchSectionsTest {
    private fun song(id: String, video: Boolean = false) = SongItem(
        id = id, title = id, artists = listOf(Artist("Singer", null)), thumbnail = "", duration = 200,
        musicVideoType = if (video) "MUSIC_VIDEO_TYPE_OMV" else null,
    )
    private val artist = ArtistItem(id = "UC1", title = "Singer", thumbnail = null, shuffleEndpoint = null, radioEndpoint = null)
    private fun page(vararg items: com.music.innertube.models.YTItem) = SearchSummaryPage(listOf(SearchSummary("Top result", items.toList())))

    @Test fun `an artist on top is the top match and not repeated below`() {
        val page = page(artist, song("a"), song("v", video = true))
        assertEquals("UC1", page.topMatch()?.id)
        assertEquals(listOf("Songs" to listOf("a", "v")), page.sections().map { s -> s.title to s.items.map { it.id } })
    }

    @Test fun `with enough songs the videos get a section of their own`() {
        val page = page(*(1..9).map { song("s$it") }.toTypedArray(), song("v", video = true))
        assertEquals("s1", page.topMatch()?.id)
        assertEquals(listOf("Songs" to 8, "Videos" to 1), page.sections().map { it.title to it.items.size })
    }

    @Test fun `Spotify's songs come first and are not shown twice, the artist stays the top match`() {
        val id = "0123456789012345678901"
        val spotify = Track(id = id, title = "a", artist = "Singer", album = "", albumImageUrl = "", durationMs = 200_000, source = "spotify")
        val page = withSpotifyFirst(page(artist, song("a"), song("b")), listOf(spotify), connected = true)
        assertEquals("UC1", page.topMatch()?.id)
        assertEquals(listOf(id, "b"), page.sections().first().items.map { it.id })
    }

    @Test fun `nothing found has no top match`() = assertNull(SearchSummaryPage(emptyList()).topMatch())
}
