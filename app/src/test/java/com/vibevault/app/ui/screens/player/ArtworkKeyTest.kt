package com.vibevault.app.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkKeyTest {

    private fun assertSameArtwork(a: String, b: String) = assertEquals(ArtworkKey.parse(a), ArtworkKey.parse(b))

    @Test
    fun `size variants of one cover share a key`() {
        assertSameArtwork("https://lh3.googleusercontent.com/abc=w60-h60-l90-rj", "https://lh3.googleusercontent.com/abc=w1200-h1200-l90-rj")
        assertSameArtwork("https://i.ytimg.com/vi/ID123/hqdefault.jpg", "https://i.ytimg.com/vi_webp/ID123/maxresdefault.webp")
        assertSameArtwork("https://i.scdn.co/image/ab67616d00004851aabbccdd", "https://i.scdn.co/image/ab67616d0000b273aabbccdd")
        assertSameArtwork("https://c.saavncdn.com/1/Song-2020-150x150.jpg", "https://c.saavncdn.com/1/Song-2020-500x500.jpg")
        assertSameArtwork("https://is1-ssl.mzstatic.com/image/x.jpg/100x100bb.jpg", "https://is1-ssl.mzstatic.com/image/x.jpg/3000x3000bb.jpg")
    }

    @Test
    fun `different covers keep different keys`() {
        assertNotEquals(ArtworkKey.parse("https://i.ytimg.com/vi/A/hqdefault.jpg"), ArtworkKey.parse("https://i.ytimg.com/vi/B/hqdefault.jpg"))
        assertNotEquals(ArtworkKey.parse("https://i.scdn.co/image/ab67616d0000b273aa"), ArtworkKey.parse("https://i.scdn.co/image/ab67616d0000b273bb"))
        assertNotEquals(ArtworkKey.parse("content://art/1"), ArtworkKey.parse("content://art/2"))
        assertNull(ArtworkKey.parse(" "))
    }

    @Test
    fun `direction follows the queue and its wraparound`() {
        val queue = listOf("a", "b", "c", "d")
        assertEquals(1, trackChangeDirection(queue, "a", 1))
        assertEquals(-1, trackChangeDirection(queue, "c", 1))
        assertEquals(1, trackChangeDirection(queue, "d", 0))
        assertEquals(-1, trackChangeDirection(queue, "a", 3))
        assertEquals(-1, trackChangeDirection(listOf("a", "b"), "b", 0))
        assertEquals(1, trackChangeDirection(queue, "gone", 0))
    }
}
