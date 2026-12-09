package com.adshield.pro.core

import com.adshield.pro.core.dns.CaptivePortalDetector
import com.adshield.pro.core.dns.CaptivePortalDetector.ProbeResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-07 / EV-020 - telling a hotel Wi-Fi portal apart from our own blocked probe. */
class CaptivePortalDetectorTest {

    private val now = 1_800_000_000_000L
    private val minute = 60_000L

    @Test
    fun healthyProbesReportNothing() {
        val result = CaptivePortalDetector.assess(
            listOf(
                ProbeResult("connectivitycheck.gstatic.com", 0, false, now - minute),
                ProbeResult("captive.apple.com", 0, false, now - minute),
            ),
            now,
        )
        assertFalse(result.captivePortalLikely)
        assertFalse(result.selfInflicted)
        assertEquals("none", result.action)
    }

    @Test
    fun twoFailingProbesSuggestAPortal() {
        val result = CaptivePortalDetector.assess(
            listOf(
                ProbeResult("connectivitycheck.gstatic.com", 3, false, now - minute),
                ProbeResult("www.msftconnecttest.com", 2, false, now - 2 * minute),
            ),
            now,
        )
        assertTrue(result.captivePortalLikely)
        assertEquals("pause_briefly", result.action)
        assertTrue(result.explanation.contains("sign-in portal"))
        assertEquals(2, result.probeHosts.size)
    }

    @Test
    fun ourOwnBlockingIsNamedAsSelfInflicted() {
        val result = CaptivePortalDetector.assess(
            listOf(
                ProbeResult("connectivitycheck.gstatic.com", 3, blockedByFilter = true, epochMs = now - minute),
                ProbeResult("connectivitycheck.android.com", 3, blockedByFilter = true, epochMs = now - minute),
            ),
            now,
        )
        assertTrue(result.selfInflicted)
        assertFalse(result.captivePortalLikely)
        assertEquals("allow_probe_hosts", result.action)
        assertEquals("high", result.confidence)
    }

    @Test
    fun singleProbeFailureIsNotEnough() {
        val result = CaptivePortalDetector.assess(
            listOf(ProbeResult("captive.apple.com", 3, false, now - minute)),
            now,
        )
        assertEquals("none", result.action)
    }

    @Test
    fun staleProbeFailuresAreIgnored() {
        val old = now - 30 * minute
        val result = CaptivePortalDetector.assess(
            listOf(
                ProbeResult("captive.apple.com", 3, false, old),
                ProbeResult("connectivitycheck.gstatic.com", 3, false, old),
            ),
            now,
        )
        assertEquals("none", result.action)
    }

    @Test
    fun nonProbeHostsDoNotCount() {
        val result = CaptivePortalDetector.assess(
            listOf(
                ProbeResult("ads.example.com", 3, false, now),
                ProbeResult("tracker.example.net", 3, false, now),
            ),
            now,
        )
        assertEquals("none", result.action)
    }

    @Test
    fun probeMatchingIsCaseAndDotInsensitive() {
        assertTrue(CaptivePortalDetector.isProbe("ConnectivityCheck.GStatic.com."))
        assertFalse(CaptivePortalDetector.isProbe("example.com"))
    }
}
