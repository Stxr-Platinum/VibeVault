package com.vibevault.app.player.media

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SourceRaceTest {

    @Test
    fun firstSuccessWinsAndLoserIsCancelled() = runBlocking {
        val loserCancelled = CompletableDeferred<Boolean>()
        val winner = withTimeout(5_000) {
            raceInOrder<String>(0, listOf(
                { delay(10); "fast" },
                { try { awaitCancellation() } finally { loserCancelled.complete(true) } },
            ))
        }
        assertEquals("fast", winner)
        assertTrue(loserCancelled.await())
    }

    @Test
    fun failuresAndForeignCancellationDoNotEndTheRace() = runBlocking {
        val cancelledElsewhere = CompletableDeferred<String>().apply { cancel() }
        val winner = withTimeout(5_000) {
            raceInOrder<String>(0, listOf(
                { throw IOException("no match") },
                { cancelledElsewhere.await() },
                { delay(20); "slow" },
            ))
        }
        assertEquals("slow", winner)
    }

    @Test(expected = IOException::class)
    fun throwsWhenEverySourceFails() {
        runBlocking {
            raceInOrder<String>(0, listOf({ throw IOException("a") }, { throw IOException("b") }))
        }
    }

    @Test
    fun outerCancellationReachesTheSources() = runBlocking {
        val sourceCancelled = CompletableDeferred<Boolean>()
        val result = withTimeoutOrNull(50) {
            raceInOrder<String>(0, listOf(
                { try { awaitCancellation() } finally { sourceCancelled.complete(true) } },
            ))
        }
        assertNull(result)
        assertTrue(sourceCancelled.await())
    }

    @Test
    fun theFirstSourceHasTheHeadStartToItself() = runTest {
        val started = mutableListOf<String>()
        val winner = raceInOrder<String>(1_500, listOf(
            { started += "first"; delay(1_400); "first" },
            { started += "second"; "second" },
        ))
        assertEquals("first", winner)
        assertEquals(listOf("first"), started)
    }

    @Test
    fun theNextSourceStartsAfterTheHeadStartOrOnAFailure() = runTest {
        assertEquals("second", raceInOrder<String>(1_500, listOf({ awaitCancellation() }, { delay(100); "second" })))
        assertEquals(1_600L, currentTime)
        assertEquals("second", raceInOrder<String>(1_500, listOf({ throw IOException("no match") }, { "second" })))
        assertEquals(1_600L, currentTime)
    }
}
