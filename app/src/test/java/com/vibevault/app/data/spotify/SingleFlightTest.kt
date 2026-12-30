package com.vibevault.app.data.spotify

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SingleFlightTest {
    private val flights = SingleFlight<String, Int>(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
    private val runs = AtomicInteger()

    @Test fun `callers of one key share a run, and another key has its own`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val shared = List(5) { async(start = CoroutineStart.UNDISPATCHED) { flights.run("a") { gate.await(); runs.incrementAndGet() } } }
        assertEquals(100, flights.run("b") { 100 })
        gate.complete(Unit)
        assertEquals(List(5) { 1 }, shared.map { it.await() })
        assertEquals("a later call runs again", 2, flights.run("a") { runs.incrementAndGet() })
    }

    @Test fun `a cancelled caller does not take the answer from the others`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) { flights.run("a") { gate.await(); 7 } }
        val second = async(start = CoroutineStart.UNDISPATCHED) { flights.run("a") { 8 } }
        first.cancel()
        gate.complete(Unit)
        assertEquals(7, second.await())
    }

    @Test fun `a failure reaches the caller and is not kept`() = runBlocking {
        assertTrue(runCatching { flights.run("a") { error("offline") } }.isFailure)
        assertEquals(1, flights.run("a") { 1 })
    }
}
