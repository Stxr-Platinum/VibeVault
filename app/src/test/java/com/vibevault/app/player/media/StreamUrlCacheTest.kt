package com.vibevault.app.player.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamUrlCacheTest {

    @Test
    fun returnsCachedEntryBeforeExpiryAndEvictsAfterExpiry() {
        var now = 1_000L
        val cache = StreamUrlCache(maxEntries = 10, currentTimeMillis = { now })

        val stored = cache.put(
            mediaId = "vid1",
            url = "https://example.com/audio.webm",
            requestHeaders = mapOf("User-Agent" to "TestAgent"),
            clientName = "ANDROID_VR",
            expiresInSeconds = 60,
        )
        assertTrue(stored)
        assertEquals("https://example.com/audio.webm", cache["vid1"]?.url)
        assertEquals("ANDROID_VR", cache.clientName("vid1"))

        now += 59_000L
        assertEquals("https://example.com/audio.webm", cache["vid1"]?.url)

        now += 1_000L
        assertNull(cache["vid1"])
    }

    @Test
    fun invalidateAdvancesGenerationAndBlocksStaleWrite() {
        val cache = StreamUrlCache(maxEntries = 10, currentTimeMillis = { 1_000L })
        val genBefore = cache.generation("vid1")

        cache.invalidate("vid1")

        val stored = cache.put(
            mediaId = "vid1",
            url = "https://stale.example.com/audio.webm",
            requestHeaders = emptyMap(),
            clientName = "ANDROID_VR",
            expiresInSeconds = 60,
            expectedGeneration = genBefore,
        )
        assertFalse(stored)
        assertNull(cache["vid1"])
    }

    @Test
    fun invalidateByUrlEvictsMatchingEntriesAndAdvancesGeneration() {
        val cache = StreamUrlCache(maxEntries = 10, currentTimeMillis = { 1_000L })
        cache.put(
            mediaId = "vid1",
            url = "https://cdn.example.com/bad.webm",
            requestHeaders = emptyMap(),
            clientName = "ANDROID_VR",
            expiresInSeconds = 120,
        )
        cache.put(
            mediaId = "vid2",
            url = "https://cdn.example.com/good.webm",
            requestHeaders = emptyMap(),
            clientName = "VISIONOS",
            expiresInSeconds = 120,
        )

        val genBefore = cache.generation("vid1")
        cache.invalidateByUrl("https://cdn.example.com/bad.webm")

        assertNull(cache["vid1"])
        assertEquals("https://cdn.example.com/good.webm", cache["vid2"]?.url)
        assertTrue(cache.generation("vid1") > genBefore)
    }
}
