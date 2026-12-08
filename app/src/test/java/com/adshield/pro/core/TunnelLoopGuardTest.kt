package com.adshield.pro.core

import com.adshield.pro.core.dns.TunnelLoopGuard
import com.adshield.pro.core.dns.TunnelLoopGuard.Action
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression tests for the VPN packet loop's failure handling.
 *
 * The bug they pin: a closed tunnel descriptor failed instantly and the old code answered with
 * `continue` while checking a shared field that had already been reassigned to the *new* tunnel.
 * The stale loop therefore ran forever at 100% CPU. Nothing may ever be able to spin.
 */
class TunnelLoopGuardTest {

    @Test
    fun closedDescriptorAlwaysBreaksTheLoop() {
        // Even on the very first failure: a closed fd cannot recover, so retrying is a busy loop.
        assertEquals(Action.BREAK, TunnelLoopGuard.afterReadError(false, 1, true))
    }

    @Test
    fun aRunOfErrorsBreaksTheLoopInsteadOfSpinningForever() {
        val limit = TunnelLoopGuard.MAX_CONSECUTIVE_READ_ERRORS
        assertEquals(Action.CONTINUE, TunnelLoopGuard.afterReadError(true, limit - 1, true))
        assertEquals(Action.BREAK, TunnelLoopGuard.afterReadError(true, limit, true))
        assertEquals(Action.BREAK, TunnelLoopGuard.afterReadError(true, limit + 99, true))
    }

    @Test
    fun aSingleTransientErrorDoesNotKillTheTunnel() {
        assertEquals(Action.CONTINUE, TunnelLoopGuard.afterReadError(true, 1, true))
    }

    @Test
    fun cancellationBeatsEverything() {
        assertEquals(Action.BREAK, TunnelLoopGuard.afterReadError(true, 0, false))
        assertEquals(Action.BREAK, TunnelLoopGuard.afterEmptyRead(false))
    }

    @Test
    fun zeroLengthReadsDoNotBreakAnActiveTunnel() {
        assertEquals(Action.CONTINUE, TunnelLoopGuard.afterEmptyRead(true))
    }
}
