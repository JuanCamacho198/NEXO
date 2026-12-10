package com.nexo.data.remote.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchUpDebouncerTest {
    private var now = 1_000_000L
    private val debouncer = CatchUpDebouncer(minIntervalMs = 30_000L, clock = { now })

    @Test fun tryAcquire_firstTrigger_runs() {
        assertTrue(debouncer.tryAcquire())
    }

    @Test fun tryAcquire_secondTriggerWithin30s_isSuppressed() {
        debouncer.tryAcquire()
        now += 29_999L
        assertFalse(debouncer.tryAcquire())
    }

    @Test fun tryAcquire_after30s_runsAgain() {
        debouncer.tryAcquire()
        now += 30_000L
        assertTrue(debouncer.tryAcquire())
    }

    @Test fun tryAcquire_suppressedTriggerDoesNotExtendTheWindow() {
        debouncer.tryAcquire()
        now += 20_000L
        debouncer.tryAcquire()
        now += 10_000L
        assertTrue(debouncer.tryAcquire())
    }
}
