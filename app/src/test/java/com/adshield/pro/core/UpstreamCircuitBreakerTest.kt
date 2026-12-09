package com.adshield.pro.core

import com.adshield.pro.core.dns.UpstreamCircuitBreaker
import com.adshield.pro.core.dns.UpstreamCircuitBreaker.State
import com.adshield.pro.core.dns.UpstreamCircuitBreaker.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R04-F03. The invariant that matters most is stated in the class: the breaker
 * may stop calling an upstream, but it can never choose a different (possibly plaintext) protocol.
 */
class UpstreamCircuitBreakerTest {

    private fun breaker(threshold: Int = 2, coolDownMs: Long = 1_000L) =
        UpstreamCircuitBreaker(threshold, coolDownMs, 8)

    @Test
    fun aHealthyUpstreamIsAlwaysAllowed() {
        val b = breaker()
        repeat(5) {
            assertEquals(Verdict.ALLOW, b.permit("doh:primary", 0L).verdict)
            b.recordSuccess("doh:primary")
        }
        assertEquals(State.CLOSED, b.state("doh:primary", 0L))
    }

    @Test
    fun repeatedFailuresOpenTheBreaker() {
        val b = breaker(threshold = 2)
        assertEquals(Verdict.ALLOW, b.permit("doh:primary", 0L).verdict)
        b.recordFailure("doh:primary", 10L)
        assertEquals(
            "one failure is not enough evidence",
            Verdict.ALLOW,
            b.permit("doh:primary", 20L).verdict
        )
        b.recordFailure("doh:primary", 30L)
        val decision = b.permit("doh:primary", 40L)
        assertEquals(Verdict.SHORT_CIRCUIT, decision.verdict)
        assertEquals(State.OPEN, decision.state)
        assertTrue("the reason must say how long the cool-down lasts", decision.reason.contains("cooling down"))
    }

    @Test
    fun anOpenBreakerHalfOpensOnlyAfterTheCoolDown() {
        val b = breaker(threshold = 1, coolDownMs = 1_000L)
        b.recordFailure("dot:primary", 0L)
        assertEquals(State.OPEN, b.state("dot:primary", 999L))
        assertEquals(State.HALF_OPEN, b.state("dot:primary", 1_000L))
        assertEquals(
            "the first caller after the cool-down owns the probe",
            Verdict.PROBE,
            b.permit("dot:primary", 1_000L).verdict
        )
    }

    @Test
    fun onlyOneProbeIsOutstandingAtATime() {
        val b = breaker(threshold = 1, coolDownMs = 100L)
        b.recordFailure("doh:primary", 0L)
        assertEquals(Verdict.PROBE, b.permit("doh:primary", 200L).verdict)
        val second = b.permit("doh:primary", 201L)
        assertEquals(
            "parallel probes would defeat the purpose: one slow call at a time",
            Verdict.SHORT_CIRCUIT,
            second.verdict
        )
        assertTrue(second.reason.contains("probe is already in flight"))
    }

    @Test
    fun aSuccessfulProbeClosesTheBreaker() {
        val b = breaker(threshold = 1, coolDownMs = 100L)
        b.recordFailure("doh:primary", 0L)
        assertEquals(Verdict.PROBE, b.permit("doh:primary", 200L).verdict)
        val decision = b.recordSuccess("doh:primary")
        assertEquals(State.CLOSED, decision.state)
        assertTrue(decision.reason.contains("recovered"))
        assertEquals(Verdict.ALLOW, b.permit("doh:primary", 300L).verdict)
        assertEquals(0, b.consecutiveFailures("doh:primary"))
    }

    @Test
    fun aFailedProbeReopensForAnotherFullCoolDown() {
        val b = breaker(threshold = 5, coolDownMs = 1_000L)
        b.recordFailure("doh:primary", 0L)          // 1/5
        b.recordFailure("doh:primary", 1L)          // 2/5
        // Force open with threshold 2 by exact counting:
        val b2 = breaker(threshold = 2, coolDownMs = 1_000L)
        b2.recordFailure("x", 0L)
        b2.recordFailure("x", 1L)
        assertEquals(State.OPEN, b2.state("x", 2L))
        assertEquals(Verdict.PROBE, b2.permit("x", 1_001L).verdict)
        b2.recordFailure("x", 1_002L)
        assertEquals("a failed probe re-opens immediately", State.OPEN, b2.state("x", 1_003L))
        assertEquals(
            "and the cool-down restarts from the probe failure",
            Verdict.SHORT_CIRCUIT,
            b2.permit("x", 2_001L).verdict
        )
        assertEquals(Verdict.PROBE, b2.permit("x", 2_002L).verdict)
        assertTrue(b.permit("doh:primary", 2L).verdict != Verdict.PROBE)
    }

    @Test
    fun oneBrokenUpstreamDoesNotBlockAHealthyOne() {
        val b = breaker(threshold = 1, coolDownMs = 10_000L)
        b.recordFailure("doh:primary", 0L)
        assertEquals(Verdict.SHORT_CIRCUIT, b.permit("doh:primary", 1L).verdict)
        assertEquals(
            "failover to a second configured provider must stay possible",
            Verdict.ALLOW,
            b.permit("doh:secondary", 1L).verdict
        )
        assertEquals(State.CLOSED, b.state("doh:secondary", 1L))
    }

    @Test
    fun theBreakerCannotSelectAProtocolOrResolver() {
        // Structural guarantee: the only outputs are ALLOW / SHORT_CIRCUIT / PROBE. There is no
        // method that returns a fallback upstream, so a plaintext fallback cannot be wired in by
        // accident. This test documents that contract.
        val methods = UpstreamCircuitBreaker::class.java.declaredMethods.map { it.name }
        assertFalse("no fallback-selecting API may exist", methods.any { it.contains("fallback", ignoreCase = true) })
        assertFalse("no protocol-selecting API may exist", methods.any { it.contains("protocol", ignoreCase = true) })
        assertEquals(3, Verdict.entries.size)
    }

    @Test
    fun aCancelledProbeCanBeReleasedWithoutBlame() {
        val b = breaker(threshold = 1, coolDownMs = 100L)
        b.recordFailure("dot:primary", 0L)
        assertEquals(Verdict.PROBE, b.permit("dot:primary", 200L).verdict)
        b.releaseProbe("dot:primary")
        assertEquals(
            "a cancelled caller must not leave the breaker stuck half-open",
            Verdict.PROBE,
            b.permit("dot:primary", 201L).verdict
        )
    }

    @Test
    fun unknownUpstreamsAreTreatedAsHealthyAndNotTrackedUntilTheyFail() {
        val b = breaker()
        assertEquals(State.CLOSED, b.state("never-seen", 0L))
        assertEquals(0, b.consecutiveFailures("never-seen"))
        assertTrue(b.snapshot(0L).isEmpty())
    }

    @Test
    fun theTrackedUpstreamMapIsBounded() {
        val b = UpstreamCircuitBreaker(failureThreshold = 1, coolDownMs = 1_000L, maxTrackedUpstreams = 2)
        repeat(20) { i -> b.recordFailure("upstream-$i", i.toLong()) }
        val size = b.snapshot(100L).size
        assertTrue("map must stay bounded, was $size", size <= 3)
    }

    @Test
    fun snapshotReportsOnlyUpstreamsWithEvidence() {
        val b = breaker(threshold = 1, coolDownMs = 5_000L)
        b.recordFailure("doh:primary", 0L)
        // A success on an upstream never seen failing must not create tracking state.
        b.recordSuccess("doh:secondary")
        val snapshot = b.snapshot(1L)
        assertEquals(State.OPEN, snapshot["doh:primary"])
        assertFalse("healthy upstreams are not tracked", snapshot.containsKey("doh:secondary"))
    }

    @Test
    fun invalidConstructionIsRejected() {
        var threw = false
        try {
            UpstreamCircuitBreaker(failureThreshold = 0)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
