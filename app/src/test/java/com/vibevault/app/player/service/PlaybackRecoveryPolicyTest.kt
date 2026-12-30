package com.vibevault.app.player.service

import com.vibevault.app.player.service.RecoveryStep.GIVE_UP
import com.vibevault.app.player.service.RecoveryStep.ORIGINAL_YOUTUBE
import com.vibevault.app.player.service.RecoveryStep.RETRY
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackRecoveryPolicyTest {

    private val policy = PlaybackRecoveryPolicy()

    @Test
    fun repeatedFailuresEndAfterOriginalYouTube() {
        val steps = List(4) { policy.nextStep("a", positionMs = 5_000L) }
        assertEquals(listOf(RETRY, RETRY, ORIGINAL_YOUTUBE, GIVE_UP), steps)
        assertEquals(RETRY, policy.nextStep("a", positionMs = 5_000L))
    }

    @Test
    fun anotherTrackOrRealProgressStartsAfresh() {
        repeat(3) { policy.nextStep("a", positionMs = 0L) }
        assertEquals(RETRY, policy.nextStep("b", positionMs = 0L))

        repeat(2) { policy.nextStep("b", positionMs = 0L) }
        assertEquals(RETRY, policy.nextStep("b", positionMs = 60_000L))
    }
}
