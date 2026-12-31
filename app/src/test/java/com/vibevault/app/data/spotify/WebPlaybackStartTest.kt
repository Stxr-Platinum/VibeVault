package com.vibevault.app.data.spotify

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A play the page does not act on: found in seconds, not after the 45 s start timeout. */
@OptIn(ExperimentalCoroutinesApi::class)
class WebPlaybackStartTest {
    private val song = testTrack(spotifyId("one"))
    private val scope = TestScope(UnconfinedTestDispatcher())
    private val web = FakeWebPlayer().apply { isReady.value = true }
    private val engine = WebPlaybackEngine(
        { web }, FakePlayQueue(listOf(song)), MutableStateFlow(true), { "cookie" }, scope, clock = { scope.currentTime },
    )
    private val reloads get() = web.calls.count { it == "reload" }

    @After fun stop() = scope.cancel()

    @Test fun `a song that starts is asked for once`() {
        engine.play(song)
        web.plays(song.id)
        scope.advanceTimeBy(60_000)
        assertEquals(1, web.plays.size)
        assertEquals(0, reloads)
        assertTrue(engine.state.value.isPlaying)
    }

    @Test fun `a play the page lost is sent again, then the page is loaded again and the song starts`() {
        engine.play(song)
        scope.advanceTimeBy(4_100)
        assertEquals(2, web.plays.size)
        assertEquals(0, reloads)
        scope.advanceTimeBy(4_100)
        assertEquals(1, reloads)
        assertEquals("the song waits for the new page", song, engine.pendingWebTrack)
        web.isReady.value = true
        assertEquals(3, web.plays.size)
        web.plays(song.id)
        assertTrue(engine.state.value.isPlaying)
        assertNull(engine.state.value.error)
    }

    @Test fun `a frozen page is loaded again without a second play`() {
        web.alive = false
        engine.play(song)
        scope.advanceTimeBy(4_100 + WebPlaybackEngine.PLAY_CHECK_MS)
        assertEquals(1, web.plays.size)
        assertEquals(1, reloads)
    }

    @Test fun `a song still fetching its sound on a slow network is left alone`() {
        engine.play(song)
        web.playbackState.value = WebPlaybackState(WebPlaybackState.TRACK + song.id, false, false, true, 0, 0, 200_000)
        scope.advanceTimeBy(15_000)
        assertEquals(1, web.plays.size)
        assertEquals(0, reloads)
        assertTrue(engine.state.value.isLoading)
    }

    @Test fun `the page is loaded again once, then the user is told`() {
        engine.play(song)
        scope.advanceTimeBy(9_000)
        web.isReady.value = true
        scope.advanceTimeBy(40_000)
        assertEquals(1, reloads)
        assertNotNull(engine.state.value.error)
    }

    @Test fun `a song paused while it starts is not sent again`() {
        engine.play(song)
        engine.pause()
        scope.advanceTimeBy(30_000)
        assertEquals(1, web.plays.size)
        assertEquals(0, reloads)
        assertFalse(engine.state.value.isLoading)
    }

    @Test fun `resuming on a frozen page starts the song again where it was`() {
        engine.play(song)
        web.plays(song.id, positionMs = 60_000)
        engine.pause()
        web.alive = false
        engine.resume()
        assertFalse("resume" in web.calls)
        assertEquals(2, web.plays.size)
        assertTrue(web.plays.last().substringAfter('@').substringBefore(' ').toLong() >= 60_000)
    }
}
