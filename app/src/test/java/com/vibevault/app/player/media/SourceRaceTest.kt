package com.vibevault.app.player.media

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SourceRaceTest {

    @Test
    fun firstSuccessWinsAndLoserIsCancelled() = runBlocking {
        val loserCancelled = CompletableDeferred<Boolean>()
        val winner = withTimeout(5_000) {
            raceFirstSuccess<String>(
                { delay(10); "fast" },
                { try { awaitCancellation() } finally { loserCancelled.complete(true) } },
            )
        }
        assertEquals("fast", winner)
        assertTrue(loserCancelled.await())
    }

    @Test
    fun failuresAndForeignCancellationDoNotEndTheRace() = runBlocking {
        val cancelledElsewhere = CompletableDeferred<String>().apply { cancel() }
        val winner = withTimeout(5_000) {
            raceFirstSuccess<String>(
                { throw IOException("no match") },
                { cancelledElsewhere.await() },
                { delay(20); "slow" },
            )
        }
        assertEquals("slow", winner)
    }

    @Test(expected = IOException::class)
    fun throwsWhenEverySourceFails() {
        runBlocking {
            raceFirstSuccess<String>({ throw IOException("a") }, { throw IOException("b") })
        }
    }

    @Test
    fun outerCancellationReachesTheSources() = runBlocking {
        val sourceCancelled = CompletableDeferred<Boolean>()
        val result = withTimeoutOrNull(50) {
            raceFirstSuccess<String>(
                { try { awaitCancellation() } finally { sourceCancelled.complete(true) } },
            )
        }
        assertNull(result)
        assertTrue(sourceCancelled.await())
    }
}
