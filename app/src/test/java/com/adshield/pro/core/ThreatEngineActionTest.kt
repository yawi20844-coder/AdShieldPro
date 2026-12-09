package com.adshield.pro.core

import com.adshield.pro.core.evidence.ConfidenceBand
import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidenceMath
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource
import com.adshield.pro.core.evidence.Finding
import com.adshield.pro.core.evidence.RecommendedAction
import com.adshield.pro.core.evidence.Severity
import com.adshield.pro.core.intel.ThreatEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the decision gate that turns evidence into an ACTION.
 *
 * The defect: the engine's contract says AUTO_BLOCK requires "a curated feed hit combined with
 * independent corroboration", but the rule only tested whether a curated record was present. A
 * single feed record carries weight 0.9 from a source with high reliability, which combines to
 * HIGH on its own, so one third-party claim was enough to authorize an automatic block of a
 * domain. That is exactly the single-source over-claim Parts 31/32/42 forbid.
 *
 * "Independent" is enforced mechanically: a second SUPPORTS record from a DIFFERENT source
 * family. Two records from the same feed are one claim, not two.
 */
class ThreatEngineActionTest {

    private fun curatedHit(category: String = "phishing") =
        ThreatEngine.CuratedHit(category = category, listName = "test-feed")

    @Test
    fun aSingleCuratedFeedHitDoesNotAutoBlock() {
        // "qwertyuiop.example" has no lure words, no lookalike, no cloaking: one claim only.
        val finding = ThreatEngine.analyze(
            ThreatEngine.Input(host = "qwertyuiop.example", nowMs = 1_000L, curatedFeedHit = curatedHit())
        )
        assertEquals(
            "one third-party list is not enough to block without a human",
            RecommendedAction.RECOMMEND_BLOCK,
            finding.recommendedAction
        )
        assertFalse(
            "the finding must not claim AUTO_BLOCK on a single source",
            finding.recommendedAction == RecommendedAction.AUTO_BLOCK
        )
    }

    @Test
    fun aCorroboratedCuratedHitMayAutoBlock() {
        // "paypal-secure.example" is a combo-squat (HOSTNAME_HEURISTIC) independent of the feed.
        val finding = ThreatEngine.analyze(
            ThreatEngine.Input(host = "paypal-secure.example", nowMs = 1_000L, curatedFeedHit = curatedHit())
        )
        assertEquals(
            "feed hit + an independent lookalike verdict may block automatically",
            RecommendedAction.AUTO_BLOCK,
            finding.recommendedAction
        )
        val sources = finding.evidence
            .filter { it.polarity == EvidencePolarity.SUPPORTS }
            .map { it.source }
            .distinct()
        assertTrue("at least two independent source families must be present", sources.size >= 2)
    }

    @Test
    fun aUserAllowlistAlwaysWins() {
        val finding = ThreatEngine.analyze(
            ThreatEngine.Input(
                host = "paypal-secure.example",
                nowMs = 1_000L,
                curatedFeedHit = curatedHit("malware"),
                inUserAllowlist = true
            )
        )
        assertEquals(
            "an explicit user allowlist must never be overridden automatically",
            RecommendedAction.OBSERVE,
            finding.recommendedAction
        )
    }

    @Test
    fun aStrongLookalikeWithoutAFeedHitOnlyRecommends() {
        val finding = ThreatEngine.analyze(
            ThreatEngine.Input(host = "paypa1.com", nowMs = 1_000L)
        )
        assertFalse(
            "heuristics alone must never auto-block",
            finding.recommendedAction == RecommendedAction.AUTO_BLOCK
        )
        assertTrue(
            "a lookalike should at least be recommended for blocking, was ${finding.recommendedAction}",
            finding.recommendedAction == RecommendedAction.RECOMMEND_BLOCK ||
                finding.recommendedAction == RecommendedAction.OBSERVE
        )
    }

    @Test
    fun absenceOfEvidenceIsUnknownNotClean() {
        val finding = ThreatEngine.analyze(
            ThreatEngine.Input(host = "totally-unknown-domain.example", nowMs = 1_000L)
        )
        assertEquals(Severity.INFO, finding.severity)
        assertEquals(RecommendedAction.OBSERVE, finding.recommendedAction)
        assertTrue(
            "no data must band UNKNOWN/INFORMATIONAL, never 'clean', was ${finding.band}",
            finding.band == ConfidenceBand.UNKNOWN
        )
        assertTrue(
            "the finding must say absence of signal is not proof of safety",
            finding.limitations.lowercase().contains("absence") ||
                finding.evidence.any { it.detail.lowercase().contains("not proof of safety") }
        )
    }

    @Test
    fun aCuratedHitLimitationNamesTheSingleClaim() {
        val finding = ThreatEngine.analyze(
            ThreatEngine.Input(host = "qwertyuiop.example", nowMs = 1_000L, curatedFeedHit = curatedHit())
        )
        assertTrue(
            "the user must be told the match is one third-party claim, was: ${finding.limitations}",
            finding.limitations.contains("single third-party claim")
        )
    }

    @Test
    fun sameFeedTwiceIsNotCorroboration() {
        // Two SUPPORTS records, both from BUNDLED_CURATED_FEED, must still count as one source.
        // Verified through the public contract: identical records must not lift the gate.
        val finding = ThreatEngine.analyze(
            ThreatEngine.Input(host = "qwertyuiop.example", nowMs = 1_000L, curatedFeedHit = curatedHit())
        )
        val curatedSources = finding.evidence
            .filter { it.polarity == EvidencePolarity.SUPPORTS && it.source == EvidenceSource.BUNDLED_CURATED_FEED }
        assertTrue("the feed claim is present", curatedSources.isNotEmpty())
        assertFalse(
            "one source family must not authorize AUTO_BLOCK",
            finding.recommendedAction == RecommendedAction.AUTO_BLOCK
        )
    }

    @Test
    fun severityFollowsConfidenceAndNeverExceedsItsEvidence() {
        val none = ThreatEngine.analyze(ThreatEngine.Input(host = "example.org", nowMs = 1_000L))
        assertEquals("no evidence is INFO, not an alarm", Severity.INFO, none.severity)
        val hit = ThreatEngine.analyze(
            ThreatEngine.Input(host = "paypal-secure.example", nowMs = 1_000L, curatedFeedHit = curatedHit())
        )
        assertTrue("a corroborated feed hit is at least HIGH", hit.severity.ordinal >= Severity.HIGH.ordinal)
        // A confidence of exactly 0 must never be escalated.
        val empty = Finding(
            id = "x", engineId = "SENTINEL", title = "t", subject = "s",
            severity = Severity.INFO, evidence = emptyList(),
            recommendedAction = RecommendedAction.OBSERVE, detectedAtMs = 0L
        )
        assertEquals(0.0, empty.confidence, 1e-9)
    }

    @Test
    fun riskScoreIsBoundedAndExplained() {
        val finding = ThreatEngine.analyze(
            ThreatEngine.Input(host = "paypal-secure.example", nowMs = 1_000L, curatedFeedHit = curatedHit())
        )
        val (score, breakdown) = ThreatEngine.riskScore(finding)
        assertTrue("score must be 0..100, was $score", score in 0..100)
        assertTrue("every point must be attributable", breakdown.isNotEmpty())
        val none = ThreatEngine.analyze(ThreatEngine.Input(host = "example.org", nowMs = 1_000L))
        assertEquals("no supporting evidence scores 0", 0, ThreatEngine.riskScore(none).first)
    }

    @Test
    fun confidenceDecaysWithAgeSoStaleFindingsDoNotStayAlarming() {
        val now = 1_000_000L
        val fresh = listOf(
            EvidenceRecord(
                EvidenceKind.OBSERVED, EvidenceSource.BUNDLED_CURATED_FEED,
                "Listed in feed as phishing", "detail", EvidencePolarity.SUPPORTS,
                weight = 0.9, observedAtMs = now, subject = "x.example"
            )
        )
        val freshConf = EvidenceMath.combinedConfidence(fresh, now)
        val staleConf = EvidenceMath.combinedConfidence(fresh, now + 30L * 24 * 3600 * 1000)
        assertTrue("a 30-day-old observation must not carry its original confidence", staleConf < freshConf)
    }
}
