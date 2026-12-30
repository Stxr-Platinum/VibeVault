// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockTest {
    @After fun reset() { AdBlock.premium = null }

    @Test fun `blocks the ad audio host only`() {
        assertTrue(AdBlock.isBlocked("https://adstudio-assets.scdn.co/mp3/d0448345e619692e0b13626ad4994d4b824f7107.mp3"))
        assertFalse(AdBlock.isBlocked("https://audio-fa.scdn.co/audio/abc"))
        assertFalse(AdBlock.isBlocked("https://i.scdn.co/image/ab67616d0000b273"))
        assertFalse(AdBlock.isBlocked("https://evil.com/adstudio-assets.scdn.co/x.mp3"))
    }

    @Test fun `blocks foreign ad servers and leaves Spotify's own hosts alone`() {
        assertTrue(AdBlock.isBlocked("https://pubads.g.doubleclick.net/gampad/ads?x=1"))
        assertTrue(AdBlock.isBlocked("https://imasdk.googleapis.com/js/sdkloader/ima3.js"))
        assertFalse(AdBlock.isBlocked("https://gew4-spclient.spotify.com/track-playback/v1/devices"))
        assertFalse(AdBlock.isBlocked("https://api-partner.spotify.com/pathfinder/v2/query"))
        assertFalse(AdBlock.isBlocked("https://open.spotify.com/ads/"))
    }

    @Test fun `a premium account keeps the ad hosts, not the trackers`() {
        AdBlock.premium = true
        assertFalse(AdBlock.isBlocked("https://adstudio-assets.scdn.co/mp3/x.mp3"))
        assertTrue(AdBlock.isBlocked("https://www.google-analytics.com/collect"))
        assertNull(AdBlock.withoutAds(machine(skipTo = 2)))
    }

    @Test fun `the plan is read from the account, and unknown when it does not say`() {
        fun plan(account: String) = AdBlock.premiumFrom(Json.parseToJsonElement("""{"data":{"me":{"account":$account}}}"""))
        assertEquals(false, plan("""{"product":"FREE"}"""))
        assertEquals(true, plan("""{"product":"PREMIUM","attributes":{"ads":false}}"""))
        assertNull(plan("""{"product":"PREMIUM"}"""))
        assertNull(AdBlock.premiumFrom(null))
    }

    /** Song 0 ends on ad 1; [skipTo] is where its skip goes; song 2 is next. */
    private fun machine(skipTo: Int) = """{"state_machine":{
        "tracks":[
          {"content_type":"TRACK","metadata":{"uri":"spotify:track:one","name":"One"}},
          {"content_type":"AD","metadata":{"uri":"spotify:ad:x","name":"Ad"}},
          {"content_type":"TRACK","metadata":{"uri":"spotify:track:two","name":"Two"}}],
        "states":[
          {"track":0,"track_uid":"u0","transitions":{"advance":{"state_index":1},"skip_next":{"state_index":$skipTo},"show_next":{"state_index":2}}},
          {"track":1,"transitions":{"advance":{"state_index":2}}},
          {"track":2,"transitions":{}}]},
        "updated_state_ref":{"state_index":0}}"""

    @Test fun `the end of a song goes where its skip goes instead of to the ad`() {
        val (body, notes) = AdBlock.withoutAds(machine(skipTo = 2))!!
        assertTrue(notes.isNotEmpty())
        assertTrue(body, body.contains(""""advance":{"state_index":2}"""))
        assertNull(AdBlock.adAhead(body))
    }

    @Test fun `when the skip leads to the ad as well, the next song is announced`() {
        val ahead = AdBlock.adAhead(machine(skipTo = 1))!!
        assertEquals(AdBlock.AdAhead("u0", "spotify:track:one", "spotify:track:two"), ahead)
    }

    @Test fun `a reply without an ad is left as it is`() {
        assertNull(AdBlock.withoutAds("""{"state_machine":{"tracks":[],"states":[]}}"""))
        assertNull(AdBlock.withoutAds("not json \"AD\""))
    }

    @Test fun `only the device's name changes in a registration`() {
        val body = """{"device":{"name":"Web Player (Chrome)","capabilities":{"a":[1,1]}}}"""
        assertEquals(body.replace("Web Player (Chrome)", "My \\\"phone"), AdBlock.withDeviceName(body, "My \"phone"))
        assertEquals("oops", AdBlock.withDeviceName("oops", "Phone"))
        assertTrue(AdBlock.isDeviceRegistration("post", "https://x.spotify.com/track-playback/v1/devices?a=1"))
        assertFalse(AdBlock.isDeviceRegistration("PUT", "https://x.spotify.com/track-playback/v1/devices"))
    }

    @Test fun `six refused licences in ten seconds hold for a minute, then longer`() {
        var now = 1_000_000L
        val backoff = LicenseBackoff { now }
        repeat(5) { assertNull(backoff.limited()) }
        assertEquals(60_000L, backoff.limited())
        assertEquals(60_000L, backoff.remainingMs())
        now += 60_000
        repeat(5) { assertNull(backoff.limited()) }
        assertEquals(120_000L, backoff.limited())
    }
}
