package com.adshield.pro.core

import com.adshield.pro.core.intel.CnameAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for CNAME cloaking analysis.
 *
 * Defect pinned: `leavesSite` was `crossingIndex > 0`, which asks whether the chain crossed a
 * site boundary ANYWHERE rather than where it ENDS. A chain that leaves and comes back
 * (www.example.com -> tracker.net -> example.com) reported `leavesSite = true`, and the resolver
 * increments its cloaking counter and the UI card on that flag - so the app counted a third-party
 * departure that the evidence does not support. Fabricated counts are exactly what the evidence
 * standard forbids.
 *
 * Also pins vendor attribution boundaries: "notdoubleclick.net" must not resolve to Google, the
 * same label-boundary class of bug found in the anomaly detector.
 */
class CnameAnalyzerTest {

    private fun analyze(query: String, chain: List<String>) =
        CnameAnalyzer.analyze(CnameAnalyzer.ChainObservation(query, 1_000L, chain))

    @Test
    fun aChainThatReturnsToTheSiteHasNotLeftIt() {
        val a = analyze("www.example.com", listOf("tracker.net", "example.com"))
        assertTrue("the crossing is still observed and evidenced", a != null && a.crossingIndex > 0)
        assertFalse(
            "the chain ends back on the site, so it has not left it",
            a!!.leavesSite
        )
        assertEquals("example.com", a.finalHost)
    }

    @Test
    fun aChainThatEndsElsewhereHasLeftTheSite() {
        val a = analyze("metrics.example.com", listOf("vendor.tracker.net"))
        assertTrue(a!!.leavesSite)
        assertEquals("vendor.tracker.net", a.finalHost)
    }

    @Test
    fun aSameSiteChainDoesNotLeave() {
        val a = analyze("example.com", listOf("cdn.example.com"))
        assertFalse(a!!.leavesSite)
        assertEquals(-1, a.crossingIndex)
    }

    @Test
    fun cloakingEvidenceIsProducedForAFirstPartyNameCrossingOut() {
        val a = analyze("metrics.example.com", listOf("vendor.tracker.net"))!!
        val summaries = a.evidence.map { it.summary }
        assertTrue("must report the crossing", summaries.contains("CNAME crosses to third party"))
        assertTrue("must report cloaking specifically", summaries.contains("CNAME cloaking pattern"))
    }

    @Test
    fun aSiteApexPointingAtItsOwnCdnIsNotCloaking() {
        val a = analyze("example.com", listOf("cdn.example.com"))!!
        assertTrue("no crossing, no evidence", a.evidence.isEmpty())
    }

    @Test
    fun vendorAttributionRespectsALabelBoundary() {
        assertEquals("Google Marketing Platform", CnameAnalyzer.vendorFor("stats.g.doubleclick.net"))
        assertNull(
            "notdoubleclick.net is not Google",
            CnameAnalyzer.vendorFor("notdoubleclick.net")
        )
        assertNull(
            "doubleclick.net.evil.tld is not Google",
            CnameAnalyzer.vendorFor("doubleclick.net.evil.tld")
        )
        assertEquals("Google Analytics", CnameAnalyzer.vendorFor("collect.analytics.google.com"))
        assertEquals("Adobe Analytics", CnameAnalyzer.vendorFor("omtrdc.net"))
    }

    @Test
    fun theLongestMatchingVendorSuffixWins() {
        // Both "google-analytics.com" and "analytics.google.com" exist in the table; the deeper
        // and more specific suffix must win so attribution names the actual product.
        assertEquals(
            "Google Analytics",
            CnameAnalyzer.vendorFor("www.google-analytics.com")
        )
    }

    @Test
    fun aLongChainIsReportedAsNeutralComplexityNotAsAFinding() {
        val a = analyze("a.example.com", listOf("b.example.com", "c.example.com", "d.example.com"))!!
        val longChain = a.evidence.firstOrNull { it.summary == "Long CNAME chain" }
        assertTrue("3+ hops must be reported", longChain != null)
        assertEquals(
            "chain length alone is an observation, not a claim against the site",
            com.adshield.pro.core.evidence.EvidencePolarity.NEUTRAL,
            longChain!!.polarity
        )
    }

    @Test
    fun anEmptyChainHasNoAnalysis() {
        assertNull(CnameAnalyzer.analyze(CnameAnalyzer.ChainObservation("example.com", 0L, emptyList())))
    }

    @Test
    fun caseAndTrailingDotsAreNormalisedThroughout() {
        val a = analyze("WWW.Example.COM.", listOf("Vendor.Tracker.NET."))!!
        assertEquals("www.example.com", a.queriedHost)
        assertEquals("example.com", a.siteDomain)
        assertTrue(a.leavesSite)
    }

    @Test
    fun relationshipsFormTheNexusEdgeSet() {
        val a = analyze("metrics.example.com", listOf("vendor.tracker.net"))!!
        assertTrue("each hop becomes an edge", a.relationships.isNotEmpty())
        assertTrue(
            "the crossing edge is labelled as cloaking to a third party",
            a.relationships.any { it.kind == CnameAnalyzer.RelationshipKind.CLOCKED_THIRD_PARTY }
        )
        assertTrue("every edge carries the evidence id", a.relationships.all { it.evidenceId.isNotEmpty() })
    }
}
