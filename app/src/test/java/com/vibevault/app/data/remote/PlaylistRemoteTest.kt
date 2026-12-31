package com.vibevault.app.data.remote

import com.vibevault.app.TestServer
import com.vibevault.app.data.remote.dto.PlaylistTrackDto
import com.vibevault.app.data.remote.dto.SupabaseSpotifyPlaylistTrackDto
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Counts real requests against a server on this machine. */
class PlaylistRemoteTest {
    private var rowsPerPlaylist = 0
    private val server = TestServer { request ->
        val query = request.query
        val ids = query["playlist_id"].orEmpty().removePrefix("in.(").removeSuffix(")").split(',').map { it.trim('"') }.filter { it.isNotBlank() }
        val offset = query["offset"]?.toInt() ?: 0
        val limit = minOf(query["limit"]?.toInt() ?: Int.MAX_VALUE, 1000)
        val rows = ids.flatMap { id -> (0 until rowsPerPlaylist).map { id to it } }.drop(offset).take(limit)
        TestServer.Answer(rows.joinToString(",", "[", "]") { (id, n) ->
            """{"user_id":"u","playlist_id":"$id","spotify_track_id":"t$n","title":"T","artist":"A","album":"B","cover_url":"","duration_ms":1,"position":$n}"""
        })
    }
    private val requests get() = server.requests
    private val client = createSupabaseClient(server.url, "key") { install(Postgrest) }
    private val remote = PlaylistRemote(client.postgrest)

    @After
    fun stop() = server.stop()

    @Test
    fun `the songs of a whole library take one request, not one per playlist`() = runBlocking {
        rowsPerPlaylist = 9
        val tracks = remote.spotifyTracks("u", (1..100).map { "p$it" })
        assertEquals(900, tracks.size)
        assertEquals(1, requests.size)
        assertEquals("eq.u", requests.single().query["user_id"])
    }

    @Test
    fun `answers cut at a thousand rows are read to the end`() = runBlocking {
        rowsPerPlaylist = 2500
        assertEquals(2500, remote.spotifyTracks("u", listOf("p")).distinctBy { it.position }.size)
        assertEquals(3, requests.size)
    }

    @Test
    fun `an empty library asks for nothing`() = runBlocking {
        assertTrue(remote.playlistTracks(emptyList()).isEmpty())
        remote.saveSpotifyTracks(emptyList())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `songs are written together and a taken-back removal is spelled out`() = runBlocking {
        remote.saveSpotifyTracks((0 until 300).map { SupabaseSpotifyPlaylistTrackDto("u", "p", "t$it", "T", "A", "B", "", 1, it) })
        remote.savePlaylistTracks(listOf(PlaylistTrackDto(playlistId = "p", trackId = "a"), PlaylistTrackDto(playlistId = "p", trackId = "b", isDeleted = true)))
        assertEquals(listOf("POST", "POST"), requests.map { it.method })
        assertTrue(requests.last().body.contains("\"is_deleted\":false"))
    }
}
