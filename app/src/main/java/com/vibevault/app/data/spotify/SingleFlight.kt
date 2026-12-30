package com.vibevault.app.data.spotify

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import java.util.concurrent.ConcurrentHashMap

/**
 * Concurrent callers of the same key share one run of the block. It runs in [scope] (use a
 * supervisor), so a caller that is cancelled does not take the answer away from the others.
 */
class SingleFlight<K : Any, V>(private val scope: CoroutineScope) {
    private val running = ConcurrentHashMap<K, Deferred<V>>()

    suspend fun run(key: K, block: suspend () -> V): V {
        val mine = scope.async(start = CoroutineStart.LAZY) { block() }
        val shared = running.putIfAbsent(key, mine) ?: mine.also {
            it.invokeOnCompletion { running.remove(key, mine) }
            it.start()
        }
        if (shared !== mine) mine.cancel()
        return shared.await()
    }
}
