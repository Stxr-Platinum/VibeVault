package com.vibevault.app.data.spotify

import android.content.ContextWrapper
import com.vibevault.app.domain.model.Track
import com.vibevault.app.player.media.StreamResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cold start and the queue: what is asked of the page, and that no other source ever gets a Spotify song. */
class WebPlaybackEngineTest {
    private val one = testTrack(spotifyId("one"))
    private val two = testTrack(spotifyId("two"))
    private val youTube = testTrack("MV_3Dpw-BRY")

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val web = FakeWebPlayer()
    private val connected = MutableStateFlow(true)
    private var clock = 100_000L
    private var created = 0
    private val handedBack = mutableListOf<Track>()

    private fun engine(queue: PlayQueue) =
        WebPlaybackEngine({ created++; web }, queue, connected, { "cookie" }, scope, clock = { clock })
            .also { engine -> scope.launch { engine.handBack.collect { handedBack += it } } }

    @After fun stop() = scope.cancel()

    @Test fun `a song asked for while the page warms up waits for it and starts once, with no fallback`() {
        val engine = engine(FakePlayQueue(listOf(one, two)))
        assertTrue("the engine takes the song: the caller stops there", engine.play(one))
        assertEquals(one, engine.pendingWebTrack)
        assertTrue(engine.state.value.isLoading)
        assertEquals(listOf("start cookie"), web.calls)

        web.isReady.value = true
        assertEquals(listOf("play ${one.id}@0 [${two.id}]"), web.plays)
        assertNull(engine.pendingWebTrack)
        web.plays(one.id)
        assertTrue(engine.state.value.isPlaying)
        assertTrue("nothing goes to another source", handedBack.isEmpty())
    }

    @Test fun `only the last song asked for during the warm-up plays`() {
        val engine = engine(FakePlayQueue(listOf(one, two)))
        engine.play(one)
        engine.play(two)
        web.isReady.value = true
        assertEquals(1, web.plays.size)
        assertTrue(web.plays.single().startsWith("play ${two.id}@"))
    }

    @Test fun `a login is asked for, and the song starts after it`() {
        val engine = engine(FakePlayQueue(listOf(one)))
        engine.play(one)
        web.loginRequired.value = true
        assertTrue(engine.state.value.loginRequired)
        assertEquals(one, engine.pendingWebTrack)
        web.loginRequired.value = false
        web.isReady.value = true
        assertFalse(engine.state.value.loginRequired)
        assertEquals(1, web.plays.size)
        assertTrue(handedBack.isEmpty())
    }

    @Test fun `a refusal is one error with a retry, still without a fallback`() {
        val engine = engine(FakePlayQueue(listOf(one)))
        web.isReady.value = true
        engine.play(one)
        web.events.tryEmit(WebPlayerEvent.Refused(402))
        assertNotNull(engine.state.value.error)
        assertEquals("the song stays on screen", one, engine.state.value.track)
        assertFalse(engine.state.value.playWhenReady)
        engine.retry()
        assertNull(engine.state.value.error)
        assertEquals(2, web.plays.size)
        assertTrue(handedBack.isEmpty())
    }

    @Test fun `not connected, nothing is created and the song is not taken`() {
        connected.value = false
        val engine = engine(FakePlayQueue(listOf(one)))
        engine.warmUp()
        assertFalse(engine.play(one))
        assertFalse(engine.prepare(one, 5))
        assertEquals(0, created)
        assertTrue(web.calls.isEmpty())
    }

    @Test fun `disconnecting lets go of the session`() {
        val engine = engine(FakePlayQueue(listOf(one)))
        engine.play(one)
        connected.value = false
        assertFalse(engine.isActive)
        assertNull(engine.pendingWebTrack)
    }

    @Test fun `a song that is not Spotify's goes to ExoPlayer, from the queue too`() {
        val queue = FakePlayQueue(listOf(one, youTube))
        val engine = engine(queue)
        assertFalse(engine.play(youTube))
        web.isReady.value = true
        engine.play(one)
        engine.skipToNext()
        assertFalse(engine.isActive)
        assertEquals(listOf(youTube), handedBack)
        assertEquals("pause", web.calls.last())
    }

    @Test fun `the page going on by itself moves the queue without a second command`() {
        val queue = FakePlayQueue(listOf(one, two))
        val engine = engine(queue)
        web.isReady.value = true
        engine.play(one)
        web.plays(one.id)
        web.plays(two.id)
        assertEquals(two, engine.state.value.track)
        assertEquals(1, queue.currentIndex.value)
        assertEquals(1, web.plays.size)
    }

    @Test fun `a lost page plays the song on from where it was`() {
        val engine = engine(FakePlayQueue(listOf(one)))
        web.isReady.value = true
        engine.play(one)
        web.plays(one.id, positionMs = 60_000)
        web.isReady.value = false
        assertTrue(engine.state.value.isLoading)
        web.isReady.value = true
        val again = web.plays.last().substringAfter('@').substringBefore(' ').toLong()
        assertTrue("$again", again in 60_000L..70_000L)
    }

    @Test fun `the stream resolver refuses Spotify's songs while connected, and only those`() {
        val resolver = StreamResolver(ContextWrapper(null), { error("no cache here") }, { error("no sources here") }) { connected.value }
        assertTrue(resolver.belongsToWebPlayer(one.id))
        assertTrue(resolver.belongsToWebPlayer("track/${one.id}"))
        assertFalse(resolver.belongsToWebPlayer(youTube.id))
        connected.value = false
        assertFalse(resolver.belongsToWebPlayer(one.id))
    }
}
