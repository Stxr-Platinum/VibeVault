package com.vibevault.app.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionArtworkResolverTest {

    private val search = """
        {"resultCount":3,"results":[
          {"artistName":"Karaoke Crew","trackName":"Anti-Hero","collectionName":"Hits","collectionViewUrl":"https://music.apple.com/us/album/hits/1?i=1"},
          {"artistName":"Taylor Swift","trackName":"Anti-Hero","collectionName":"Anti-Hero - Single","collectionViewUrl":"https://music.apple.com/us/album/single/2?i=2"},
          {"artistName":"Taylor Swift","trackName":"Anti-Hero","collectionName":"Midnights","collectionViewUrl":"https://music.apple.com/us/album/midnights/3?i=3"}
        ]}
    """

    private fun page(json: String) =
        """<html><script type="application/json" id="serialized-server-data">$json</script></html>"""

    @Test
    fun `search prefers the played album and never takes another artist`() {
        assertEquals(
            "https://music.apple.com/us/album/midnights/3",
            MotionArtworkResolver.albumPageUrl(search, "Taylor Swift", "Anti-Hero", "Midnights")
        )
        assertEquals(
            "https://music.apple.com/us/album/single/2",
            MotionArtworkResolver.albumPageUrl(search, "Taylor Swift", "Anti‐Hero (Official Audio)", "")
        )
        assertNull(MotionArtworkResolver.albumPageUrl(search, "Someone Else", "Anti-Hero", "Midnights"))
        assertNull(MotionArtworkResolver.albumPageUrl("""{"results":[]}""", "Taylor Swift", "Anti-Hero", ""))
    }

    @Test
    fun `primary artist drops guests and channel suffixes`() {
        assertEquals("The Weeknd", MotionArtworkResolver.primaryArtist("The Weeknd, Anitta & Others"))
        assertEquals("Adele", MotionArtworkResolver.primaryArtist("Adele - Topic"))
        assertEquals("Drake", MotionArtworkResolver.primaryArtist("Drake feat. Rihanna"))
    }

    @Test
    fun `finds the square clip and tolerates pages without one`() {
        val html = page(
            """[{"data":{"sections":[{"videoArtwork":{"dictionary":{"motionDetailSquare":{"video":"https://example.com/a.m3u8"}}}}]}}]"""
        )
        assertEquals("https://example.com/a.m3u8", MotionArtworkResolver.findMotionVideo(html))
        assertNull(MotionArtworkResolver.findMotionVideo(page("""[{"videoArtwork":null,"tallVideoArtwork":null}]""")))
        assertNull(MotionArtworkResolver.findMotionVideo("<html></html>"))
    }
}
