package com.vibevault.app.player.service

import android.os.SystemClock

/** Drops a repeated skip in the same direction within [windowMs]; one press can arrive through several routes. */
internal class SkipDebouncer(
    private val windowMs: Long = 350L,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private var lastForward: Boolean? = null
    private var lastAcceptedAt = 0L

    fun tryAccept(forward: Boolean): Boolean {
        val now = clock()
        if (forward == lastForward && now - lastAcceptedAt < windowMs) return false
        lastForward = forward
        lastAcceptedAt = now
        return true
    }
}
