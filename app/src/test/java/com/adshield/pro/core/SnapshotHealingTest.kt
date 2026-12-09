package com.adshield.pro.core

import com.adshield.pro.core.rules.SnapshotHealing
import com.adshield.pro.core.rules.SnapshotHealing.Baseline
import com.adshield.pro.core.rules.SnapshotHealing.Candidate
import com.adshield.pro.core.rules.SnapshotHealing.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R05-F03. The defect being prevented is the quiet one: a truncated download
 * that parses to fewer rules is applied, and protection silently weakens while the UI still claims
 * the app is protected.
 */
class SnapshotHealingTest {

    private val previous = Baseline(ruleCount = 50_000, available = true)
    private val bundled = Baseline(ruleCount = 8_000, available = true)
    private val noPrevious = Baseline(ruleCount = 0, available = false)
    private val noBundled = Baseline(ruleCount = 0, available = false)

    private fun candidate(
        ruleCount: Int = 50_100,
        declared: Int? = null,
        checksum: Boolean = true,
        failures: Int = 0,
        duplicates: Int = 0,
        label: String = "stevenblack"
    ) = Candidate(label, ruleCount, declared, checksum, failures, duplicates)

    @Test
    fun aHealthySnapshotIsAccepted() {
        val d = SnapshotHealing.decide(candidate(), previous, bundled)
        assertEquals(Verdict.ACCEPT, d.verdict)
        assertTrue(d.appliesCandidate)
        assertFalse(d.protectionReduced)
    }

    @Test
    fun anUnverifiedChecksumIsNeverApplied() {
        val d = SnapshotHealing.decide(candidate(checksum = false), previous, bundled)
        assertEquals(Verdict.KEEP_PREVIOUS, d.verdict)
        assertFalse(d.appliesCandidate)
        assertTrue(d.reasons.any { it.contains("checksum") })
    }

    @Test
    fun aZeroRuleSnapshotIsRefusedBecauseItWouldRemoveAllProtection() {
        val d = SnapshotHealing.decide(candidate(ruleCount = 0), previous, bundled)
        assertEquals(Verdict.KEEP_PREVIOUS, d.verdict)
        assertTrue(d.reasons.any { it.contains("zero rules") })
    }

    @Test
    fun aTruncatedDownloadIsDetectedByTheShrinkRule() {
        // 40% of the previous list: a legitimate upstream change is gradual, this is corruption.
        val d = SnapshotHealing.decide(candidate(ruleCount = 20_000), previous, bundled)
        assertEquals(Verdict.KEEP_PREVIOUS, d.verdict)
        assertTrue("the reason must explain the threshold", d.reasons.any { it.contains("treated as corruption") })
    }

    @Test
    fun aGradualShrinkIsAccepted() {
        val d = SnapshotHealing.decide(candidate(ruleCount = 40_000), previous, bundled)
        assertEquals(Verdict.ACCEPT, d.verdict)
    }

    @Test
    fun theShrinkRuleDoesNotFireWhenThePreviousListWasNeverMeaningful() {
        val small = Baseline(ruleCount = 20, available = true)
        val d = SnapshotHealing.decide(candidate(ruleCount = 5), small, bundled)
        assertEquals("a tiny user list is allowed to shrink", Verdict.ACCEPT, d.verdict)
    }

    @Test
    fun aSelfInconsistentDeclaredCountIsRefused() {
        val d = SnapshotHealing.decide(candidate(ruleCount = 10_000, declared = 50_000), previous, bundled)
        assertEquals(Verdict.KEEP_PREVIOUS, d.verdict)
        assertTrue(d.reasons.any { it.contains("declared 50000") || it.contains("inconsistent") })
    }

    @Test
    fun aDeclaredCountThatAgreesIsAccepted() {
        val d = SnapshotHealing.decide(candidate(ruleCount = 50_100, declared = 50_000), previous, bundled)
        assertEquals(Verdict.ACCEPT, d.verdict)
    }

    @Test
    fun moderateParseFailuresAreAcceptedWithAWarning() {
        val d = SnapshotHealing.decide(candidate(ruleCount = 50_000, failures = 200), previous, bundled)
        assertEquals(Verdict.ACCEPT_WITH_WARNING, d.verdict)
        assertTrue("the user must learn the snapshot is degraded", d.reasons.any { it.contains("unparseable") })
        assertTrue(d.appliesCandidate)
    }

    @Test
    fun severeParseFailuresAreRefused() {
        val d = SnapshotHealing.decide(candidate(ruleCount = 50_000, failures = 20_000), previous, bundled)
        assertEquals(Verdict.KEEP_PREVIOUS, d.verdict)
        assertTrue(d.reasons.any { it.contains("failed to parse") })
    }

    @Test
    fun excessiveDuplicatesProduceAWarningNotEmptySilence() {
        val d = SnapshotHealing.decide(candidate(ruleCount = 50_000, duplicates = 20_000), previous, bundled)
        assertEquals(Verdict.ACCEPT_WITH_WARNING, d.verdict)
        assertTrue(d.reasons.any { it.contains("duplicate rules") })
    }

    @Test
    fun withoutAPreviousSnapshotTheBundledListIsUsedAndDisclosed() {
        val d = SnapshotHealing.decide(candidate(checksum = false), noPrevious, bundled)
        assertEquals(Verdict.FALLBACK_TO_BUNDLED, d.verdict)
        assertTrue("a fallback changes coverage and must be disclosed", d.protectionReduced)
        assertTrue(d.reasons.any { it.contains("disclosed") })
    }

    @Test
    fun withNothingSafeToApplyTheAppReportsUnavailableProtection() {
        val d = SnapshotHealing.decide(null, noPrevious, noBundled)
        assertEquals(Verdict.REFUSE_NO_PROTECTION, d.verdict)
        assertTrue(d.reasons.any { it.contains("unavailable") })
        assertFalse(d.appliesCandidate)
    }

    @Test
    fun aMissingCandidateKeepsWhatIsAlreadyInForce() {
        val d = SnapshotHealing.decide(null, previous, bundled)
        assertEquals(Verdict.KEEP_PREVIOUS, d.verdict)
        assertTrue(d.reasons.any { it.contains("no candidate") })
        assertTrue(d.reasons.any { it.contains("already in force") })
    }

    @Test
    fun negativeCountersAreNotTrusted() {
        val d = SnapshotHealing.decide(candidate(failures = -1), previous, bundled)
        assertEquals(Verdict.KEEP_PREVIOUS, d.verdict)
    }

    @Test
    fun everyDecisionExplainsItself() {
        val cases = listOf(
            candidate(),
            candidate(checksum = false),
            candidate(ruleCount = 0),
            candidate(ruleCount = 1_000),
            candidate(failures = 10_000),
            null
        )
        for (case in cases) {
            val decision = SnapshotHealing.decide(case, previous, bundled)
            assertTrue("decision for $case must carry reasons", decision.reasons.isNotEmpty())
            assertTrue(decision.reasons.all { it.isNotBlank() })
        }
    }
}
