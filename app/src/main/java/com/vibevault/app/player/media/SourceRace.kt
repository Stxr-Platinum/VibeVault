package com.vibevault.app.player.media

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

/** [runCatching] for suspending work: throws if the calling coroutine was cancelled meanwhile. */
internal suspend inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    runCatching(block).also { currentCoroutineContext().ensureActive() }

/**
 * Runs [sources] in order and returns the first success, cancelling the rest. Each has [headStartMs] to
 * itself; the next one joins when that is over, or at once when one fails. Throws when every source has failed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun <T> raceInOrder(headStartMs: Long, sources: List<suspend () -> T>): T = coroutineScope {
    val results = Channel<Result<T>>(sources.size)
    val racers = ArrayList<Job>(sources.size)
    var failed = 0
    var failure: Throwable? = null
    while (failed < sources.size) {
        val waiting = racers.size + 1 < sources.size
        sources.getOrNull(racers.size)?.let { source ->
            racers += launch { results.send(runCatchingCancellable { source() }) }
        }
        val result = select<Result<T>?> {
            results.onReceive { it }
            if (waiting) onTimeout(headStartMs) { null }
        } ?: continue
        if (result.isSuccess) {
            racers.forEach { it.cancel() }
            return@coroutineScope result.getOrThrow()
        }
        failure = result.exceptionOrNull()
        failed++
    }
    throw failure ?: IllegalArgumentException("No sources to race")
}
