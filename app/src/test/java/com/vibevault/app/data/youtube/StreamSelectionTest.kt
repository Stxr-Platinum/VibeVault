package com.vibevault.app.data.youtube

import com.music.innertube.models.YouTubeClient
import com.music.jiosaavn.matcher.SaavnMatcher
import com.music.jiosaavn.models.SaavnArtistItem
import com.music.jiosaavn.models.SaavnArtists
import com.music.jiosaavn.models.SaavnSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamSelectionTest {

    private val fastOrder = listOf(
        YouTubeClient.VISIONOS,
        YouTubeClient.IOS,
        YouTubeClient.ANDROID_VR_1_65_10,
        YouTubeClient.IPADOS,
        YouTubeClient.ANDROID_VR_1_43_32,
    )

    @Test
    fun nativeClientsComeFirstWithoutDuplicates() {
        val order = orderStreamClients(listOf(YouTubeClient.VISIONOS, YouTubeClient.WEB_REMIX), preferredKey = null)
        assertEquals(fastOrder + YouTubeClient.WEB_REMIX, order)
    }

    @Test
    fun lastWorkingClientIsPromoted() {
        val order = orderStreamClients(emptyList(), clientKey(YouTubeClient.IPADOS))
        assertEquals(YouTubeClient.IPADOS, order.first())
        assertEquals(fastOrder.size, order.size)
        assertEquals(fastOrder, orderStreamClients(emptyList(), "GONE:1.0"))
    }

    @Test
    fun onlyBrowserAndTvClientsAreWeb() {
        assertFalse(fastOrder.any { it.isWeb })
        assertTrue(listOf(YouTubeClient.WEB_REMIX, YouTubeClient.MWEB, YouTubeClient.TVHTML5).all { it.isWeb })
    }

    @Test
    fun raceOnlyTrustsSaavnMatchesThatAgreeOnArtistAndDuration() {
        val target = SaavnMatcher.Target(title = "Golden Hour", artist = "JVKE", durationSec = 209)
        fun song(name: String, artist: String, duration: Int?) = SaavnSong(
            name = name,
            duration = duration,
            artists = SaavnArtists(primary = listOf(SaavnArtistItem(name = artist))),
        )

        assertTrue(isConfidentSaavnMatch(song("Golden Hour", "JVKE", 212), target))
        assertFalse(isConfidentSaavnMatch(song("Golden Hour", "Kacey Musgraves", 209), target))
        assertFalse(isConfidentSaavnMatch(song("Golden Hour", "JVKE", 260), target))
        assertFalse(isConfidentSaavnMatch(song("Golden Hour", "JVKE", null), target))
        assertFalse(isConfidentSaavnMatch(song("Golden Hour Piano", "JVKE", 218), target))
        assertFalse(isConfidentSaavnMatch(song("Golden Hour", "JVKE", 209), target.copy(durationSec = null)))
    }
}
