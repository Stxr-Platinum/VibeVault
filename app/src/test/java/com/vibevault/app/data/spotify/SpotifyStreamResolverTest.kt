package com.vibevault.app.data.spotify

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class SpotifyStreamResolverTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 1_700_000_000_000L
    private var fetches = 0
    private fun cache(maxBytes: Long = 1_000_000) = SpotifyStreamResolver(folder.root, { now }, maxBytes)
    private suspend fun SpotifyStreamResolver.get(key: String, fail: Boolean = false) =
        resolve(key, String.serializer(), ttlMs = 1_000) { if (fail) throw IOException("offline"); fetches++; "$key$fetches" }

    @Test fun `read once while young, from disk after a restart, again when old`() = runBlocking {
        val cache = cache()
        assertEquals("a1", cache.get("a"))
        assertEquals("a1", cache.get("a"))
        assertEquals("a1", cache().get("a"))
        now += 2_000
        assertEquals("the old value stands in for a lost network", "a1", cache.get("a", fail = true))
        assertEquals("a2", cache.get("a"))
    }

    @Test fun `clearing forgets memory and disk`() = runBlocking {
        val cache = cache()
        cache.get("a")
        cache.clear()
        assertTrue(folder.root.listFiles()!!.isEmpty())
        assertEquals("a2", cache.get("a"))
    }
}
