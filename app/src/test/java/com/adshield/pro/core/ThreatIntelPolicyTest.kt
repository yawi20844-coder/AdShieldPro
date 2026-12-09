package com.adshield.pro.core

import com.adshield.pro.core.browser.HomographDetector
import com.adshield.pro.core.intel.ConfidenceCalibration
import com.adshield.pro.core.intel.FalsePositivePolicy
import com.adshield.pro.core.intel.IndicatorProvenance
import com.adshield.pro.core.intel.IntelAssessment
import com.adshield.pro.core.intel.IntelFreshnessWindow
import com.adshield.pro.core.intel.LookalikeCluster
import com.adshield.pro.core.intel.ReputationDecay
import com.adshield.pro.core.intel.SourceReputation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R12-01 … R12-08 - intelligence that knows what it does and does not prove. */
class ThreatIntelPolicyTest {

    private val hour = 60L * 60L * 1000L
    private val day = 24L * hour

    @Test
    fun corroborationCountsDistinctSourcesOnly() {
        val entry = IndicatorProvenance.of(
            "ads.example",
            listOf(
                IndicatorProvenance.Sighting("easylist", 1 * day, 5 * day),
                IndicatorProvenance.Sighting("easylist", 2 * day, 6 * day),
                IndicatorProvenance.Sighting("peter-lowe", 3 * day, 7 * day),
            ),
        )
        assertEquals(2, entry.sourceCount)
        assertTrue(entry.corroborated)
        assertEquals(1 * day, entry.firstSeenEpochMs)
        assertEquals(7 * day, entry.lastSeenEpochMs)
        assertTrue(entry.describe().contains("corroborated"))
    }

    @Test
    fun singleSourceIsNotCorroboration() {
        val entry = IndicatorProvenance.of("x.example", listOf(IndicatorProvenance.Sighting("one", 0, 0)))
        assertFalse(entry.corroborated)
        assertTrue(entry.describe().contains("single-source"))
    }

    @Test
    fun reputationHalvesOnTheHalfLife() {
        assertEquals(0.8, ReputationDecay.decayed(0.8, 0), 0.001)
        assertEquals(0.4, ReputationDecay.decayed(0.8, (ReputationDecay.HALF_LIFE_DAYS * day).toLong()), 0.001)
        assertEquals(0.2, ReputationDecay.decayed(0.8, (2 * ReputationDecay.HALF_LIFE_DAYS * day).toLong()), 0.001)
        assertEquals("expired", ReputationDecay.band(0.05))
        assertEquals("current", ReputationDecay.band(0.9))
        assertTrue(ReputationDecay.describe(0.5, 45).contains("ageing"))
    }

    @Test
    fun calibrationRefusesToCallAHunchAFact() {
        val lead = ConfidenceCalibration.assess(ConfidenceCalibration.Evidence(behaviouralSignals = 1))
        assertEquals(ConfidenceCalibration.Band.LEAD, lead.band)
        assertFalse(lead.mayBePresentedAsFact)

        val indicative = ConfidenceCalibration.assess(ConfidenceCalibration.Evidence(concreteFailures = 1))
        assertEquals(ConfidenceCalibration.Band.INDICATIVE, indicative.band)

        val confirmed = ConfidenceCalibration.assess(
            ConfidenceCalibration.Evidence(corroboratingSources = 2, concreteFailures = 1)
        )
        assertEquals(ConfidenceCalibration.Band.CONFIRMED, confirmed.band)
        assertTrue(confirmed.mayBePresentedAsFact)

        val broken = ConfidenceCalibration.assess(
            ConfidenceCalibration.Evidence(
                corroboratingSources = 4,
                concreteFailures = 4,
                userReportedBreakage = true,
            )
        )
        assertEquals(ConfidenceCalibration.Band.OBSERVATION, broken.band)
    }

    @Test
    fun falsePositivesEscalateFromReviewToPause() {
        val now = 10 * day
        val one = FalsePositivePolicy.decide("r1", listOf(FalsePositivePolicy.Report("r1", now - hour)), now)
        assertEquals(FalsePositivePolicy.Action.FLAG_FOR_REVIEW, one.action)

        val three = FalsePositivePolicy.decide(
            "r1",
            (1..3).map { FalsePositivePolicy.Report("r1", now - it * hour) },
            now,
        )
        assertEquals(FalsePositivePolicy.Action.DEMOTE_RULE, three.action)

        val five = FalsePositivePolicy.decide(
            "r1",
            (1..5).map { FalsePositivePolicy.Report("r1", now - it * hour) },
            now,
        )
        assertEquals(FalsePositivePolicy.Action.PAUSE_RULE, five.action)
        assertTrue(five.reason.contains("paused"))
    }

    @Test
    fun oldReportsFallOutsideTheWindow() {
        val now = 100 * day
        val decision = FalsePositivePolicy.decide(
            "r1",
            listOf(FalsePositivePolicy.Report("r1", now - 30 * day)),
            now,
        )
        assertEquals(FalsePositivePolicy.Action.IGNORE, decision.action)
        assertEquals(0, decision.reportCount)
    }

    @Test
    fun lookalikesClusterIntoCampaigns() {
        val clusters = LookalikeCluster.cluster(
            hosts = listOf("g\u043E\u043Egle.com", "g\u043E\u043Egle.net", "google.com"),
            brandSkeletons = setOf("google.com"),
        )
        assertEquals(1, clusters.size)
        assertEquals(2, clusters.first().members.size)
        assertTrue(clusters.first().isCampaign || clusters.first().size == 2)
        assertEquals(HomographDetector.Risk.MIXED_SCRIPT, clusters.first().highestRisk)
        assertTrue(clusters.first().describe().contains("google"))
    }

    @Test
    fun benignHostsProduceNoCluster() {
        assertTrue(LookalikeCluster.cluster(listOf("example.com", "example.org")).isEmpty())
    }

    @Test
    fun freshnessDependsOnTheKindOfEvidence() {
        val fresh = IntelFreshnessWindow.evaluate(IntelFreshnessWindow.Kind.MALWARE_DOMAIN, 0L, 12 * hour)
        assertEquals(IntelFreshnessWindow.Verdict.FRESH, fresh.verdict)
        assertTrue(fresh.usable)

        val ageing = IntelFreshnessWindow.evaluate(IntelFreshnessWindow.Kind.MALWARE_DOMAIN, 0L, 48 * hour)
        assertEquals(IntelFreshnessWindow.Verdict.AGEING, ageing.verdict)

        val expired = IntelFreshnessWindow.evaluate(IntelFreshnessWindow.Kind.TRACKER, 0L, 60 * day)
        assertEquals(IntelFreshnessWindow.Verdict.EXPIRED, expired.verdict)
        assertFalse(expired.usable)
    }

    @Test
    fun assessmentLowersTheBandWhenEvidenceIsOld() {
        val fresh = IntelAssessment.assess(
            IntelAssessment.Input(
                domain = "bad.example",
                corroboratingSources = 2,
                concreteFailures = 1,
                behaviouralSignals = 0,
                observedAtEpochMs = 0L,
                nowEpochMs = 6 * hour,
            )
        )
        assertEquals(ConfidenceCalibration.Band.CONFIRMED, fresh.band)
        assertTrue(fresh.headline.contains("confirmed"))

        val ageing = IntelAssessment.assess(
            IntelAssessment.Input(
                domain = "bad.example",
                corroboratingSources = 2,
                concreteFailures = 1,
                behaviouralSignals = 0,
                observedAtEpochMs = 0L,
                nowEpochMs = 50 * hour,
            )
        )
        assertEquals(ConfidenceCalibration.Band.INDICATIVE, ageing.band)

        val expired = IntelAssessment.assess(
            IntelAssessment.Input(
                domain = "bad.example",
                corroboratingSources = 3,
                concreteFailures = 3,
                behaviouralSignals = 2,
                observedAtEpochMs = 0L,
                nowEpochMs = 30 * day,
            )
        )
        assertEquals(ConfidenceCalibration.Band.OBSERVATION, expired.band)
        assertFalse(expired.headline.contains("confirmed"))
    }

    @Test
    fun sourceTrustReflectsItsRecord() {
        val good = SourceReputation.score(
            SourceReputation.Record("easylist", confirmations = 6, breakageReports = 0, daysSinceUpdate = 2)
        )
        val poor = SourceReputation.score(
            SourceReputation.Record("spammy", confirmations = 0, breakageReports = 8, daysSinceUpdate = 90)
        )
        assertTrue(good.trust > poor.trust)
        assertTrue(good.trusted)
        assertFalse(poor.trusted)
        assertEquals("poor", poor.label)
        assertTrue(SourceReputation.weightedCorroboration(listOf(good, poor)) <= 1.7)
    }
}
