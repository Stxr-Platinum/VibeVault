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

    @Test
    fun rejectsUrlsThatCannotPlay() {
        val now = 1_700_000_000_000L
        val nowSeconds = now / 1_000L
        val base = "https://r1.googlevideo.com/videoplayback"

        assertFalse(isPlayableStreamUrl("", now))
        assertFalse(isPlayableStreamUrl("vibevault://stream?id=vid1", now))
        assertFalse(isPlayableStreamUrl("$base?expire=${nowSeconds - 1}", now))
        assertFalse(isPlayableStreamUrl("$base?itag=251&expire=${nowSeconds + 30}", now))
        assertTrue(isPlayableStreamUrl("$base?itag=251&expire=${nowSeconds + 31}", now))
        assertTrue(isPlayableStreamUrl("https://aac.saavncdn.com/1/a_320.mp4", now))
    }

    @Test
    fun cachedUrlIsDroppedOnceItsOwnExpiryIsNear() {
        var now = 1_700_000_000_000L
        val url = "https://r1.googlevideo.com/videoplayback?expire=${now / 1_000L + 60}"
        val cache = StreamUrlCache(maxEntries = 10, currentTimeMillis = { now })

        assertTrue(cache.put("vid1", url, emptyMap(), "VISIONOS", expiresInSeconds = 3_600))
        assertEquals(url, cache["vid1"]?.url)

        now += 30_000L
        assertNull(cache["vid1"])
        assertFalse(cache.put("vid1", url, emptyMap(), "VISIONOS", expiresInSeconds = 3_600))
    }

    @Test
    fun everyIdFormSharesOneKey() {
        assertEquals("vibevault:stream:vid1", streamCacheKey("vid1"))
        assertEquals(streamCacheKey("vid1"), streamCacheKey("track/vid1"))
        assertEquals(streamCacheKey("vid1"), streamCacheKey(streamCacheKey("vid1")))
        assertFalse(streamCacheKey("https://a.example/s.mp3") == streamCacheKey("https://b.example/s.mp3"))

        val cache = StreamUrlCache(maxEntries = 10, currentTimeMillis = { 1_000L })
        cache.put("track/vid1", "https://example.com/a.webm", emptyMap(), "VISIONOS", expiresInSeconds = 60)
        assertEquals("https://example.com/a.webm", cache["vid1"]?.url)
        cache.invalidate("vibevault:stream:vid1")
        assertNull(cache["track/vid1"])
    }

    @Test
    fun sourceTagTellsFilesApartButIgnoresSignatures() {
        val first = streamSourceTag("https://r1.googlevideo.com/videoplayback?expire=1&itag=251&clen=99&sig=a")
        assertEquals(first, streamSourceTag("https://r7.googlevideo.com/videoplayback?itag=251&clen=99&expire=2&sig=b"))
        assertFalse(first == streamSourceTag("https://r1.googlevideo.com/videoplayback?itag=140&clen=99"))
        assertFalse(first == streamSourceTag("https://aac.saavncdn.com/1/a_320.mp4"))
        assertFalse(
            streamSourceTag("https://aac.saavncdn.com/1/a_160.mp4") ==
                streamSourceTag("https://aac.saavncdn.com/1/a_320.mp4")
        )
    }
}
