package com.vibevault.app.data.spotify

import com.music.spotify.Spotify
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class SpotifySyncQueueTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "writes.json") }
    private val sent = mutableListOf<SpotifyWrite>()
    private var failure: Exception? = null
    private fun queue() = SpotifySyncQueue(file) { write -> failure?.let { throw it }; sent += write }

    @Test fun `the newest change to a song wins`() = runBlocking {
        val queue = queue()
        queue.add(SpotifyWrite(SpotifyWrite.Kind.LIKE, "a"))
        queue.add(SpotifyWrite(SpotifyWrite.Kind.ADD, "a", "playlist"))
        queue.add(SpotifyWrite(SpotifyWrite.Kind.UNLIKE, "a"))
        assertTrue(queue.drain())
        assertEquals(listOf(SpotifyWrite.Kind.ADD, SpotifyWrite.Kind.UNLIKE), sent.map { it.kind })
        assertTrue(queue.pending().isEmpty())
    }

    @Test fun `a lost network keeps the change, also across a restart`() = runBlocking {
        failure = IOException("offline")
        queue().apply { add(SpotifyWrite(SpotifyWrite.Kind.LIKE, "a")); assertFalse(drain()) }
        failure = null
        assertTrue(queue().drain())
        assertEquals("a", sent.single().trackId)
    }

    @Test fun `a change Spotify will never take is dropped and the next one goes`() = runBlocking {
        val queue = SpotifySyncQueue(file) { if (it.trackId == "a") throw Spotify.SpotifyException(404, "gone") else sent += it }
        queue.add(SpotifyWrite(SpotifyWrite.Kind.LIKE, "a"))
        queue.add(SpotifyWrite(SpotifyWrite.Kind.LIKE, "b"))
        assertTrue(queue.drain())
        assertEquals(listOf("b"), sent.map { it.trackId })
    }
}
