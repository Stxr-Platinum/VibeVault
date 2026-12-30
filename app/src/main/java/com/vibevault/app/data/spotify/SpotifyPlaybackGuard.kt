package com.vibevault.app.data.spotify

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps commands to the web player and its answers from tripping over each other. [clock] is
 * monotonic milliseconds.
 */
class SpotifyPlaybackGuard(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val commands = Mutex()
    private var lastPlayId: String? = null
    private var lastPlayAt = 0L
    @Volatile private var lastCommandAt = Long.MIN_VALUE / 2
    private var lastEvent: Any? = null
    private var lastEventAt = 0L

    /** Runs [block] alone: a second command waits for the first one's answer. */
    suspend fun <T> command(block: suspend () -> T): T {
        lastCommandAt = clock()
        return commands.withLock { block() }
    }

    /** False for a repeat of the same track within [PLAY_DEBOUNCE_MS] (a double tap). Another track always plays. */
    @Synchronized fun allowPlay(trackId: String): Boolean {
        val now = clock()
        if (trackId == lastPlayId && now - lastPlayAt < PLAY_DEBOUNCE_MS) return false
        lastPlayId = trackId
        lastPlayAt = now
        return true
    }

    /** False just after a command from this app: the page then still reports what was before it. */
    fun acceptsRemoteChange(): Boolean = clock() - lastCommandAt >= REMOTE_OVERRIDE_MS

    /** True when [event] is the one just seen, within [CALLBACK_DEDUP_MS]. */
    @Synchronized fun isDuplicate(event: Any): Boolean {
        val now = clock()
        val duplicate = event == lastEvent && now - lastEventAt < CALLBACK_DEDUP_MS
        if (!duplicate) { lastEvent = event; lastEventAt = now }
        return duplicate
    }

    companion object {
        const val PLAY_DEBOUNCE_MS = 400L
        const val REMOTE_OVERRIDE_MS = 2_500L
        const val CALLBACK_DEDUP_MS = 250L
    }
}
