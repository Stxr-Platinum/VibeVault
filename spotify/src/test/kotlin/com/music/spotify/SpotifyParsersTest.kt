package com.music.spotify

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyParsersTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private val song = """{"uri":"spotify:track:t1","name":"One","duration":{"totalMilliseconds":1500},
        "artists":{"items":[{"uri":"spotify:artist:a1","profile":{"name":"Artist"}}]},
        "albumOfTrack":{"uri":"spotify:album:b1","name":"Album","coverArt":{"sources":[{"url":"https://i.scdn.co/x","width":300,"height":300}]}}}"""

    @Test fun `a search gives its songs and skips rows that are none`() {
        val found = Spotify.parseTrackSearch(json("""{"data":{"searchV2":{"tracksV2":{"items":[{"item":{"data":$song}},{"item":{"data":{"__typename":"NotFound"}}},{}]}}}}"""))
        assertEquals(listOf("t1"), found.map { it.id })
        assertEquals("One", found.single().name)
        assertEquals("Artist", found.single().artists.single().name)
        assertEquals(1500, found.single().durationMs)
    }

    @Test fun `recent plays keep songs only, once each, in milliseconds`() {
        fun row(uri: String) = """{"entity":{"data":{"uri":"$uri","identityTrait":{"name":"One","contributors":{"items":[{"name":"Artist","uri":"spotify:artist:a1"}]}},"consumptionExperienceTrait":{"duration":{"seconds":90}}}}}"""
        val recent = Spotify.parseRecents(json("""{"data":{"lists":[{"items":{"items":[${row("spotify:track:t1")},${row("spotify:playlist:p")},${row("spotify:track:t1")}]}}]}}"""))
        assertEquals(listOf("t1"), recent.map { it.id })
        assertEquals(90_000, recent.single().durationMs)
    }

    @Test fun `a canvas is its video, and null for a picture or a song without one`() {
        fun answer(canvas: String) = json("""{"data":{"trackUnion":{"canvas":$canvas}}}""")
        assertEquals("https://canvaz.scdn.co/x.cnvs.mp4", Spotify.parseCanvas(answer("""{"type":"VIDEO_LOOPING","url":"https://canvaz.scdn.co/x.cnvs.mp4"}""")))
        assertNull(Spotify.parseCanvas(answer("""{"type":"IMAGE","url":"https://canvaz.scdn.co/x.jpg"}""")))
        assertNull(Spotify.parseCanvas(answer("null")))
        assertThrows(Spotify.SpotifyException::class.java) { Spotify.parseCanvas(json("""{"data":null}""")) }
    }

    @Test fun `an artist page has its releases, play counts and playlists`() {
        fun release(id: String, type: String) = """{"uri":"spotify:album:$id","name":"$id","type":"$type","date":{"year":2024}}"""
        val page = Spotify.parseArtistOverview(json("""{"data":{"artistUnion":{"uri":"spotify:artist:a1","profile":{"name":"Artist","verified":true,
            "biography":{"text":"Hi"},"playlistsV2":{"items":[{"data":{"uri":"spotify:playlist:p1","name":"Mine"}},{"data":{"__typename":"NotFound"}}]}},
            "stats":{"monthlyListeners":12},
            "discography":{"topTracks":{"items":[{"track":{"uri":"spotify:track:t1","name":"One","playcount":"5000000000"}}]},
              "popularReleasesAlbums":{"items":[${release("b1", "ALBUM")}]},
              "singles":{"items":[{"releases":{"items":[${release("s1", "SINGLE")}]}}]}},
            "relatedContent":{"featuringV2":{"items":[{"data":{"uri":"spotify:playlist:p2","name":"This Is","ownerV2":{"data":{"name":"Spotify"}}}}]}}}}}"""))
        assertTrue(page.verified)
        assertEquals(12L, page.monthlyListeners)
        assertEquals(mapOf("t1" to 5_000_000_000L), page.playCounts)
        assertEquals(listOf("b1"), page.albums.map { it.id })
        assertEquals(listOf("s1" to "SINGLE"), page.discography.map { it.id to it.type })
        assertEquals(listOf("p1", "p2"), page.playlists.map { it.id })
        assertEquals("Spotify", page.playlists.last().owner?.displayName)
    }

    @Test fun `an answer without data is an empty list, a missing artist an error`() {
        assertTrue(Spotify.parseTrackSearch(json("{}")).isEmpty())
        assertTrue(Spotify.parseRecents(json("""{"data":null}""")).isEmpty())
        assertTrue(Spotify.parseCategories(json("""{"data":{}}""")).isEmpty())
        assertThrows(Spotify.SpotifyException::class.java) { Spotify.parseArtistOverview(json("""{"data":{"artistUnion":null}}""")) }
    }
}
