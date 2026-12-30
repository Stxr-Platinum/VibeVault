package com.vibevault.app.player.service

import androidx.media3.common.C
import androidx.media3.common.Player
import com.vibevault.app.data.spotify.FakePlayQueue
import com.vibevault.app.data.spotify.FakeWebPlayer
import com.vibevault.app.data.spotify.WebPlaybackEngine
import com.vibevault.app.data.spotify.spotifyId
import com.vibevault.app.data.spotify.testTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lock screen, notification, Bluetooth and Android Auto buttons while Spotify's page plays. */
class WebSessionRoutingTest {
    private val tracks = listOf("one", "two", "three").map { testTrack(spotifyId(it)) }
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val web = FakeWebPlayer().apply { isReady.value = true }
    private val queue = FakePlayQueue(tracks)
    private var clock = 100_000L
    private val engine = WebPlaybackEngine({ web }, queue, MutableStateFlow(true), { null }, scope, clock = { clock })

    init {
        engine.play(tracks[0])
        web.plays(tracks[0].id)
        clock += 5_000
    }

    @After fun stop() = scope.cancel()

    private fun press(command: Int, index: Int = C.INDEX_UNSET, positionMs: Long = C.TIME_UNSET) = routeSeek(engine, queue, index, positionMs, command)

    @Test fun `one press that arrives twice moves one song`() {
        press(Player.COMMAND_SEEK_TO_NEXT)
        clock += 50
        press(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        assertEquals(1, queue.currentIndex.value)
        assertEquals(tracks[1], engine.state.value.track)
        assertEquals(2, web.plays.size)

        clock += 5_000
        press(Player.COMMAND_SEEK_TO_NEXT)
        assertEquals("the next press counts", 2, queue.currentIndex.value)
    }

    @Test fun `previous restarts a song under way and goes back at its start`() {
        press(Player.COMMAND_SEEK_TO_NEXT)
        web.plays(tracks[1].id, positionMs = 30_000)
        clock += 5_000
        press(Player.COMMAND_SEEK_TO_PREVIOUS)
        assertEquals(1, queue.currentIndex.value)
        assertEquals("seek 0", web.calls.last())
        web.plays(tracks[1].id, positionMs = 1)
        clock += 5_000
        press(Player.COMMAND_SEEK_TO_PREVIOUS)
        assertEquals(0, queue.currentIndex.value)
    }

    @Test fun `play, pause, seek and stop reach the page`() {
        engine.pause()
        assertEquals("pause", web.calls.last())
        assertFalse(engine.state.value.playWhenReady)
        engine.resume()
        assertEquals("resume", web.calls.last())
        press(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, queue.currentIndex.value, 42_000)
        assertEquals("seek 42000", web.calls.last())
        assertTrue(engine.state.value.positionMs >= 42_000)
        engine.deactivate()
        assertEquals("pause", web.calls.last())
        assertFalse(engine.isActive)
    }

    @Test fun `a song picked from the session's list plays once`() {
        press(Player.COMMAND_SEEK_TO_MEDIA_ITEM, index = 2, positionMs = 0)
        assertEquals(tracks[2], engine.state.value.track)
        assertEquals(2, web.plays.size)
    }

    @Test fun `the session lists the queue, or the song alone while the two disagree`() {
        assertEquals(tracks to 1, sessionPlaylist(tracks[1], tracks, 1))
        assertEquals(listOf(tracks[2]) to 0, sessionPlaylist(tracks[2], tracks, 1))
        assertEquals(listOf(tracks[0]) to 0, sessionPlaylist(tracks[0], emptyList(), -1))
    }
}
