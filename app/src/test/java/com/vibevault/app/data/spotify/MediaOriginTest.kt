package com.vibevault.app.data.spotify

import com.vibevault.app.domain.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaOriginTest {
    private val spotifyId = "55vPnuXfuzXNW75JpuSczF"
    private fun track(id: String, title: String = "Song", artist: String = "Artist", source: String = "stream") =
        Track(id = id, title = title, artist = artist, album = "", albumImageUrl = "", durationMs = 0, source = source)

    private val spotify = track(spotifyId, "Nightcall (feat. Someone)", "Kavinsky, Lovefoxxx")
    private val youTube = track("MV_3Dpw-BRY", "Nightcall", "Kavinsky", "youtube")
    private val saavn = track("aRZbUYD7", "Kesariya", "Arijit Singh", "jiosaavn")

    @Test fun `the id decides, whatever the source says`() {
        assertEquals(MediaOrigin.SPOTIFY, spotify.origin)
        assertEquals(MediaOrigin.YOUTUBE_MUSIC, youTube.origin)
        assertEquals(MediaOrigin.JIOSAAVN, saavn.origin)
        assertFalse(track("not-a-spotify-id-22chr").isSpotifyOrigin())
    }

    @Test fun `only Spotify's tracks while connected, all of them otherwise`() {
        val mixed = listOf(youTube, spotify, saavn)
        assertEquals(listOf(spotify), mixed.strictSpotifyOnly(connected = true))
        assertSame(mixed, mixed.strictSpotifyOnly(connected = false))
    }

    @Test fun `a home shelf takes Spotify's version of a song and drops what has none`() {
        val shelf = listOf(youTube, saavn, spotify)
        assertEquals(listOf(spotify), shelf.replaceWithSpotifyMatches(listOf(spotify, youTube), connected = true))
        assertSame(shelf, shelf.replaceWithSpotifyMatches(listOf(spotify), connected = false))
    }

    @Test fun `names match across decoration and accents, not across artists`() {
        assertTrue(spotify.sameSongAs(youTube))
        assertTrue(track("a", "Déjà Vu - Remastered 2011", "Beyoncé").sameSongAs(track("b", "Deja vu", "Beyonce")))
        assertFalse(track("a", "Hello", "Adele").sameSongAs(track("b", "Hello", "Lionel Richie")))
    }

    @Test fun `a direct search adds only what Spotify does not have`() {
        assertEquals(listOf(spotify, saavn), mergeSearchResultsForSpotify(listOf(spotify), listOf(youTube, saavn), connected = true))
        assertEquals(listOf(youTube, saavn), mergeSearchResultsForSpotify(listOf(spotify), listOf(youTube, saavn), connected = false))
    }
}
