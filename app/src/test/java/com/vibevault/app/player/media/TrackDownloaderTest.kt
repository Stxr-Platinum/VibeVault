package com.vibevault.app.player.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackDownloaderTest {

    private val webm = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01)
    private val mp4 = byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66)

    @Test
    fun `extension follows the stream bytes`() {
        assertEquals("Artist - Song.webm", downloadFileName("Artist", "Song", webm))
        assertEquals("Artist - Song.m4a", downloadFileName("Artist", "Song", mp4))
        assertEquals("Artist - Song.flac", downloadFileName("Artist", "Song", "fLaC".toByteArray()))
        assertEquals("Artist - Song.mp3", downloadFileName("Artist", "Song", "ID3 ".toByteArray()))
        assertEquals("Artist - Song.mp3", downloadFileName("Artist", "Song", byteArrayOf(-1, 0xFB.toByte(), 0, 0)))
    }

    @Test
    fun `file name is safe and short enough`() {
        assertEquals("AC_DC - What_ _Live_.m4a", downloadFileName("AC/DC", "What? \"Live\"", mp4))
        assertTrue(downloadFileName("क".repeat(200), "Song", mp4).toByteArray().size <= 255)
    }
}
