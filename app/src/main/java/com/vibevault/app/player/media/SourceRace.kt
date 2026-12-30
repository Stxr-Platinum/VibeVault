package com.vibevault.app.player.media

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** [runCatching] for suspending work: throws if the calling coroutine was cancelled meanwhile. */
internal suspend inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    runCatching(block).also { currentCoroutineContext().ensureActive() }

/**
 * Runs all [sources] at once and returns the first success, cancelling the rest.
 * A failing source only drops out of the race; the call throws when every source has failed.
 */
internal suspend fun <T> raceFirstSuccess(vararg sources: suspend () -> T): T = coroutineScope {
    val results = Channel<Result<T>>(sources.size)
    val racers = sources.map { source ->
        launch { results.send(runCatchingCancellable { source() }) }
    }
    var failure: Throwable? = null
    repeat(sources.size) {
        val result = results.receive()
        if (result.isSuccess) {
            racers.forEach { it.cancel() }
            return@coroutineScope result.getOrThrow()
        }
        failure = result.exceptionOrNull()
    }
    throw failure ?: IllegalArgumentException("No sources to race")
}
