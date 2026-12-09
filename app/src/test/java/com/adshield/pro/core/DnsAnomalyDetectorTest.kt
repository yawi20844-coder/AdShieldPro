package com.adshield.pro.core

import com.adshield.pro.core.intel.DnsAnomalyDetector
import com.adshield.pro.core.intel.DnsAnomalyDetector.DnsEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the DNS anomaly detectors.
 *
 * Defect pinned (found by feeding a perfect beacon to a lookalike CDN name):
 *
 * `isInfrastructure` matched CDN suffixes with a bare `endsWith`, so an attacker-chosen
 * registrable name that merely ENDS with a CDN's name was treated as that CDN and skipped
 * by every detector. Measured on the old code: a flawless 60-second beacon to
 * "evilcloudfront.net" produced ZERO reports, and the same for "notcloudflare.com". The
 * suppression is attacker-controlled: register a lookalike and the analyzer goes quiet.
 *
 * Second defect: the D2 tunnelling "reasons" list was assembled from signals that were
 * computed unconditionally, so a report that fired for rate alone could still print
 * "high-entropy subdomains" as if the data supported it.
 */
class DnsAnomalyDetectorTest {

    private fun beacon(host: String, count: Int = 10, everyMs: Long = 60_000): List<DnsEvent> =
        (0 until count).map { DnsEvent(it * everyMs, host) }

    private fun detectors(events: List<DnsEvent>) =
        DnsAnomalyDetector.analyze(events, 10_000_000L).map { it.detector }.toSet()

    @Test
    fun aLookalikeOfACdnIsNotExemptFromAnalysis() {
        // These names are attacker-registrable and end with a CDN's name. They are NOT the CDN.
        assertTrue(
            "evilcloudfront.net is not cloudfront.net",
            "D1-REGULAR-INTERVAL" in detectors(beacon("evilcloudfront.net"))
        )
        assertTrue(
            "notcloudflare.com is not cloudflare.com",
            "D1-REGULAR-INTERVAL" in detectors(beacon("notcloudflare.com"))
        )
    }

    @Test
    fun realCdnSubdomainsAreStillExempt() {
        // The exemption exists for a reason: video streams and asset CDNs are high volume and
        // perfectly periodic. Removing it would flag every site in the world.
        assertFalse(
            "a true CloudFront subdomain is infrastructure",
            "D1-REGULAR-INTERVAL" in detectors(beacon("d1.cloudfront.net"))
        )
        assertFalse(
            "the CDN's own apex is infrastructure",
            "D1-REGULAR-INTERVAL" in detectors(beacon("cloudflare.com"))
        )
    }

    @Test
    fun theLabelBoundaryRespectsCaseAndTrailingDot() {
        assertFalse(
            "case and trailing dot must not defeat the exemption",
            "D1-REGULAR-INTERVAL" in detectors(beacon("CDN.CloudFront.NET."))
        )
    }

    @Test
    fun jitterSuppressesBeaconing() {
        // Same host, deliberately irregular 84s/36s intervals (40% jitter). Using a different
        // host per event would test nothing because D1 measures intervals within each host.
        val jittered = (0 until 10).map { DnsEvent(it * 60_000L + if (it % 2 == 0) 0L else 24_000L, "rand.example.net") }
        assertFalse(
            "random intervals must not be called beaconing",
            "D1-REGULAR-INTERVAL" in detectors(jittered)
        )
    }

    @Test
    fun aBeaconingReportIsALeadNotAVerdict() {
        val reports = DnsAnomalyDetector.analyze(beacon("c2.example.net"), 10_000L)
        val d1 = reports.first { it.detector == "D1-REGULAR-INTERVAL" }
        val text = d1.evidence.first().detail
        assertTrue("must say it is a lead, not proof", text.contains("lead"))
        assertTrue("must state weight as probabilistic", d1.evidence.first().weight in 0.0..1.0)
        assertTrue("must report the interval", d1.metrics.containsKey("meanIntervalMs"))
    }

    @Test
    fun tunnelingReasonsOnlyNameConditionsThatHold() {
        // Rate-only trigger: 30 queries inside a sub-minute window, ordinary name, no TXT.
        val events = (0 until 30).map { DnsEvent(it * 100L, "www.example.com") }
        val d2 = DnsAnomalyDetector.analyze(events, 10_000L).firstOrNull { it.detector.startsWith("D2") }
        assertNotNull("rate alone must trigger the D2 report", d2)
        val detail = d2!!.evidence.first().detail
        assertFalse("must not claim high-entropy subdomains that were never observed: $detail",
            detail.contains("high-entropy"))
        assertFalse("must not claim TXT queries that were never observed: $detail",
            detail.contains("TXT/NULL/CNAME"))
    }

    @Test
    fun longLabelsAloneTriggerTunnelingIndicators() {
        val events = (0 until 3).map { DnsEvent(it * 1000L, "a".repeat(45) + ".example.com") }
        assertTrue("three 45-character labels", "D2-TUNNELING-INDICATORS" in detectors(events))
    }

    @Test
    fun nxdomainBurstRequiresASubstantialSample() {
        val small = (0 until 5).map { DnsEvent(it * 1000L, "a$it.dga.example", rcode = 3) }
        assertFalse("5 queries is not a burst", "D3-NXDOMAIN-BURST" in detectors(small))
        val big = (0 until 20).map { DnsEvent(it * 1000L, "a$it.dga.example", rcode = 3) }
        assertTrue("20 NXDOMAINs under one site", "D3-NXDOMAIN-BURST" in detectors(big))
    }

    @Test
    fun rebindingNeedsAPrivateAnswerOnAValidPublicName() {
        val ev = listOf(DnsEvent(0L, "evil.example.com", answerAddresses = listOf("10.0.0.1")))
        assertTrue("public name -> private address", "D5-DNS-REBINDING" in detectors(ev))
        val public = listOf(DnsEvent(0L, "ok.example.com", answerAddresses = listOf("93.184.216.34")))
        assertFalse("a public address is not rebinding", "D5-DNS-REBINDING" in detectors(public))
    }

    @Test
    fun emptyInputProducesNoReports() {
        assertTrue(DnsAnomalyDetector.analyze(emptyList(), 0L).isEmpty())
    }

    @Test
    fun volumeSpikeNeedsABaselineAndRequiresRobustStats() {
        // No baseline: cannot call anything a spike.
        assertEquals(null, DnsAnomalyDetector.detectVolumeSpike("example.com", 100, 0.0, 0L))
        // Too few events: noise.
        assertEquals(null, DnsAnomalyDetector.detectVolumeSpike("example.com", 5, 1.0, 0L))
        // 4x baseline is the documented threshold.
        val spike = DnsAnomalyDetector.detectVolumeSpike("example.com", 40, 10.0, 0L)
        assertTrue("40 vs 10 is a 4x spike", spike != null)
        assertEquals(null, DnsAnomalyDetector.detectVolumeSpike("example.com", 30, 10.0, 0L))
    }

    @Test
    fun entropyIsMeasuredInBitsPerCharacter() {
        assertEquals(0.0, DnsAnomalyDetector.shannonEntropy(""), 1e-9)
        assertEquals(0.0, DnsAnomalyDetector.shannonEntropy("aaaa"), 1e-9)
        assertEquals(1.0, DnsAnomalyDetector.shannonEntropy("ab"), 1e-9)
        assertEquals(2.0, DnsAnomalyDetector.shannonEntropy("abcd"), 1e-9)
        assertTrue("random-looking base36 exceeds the 3.4-bit threshold",
            DnsAnomalyDetector.shannonEntropy("a8f3k2m9q1z7x4c6") > 3.4)
    }
}
