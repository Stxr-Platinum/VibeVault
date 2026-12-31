package com.vibevault.app.data.spotify

import com.vibevault.app.domain.model.Playlist
import com.vibevault.app.domain.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyPlaylistsTest {
    private fun spotify(n: Int, title: String = "Song $n", ms: Long = 200_000) = Track("$n".padStart(22, 'A'), title, "Artist", "", "", durationMs = ms)
    private fun youTube(id: String, title: String = id, ms: Long = 200_000) = Track(id, title, "Artist", "", "", durationMs = ms)
    private fun playlist(id: String, owner: String?) = Playlist(id = id, title = id, ownerId = owner)

    @Test
    fun `only playlists of the connected account are offered`() {
        val all = listOf(playlist("mine", "me"), playlist("followed", "spotify"), playlist("unknown", null), playlist("blank", ""))
        assertEquals(listOf("mine"), all.ownedBy("me").map { it.id })
        assertTrue(all.ownedBy(null).isEmpty())
        assertTrue(all.ownedBy("").isEmpty())
    }

    @Test
    fun `a song from elsewhere is matched by name and length`() {
        val song = youTube("dQw4w9WgXcQ", "Song (Official Video)", 201_000)
        val found = listOf(spotify(1, "Song", 320_000), spotify(2, "Song - Live", 200_000), spotify(3, "Song", 199_000))
        assertEquals(found[2], found.recordingOf(song))
        assertNull(found.take(2).recordingOf(song))
    }

    @Test
    fun `Spotify's list wins and VibeVault's own songs stay`() {
        val only = youTube("onlyHere123")
        val merged = mergeSpotifyPlaylist(
            spotify = listOf(spotify(1), spotify(2)), copy = listOf(spotify(9), only), here = listOf(spotify(9)), added = emptySet(), removed = emptySet()
        )
        assertEquals(listOf(spotify(1), spotify(2), only), merged)
    }

    @Test
    fun `changes on their way survive an older answer`() {
        val merged = mergeSpotifyPlaylist(
            spotify = listOf(spotify(1), spotify(2)), copy = null, here = listOf(spotify(1), spotify(3)),
            added = setOf(spotify(3).id), removed = setOf(spotify(2).id)
        )
        assertEquals(listOf(spotify(1), spotify(3)), merged)
    }

    @Test
    fun `without an answer nothing changes, and a song removed elsewhere goes`() {
        val here = listOf(spotify(1), youTube("a"))
        assertEquals(here, mergeSpotifyPlaylist(null, null, here, emptySet(), emptySet()))
        assertEquals(listOf(spotify(1)), mergeSpotifyPlaylist(listOf(spotify(1)), listOf(spotify(1)), here, emptySet(), emptySet()))
    }
}
