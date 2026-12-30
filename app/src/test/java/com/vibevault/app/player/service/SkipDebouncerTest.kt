package com.vibevault.app.player.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipDebouncerTest {

    private var now = 10_000L
    private val debouncer = SkipDebouncer(windowMs = 350L) { now }

    @Test
    fun duplicateWithinWindowIsDroppedAndDoesNotExtendIt() {
        assertTrue(debouncer.tryAccept(forward = true))
        now += 200L
        assertFalse(debouncer.tryAccept(forward = true))
        now += 150L
        assertTrue(debouncer.tryAccept(forward = true))
    }

    @Test
    fun oppositeDirectionIsAlwaysAccepted() {
        assertTrue(debouncer.tryAccept(forward = true))
        assertTrue(debouncer.tryAccept(forward = false))
        assertFalse(debouncer.tryAccept(forward = false))
        assertTrue(debouncer.tryAccept(forward = true))
    }
}
