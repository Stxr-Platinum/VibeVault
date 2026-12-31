package com.vibevault.app.data.sources.addon

import com.music.jiosaavn.matcher.SaavnMatcher
import com.vibevault.app.TestServer
import com.vibevault.app.TestServer.Answer
import com.vibevault.app.data.sources.SourceConfig
import com.vibevault.app.data.sources.SourceHealth
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonSourceTest {
    private var manifest = """{"id":"x","name":"My server","version":"2","resources":["search","stream"],"allowDownloads":false}"""
    private var streamOf: (String) -> String = { id -> """{"url":"/file/$id.flac","format":"flac","headers":{"X-Key":"k"}}""" }
    private var audio = "fLaC".toByteArray() + ByteArray(60)
    private val server = TestServer { request ->
        when {
            request.path == "/manifest.json" -> Answer(manifest)
            request.path == "/search" -> Answer(
                """{"tracks":[
                    {"id":"1","title":"Golden Hour","artist":"Kacey Musgraves","duration":209,"format":"flac"},
                    {"id":"2","title":"Golden Hour","artist":"JVKE","duration":210,"format":"flac"}]}""",
            )
            request.path.startsWith("/stream/") -> Answer(streamOf(request.path.substringAfterLast('/')))
            request.path.startsWith("/file/") -> Answer(audio, type = "audio/flac")
            else -> Answer("{}", 404)
        }
    }
    private val source by lazy { AddonSource(SourceConfig(id = "a", baseUrl = server.url)) }

    @After fun stop() = server.stop()

    private fun check() = runBlocking { source.check(deep = true) }

    @Test
    fun `the wanted recording is found and its audio address is complete`() = runBlocking {
        val stream = source.find(SaavnMatcher.Target("Golden Hour", "JVKE", 209), AddonClient.TIER_LOSSLESS)
        assertEquals("${server.url}/file/2.flac", stream?.url)
        assertEquals("k", stream?.headers?.get("X-Key"))
        assertNull(source.find(SaavnMatcher.Target("Golden Hour", "Somebody Else", 209), AddonClient.TIER_LOSSLESS))
    }

    @Test
    fun `a working server passes and says what it can do`() {
        val (health, can) = check()
        assertEquals(SourceHealth.Ok("My server v2"), health)
        assertTrue(can.lossless)
        assertFalse(can.downloads)
    }

    @Test
    fun `servers that can not play are turned away`() {
        audio = "<html>".toByteArray()
        assertTrue(check().first is SourceHealth.Rejected)
        audio = "#EXTM3U".toByteArray()
        assertTrue(check().first is SourceHealth.Rejected)
        streamOf = { """{"url":"/file/same.flac"}""" }
        assertTrue(check().first is SourceHealth.Rejected)
        manifest = """{"id":"x","name":"n","resources":["lyrics"]}"""
        assertTrue(check().first is SourceHealth.Rejected)
    }

    @Test
    fun `an address is recognised as an add-on or refused`() = runBlocking {
        val found = SourceFormats.identify(server.url).getOrThrow()
        assertEquals("My server", (found as DetectedFormat.Addon).manifest.displayName)
        assertTrue(SourceFormats.identify("http://192.168.1.5:4533").getOrThrow() is DetectedFormat.Unsupported)
        assertTrue(SourceFormats.identify("").getOrThrow() is DetectedFormat.Unsupported)
    }

    @Test
    fun `plain http is refused except on the phone itself`() {
        assertTrue(AddonClient.isAllowedUrlScheme("https://a.example".toHttpUrl()))
        assertTrue(AddonClient.isAllowedUrlScheme("http://localhost:8080".toHttpUrl()))
        assertFalse(AddonClient.isAllowedUrlScheme("http://a.example".toHttpUrl()))
    }

    @Test
    fun `without a length only the same title by the same artist matches`() {
        val track = AddonTrack(id = "1", title = "Golden Hour", artist = "JVKE")
        assertNotNull(matchAddonTrack(listOf(track), SaavnMatcher.Target("Golden Hour", "JVKE", 209)))
        assertNull(matchAddonTrack(listOf(track), SaavnMatcher.Target("Golden Hour", "Kacey Musgraves", 209)))
        assertNull(matchAddonTrack(listOf(track.copy(title = "Golden Hour (Remix)")), SaavnMatcher.Target("Golden Hour", "JVKE", 209)))
    }

    @Test
    fun `Subsonic and Jellyfin answers are understood`() {
        val subsonic = AddonClient.extractTrackArray(
            """{"subsonic-response":{"status":"ok","searchResult3":{"song":[{"id":"s1","title":"T","artist":"A","duration":100,"suffix":"flac"}]}}}""",
        ).single()
        assertEquals(100, subsonic.durationSec)
        assertTrue(subsonic.isLossless)
        val jellyfin = AddonClient.extractTrackArray("""{"Items":[{"Id":"j1","Name":"T","Artists":["A"],"RunTimeTicks":1000000000}]}""").single()
        assertEquals("A", jellyfin.artist)
        assertEquals(100, jellyfin.durationSec)
    }
}
