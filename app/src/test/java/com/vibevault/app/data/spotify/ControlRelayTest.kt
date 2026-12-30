// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlRelayTest {

    @Test fun `playback commands, states and play reports leave from the app`() {
        assertTrue(ControlRelay.isRelayed("https://gew4-spclient.spotify.com/connect-state/v1/player/command/from/a/to/b"))
        assertTrue(ControlRelay.isRelayed("https://gew4-spclient.spotify.com/track-playback/v1/devices/a/state"))
        assertTrue(ControlRelay.isRelayed("https://gew4-spclient.spotify.com/melody/v1/msg/batch"))
    }

    @Test fun `telemetry, sign-in, audio and other hosts stay with the page`() {
        assertFalse(ControlRelay.isRelayed("https://gew4-spclient.spotify.com/melody/v1/time"))
        assertFalse(ControlRelay.isRelayed("https://gew4-spclient.spotify.com/gabo-receiver-service/v3/events"))
        assertFalse(ControlRelay.isRelayed("https://accounts.spotify.com/melody/v1/msg/x"))
        assertFalse(ControlRelay.isRelayed("https://audio-fa.scdn.co/audio/abc"))
        assertFalse(ControlRelay.isRelayed("https://gew4-spclient.spotify.com/widevine-license/v1/audio/license"))
        assertFalse(ControlRelay.isRelayed("https://evil.com/x.spotify.com/connect-state/v1/player"))
    }

    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    /** A relayed command carries the header set desktop Chrome's carries, and no cookie. */
    @Test fun `a relayed command carries the headers of Chrome's own`() {
        val chrome = javaClass.getResource("/chrome-command-headers.txt")!!.readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        val given = json("""{"authorization":"Bearer t","client-token":"c","app-platform":"WebPlayer","spotify-app-version":"1.2.3","content-type":"application/json","Cookie":"sp_dc=x","X-Requested-With":"com.vibevault.app"}""")
        val page = json("""{"userAgent":"Mozilla/5.0 (X11; Linux x86_64) Chrome/155.0.0.0","brands":"\"Chromium\";v=\"155\"","mobile":"?0","platform":"Linux","acceptLanguage":"fr-CH,fr;q=0.9"}""")
        val h = ControlRelay.relayHeaders(given, page, "fallback", "en", "fallback")
        // OkHttp adds Content-Length for the body, the decoding interceptor Accept-Encoding.
        val sent = (h.names().map { it.lowercase() } + "content-length" + "accept-encoding").toSortedSet()
        assertEquals(chrome.getValue("names").split(',').toSortedSet(), sent)
        assertNull(h["Cookie"])
        assertNull(h["X-Requested-With"])
        listOf("accept", "priority", "origin", "referer", "sec-fetch-site", "sec-fetch-mode", "sec-fetch-dest", "sec-ch-ua-mobile", "sec-ch-ua-platform")
            .forEach { name -> assertEquals(name, chrome.getValue(name), h[name]) }
        assertEquals("fr-CH,fr;q=0.9", h["Accept-Language"])
    }

    @Test fun `the page's own Accept is kept, and the fallbacks stand in for a page not heard yet`() {
        val h = ControlRelay.relayHeaders(json("""{"Accept":"application/json"}"""), null, "ua", "en", "b")
        assertEquals("application/json", h["accept"])
        assertEquals("ua", h["User-Agent"])
    }

    @Test fun `an answer cannot break out of the script that carries it`() {
        val script = ControlRelay.doneScript(7, 200, ControlRelay.formatHeadersJson(listOf("a" to "b")), "\");alert(1);(\"", "doc")
        assertTrue(script, script.contains("(7, 200, \"{\\\"a\\\":\\\"b\\\"}\", \"\\\");alert(1);(\\\"\", \"doc\")"))
    }
}
