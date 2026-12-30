package com.vibevault.app.data.spotify

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyPlaybackGuardTest {
    private var now = 10_000L
    private val guard = SpotifyPlaybackGuard { now }

    @Test fun `a double tap plays once, another song at once`() {
        assertTrue(guard.allowPlay("a"))
        now += 399
        assertFalse(guard.allowPlay("a"))
        assertTrue(guard.allowPlay("b"))
        now += 400
        assertTrue(guard.allowPlay("b"))
    }

    @Test fun `what the page says just after a command is not a change made elsewhere`() = runBlocking {
        assertTrue(guard.acceptsRemoteChange())
        guard.command { }
        now += 2_499
        assertFalse(guard.acceptsRemoteChange())
        now += 1
        assertTrue(guard.acceptsRemoteChange())
    }

    @Test fun `the same event twice counts once`() {
        assertFalse(guard.isDuplicate("x"))
        now += 249
        assertTrue(guard.isDuplicate("x"))
        assertFalse(guard.isDuplicate("y"))
        now += 250
        assertFalse(guard.isDuplicate("y"))
    }

    @Test fun `commands wait for each other`() = runBlocking {
        val order = mutableListOf<Int>()
        val gate = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) { guard.command { gate.await(); order += 1 } }
        val second = async(start = CoroutineStart.UNDISPATCHED) { guard.command { order += 2 } }
        gate.complete(Unit)
        first.await(); second.await()
        assertEquals(listOf(1, 2), order)
    }
}
