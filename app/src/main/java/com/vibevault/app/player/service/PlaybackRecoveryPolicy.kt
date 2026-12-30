package com.vibevault.app.player.service

internal enum class RecoveryStep { RETRY, ORIGINAL_YOUTUBE, GIVE_UP }

/** Decides how to answer a failure or stall, with a bounded number of attempts per track. */
internal class PlaybackRecoveryPolicy {
    private var trackId: String? = null
    private var failures = 0
    private var lastPositionMs = 0L

    fun nextStep(mediaId: String, positionMs: Long): RecoveryStep {
        // A track that played on well past its last failure has recovered, so it starts afresh.
        if (mediaId != trackId || positionMs - lastPositionMs > RECOVERED_AFTER_MS) failures = 0
        trackId = mediaId
        lastPositionMs = positionMs
        failures++
        return when {
            failures <= MAX_RETRIES -> RecoveryStep.RETRY
            failures == MAX_RETRIES + 1 -> RecoveryStep.ORIGINAL_YOUTUBE
            else -> RecoveryStep.GIVE_UP.also { failures = 0 }
        }
    }

    private companion object {
        const val MAX_RETRIES = 2
        const val RECOVERED_AFTER_MS = 30_000L
    }
}
