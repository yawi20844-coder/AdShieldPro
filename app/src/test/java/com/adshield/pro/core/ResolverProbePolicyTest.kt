package com.adshield.pro.core

import com.adshield.pro.core.dns.ResolverProbePolicy
import com.adshield.pro.core.dns.ResolverProbePolicy.Attempt
import com.adshield.pro.core.dns.ResolverProbePolicy.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R4-04 - "protected" is a claim the probe has to earn. */
class ResolverProbePolicyTest {

    @Test
    fun noProbeYetDoesNotClaimProtection() {
        val verdict = ResolverProbePolicy.evaluate(emptyList())
        assertEquals(State.UNDECIDED, verdict.state)
        assertFalse(verdict.claimedProtected)
    }

    @Test
    fun fastAnswerIsReady() {
        val verdict = ResolverProbePolicy.evaluate(listOf(Attempt("DoH", success = true, latencyMs = 120)))
        assertEquals(State.READY, verdict.state)
        assertTrue(verdict.claimedProtected)
        assertTrue(verdict.detail.contains("120 ms"))
    }

    @Test
    fun slowAnswerIsDegradedButHonest() {
        val verdict = ResolverProbePolicy.evaluate(listOf(Attempt("DoH", true, 4_000)))
        assertEquals(State.DEGRADED, verdict.state)
        assertTrue(verdict.claimedProtected)
        assertEquals(60, verdict.retryInSeconds)
    }

    @Test
    fun allFailuresDoNotClaimProtection() {
        val verdict = ResolverProbePolicy.evaluate(
            listOf(
                Attempt("DoH", false, 0, "UnknownHostException"),
                Attempt("DoT", false, 0, "SocketTimeoutException"),
            ),
        )
        assertEquals(State.FAILED, verdict.state)
        assertFalse(verdict.claimedProtected)
        assertTrue(verdict.detail.contains("DoH, DoT"))
        assertTrue(verdict.detail.contains("SocketTimeoutException"))
        assertEquals(15, verdict.retryInSeconds)
    }

    @Test
    fun firstSuccessWinsEvenAfterFailures() {
        val verdict = ResolverProbePolicy.evaluate(
            listOf(Attempt("DoH", false, 0, "timeout"), Attempt("DoT", true, 200)),
        )
        assertEquals(State.READY, verdict.state)
        assertTrue(verdict.detail.contains("DoT"))
    }
}
