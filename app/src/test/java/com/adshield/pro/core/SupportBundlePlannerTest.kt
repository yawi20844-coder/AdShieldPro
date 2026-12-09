package com.adshield.pro.core

import com.adshield.pro.core.diagnostics.SupportBundlePlanner
import com.adshield.pro.core.diagnostics.SupportBundlePlanner.Candidate
import com.adshield.pro.core.diagnostics.SupportBundlePlanner.Excluded
import com.adshield.pro.core.diagnostics.SupportBundlePlanner.Policy
import com.adshield.pro.core.diagnostics.SupportBundlePlanner.Redaction
import com.adshield.pro.core.diagnostics.SupportBundlePlanner.Section
import com.adshield.pro.core.diagnostics.SupportBundlePlanner.Sensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R10-F01. The defect being prevented: a support bundle that carries the raw
 * browsing history the product exists to protect, or one that silently claims completeness.
 */
class SupportBundlePlannerTest {

    private fun policy(
        maxBytes: Long = 1_000_000L,
        reserved: Long = 0L,
        userData: Boolean = false,
        securityRelevant: Boolean = false,
        required: Set<Section> = setOf(Section.BUILD_INFO)
    ) = Policy(maxBytes, reserved, userData, securityRelevant, required)

    private val build = Candidate("build", Section.BUILD_INFO, 1_000)
    private val counters = Candidate("counters", Section.COUNTERS, 2_000)
    private val errors = Candidate("errors", Section.ERROR_DIGEST, 4_000)
    private val query = Candidate("query", Section.QUERY_SAMPLE, 8_000)
    private val evidence = Candidate("evidence", Section.EVIDENCE_RECEIPT, 16_000)

    @Test
    fun buildInformationIsIncludedByDefault() {
        val plan = SupportBundlePlanner.plan(listOf(build), policy())
        assertEquals(listOf("build"), plan.included.map { it.id })
        assertEquals(Redaction.NONE, plan.included.single().redaction)
        assertTrue(plan.complete)
    }

    @Test
    fun userDataIsExcludedUnlessThePolicyAllowsIt() {
        val plan = SupportBundlePlanner.plan(listOf(build, query), policy())
        assertEquals(listOf("build"), plan.included.map { it.id })
        val excluded = plan.excluded.single()
        assertEquals(Excluded.Reason.USER_DATA_NOT_ALLOWED, excluded.reason)
        assertTrue(excluded.explanation.isNotBlank())
        assertTrue(plan.notes.any { it.contains("counts and states only") })
    }

    @Test
    fun allowedUserDataIsAlwaysRedactedNeverRaw() {
        val plan = SupportBundlePlanner.plan(listOf(build, query), policy(userData = true))
        assertEquals(listOf("build", "query"), plan.included.map { it.id })
        assertEquals(Redaction.DOMAIN_FINGERPRINT, plan.included.single { it.id == "query" }.redaction)
        assertTrue(plan.allUserDataRedacted())
    }

    @Test
    fun nonSampleUserDataBecomesAnAggregateRatherThanAFingerprint() {
        val settings = Candidate("settings", Section.SETTINGS_SUMMARY, 500, Sensitivity.USER_DATA)
        val plan = SupportBundlePlanner.plan(listOf(settings), policy(userData = true))
        assertEquals(Redaction.AGGREGATE_ONLY, plan.included.single().redaction)
    }

    @Test
    fun securityEvidenceRequiresItsOwnOptIn() {
        val plan = SupportBundlePlanner.plan(listOf(build, evidence), policy(userData = true))
        assertFalse(plan.included.any { it.id == "evidence" })
        assertEquals(
            Excluded.Reason.SECURITY_RELEVANT_NOT_ALLOWED,
            plan.excluded.single { it.id == "evidence" }.reason
        )

        val allowed = SupportBundlePlanner.plan(listOf(build, evidence), policy(userData = true, securityRelevant = true))
        assertTrue(allowed.included.any { it.id == "evidence" })
        assertEquals(Redaction.AGGREGATE_ONLY, allowed.included.single { it.id == "evidence" }.redaction)
    }

    @Test
    fun aCallerCannotDowngradeASectionsSensitivity() {
        val lyingCandidate = Candidate("query", Section.QUERY_SAMPLE, 1_000, declaredSensitivity = Sensitivity.PUBLIC)
        assertEquals(Sensitivity.USER_DATA, lyingCandidate.sensitivity)
        val plan = SupportBundlePlanner.plan(listOf(lyingCandidate), policy())
        assertTrue("a mislabelled candidate must still be withheld", plan.isEmpty)
    }

    @Test
    fun aCallerCanRaiseSensitivity() {
        val guarded = Candidate("build", Section.BUILD_INFO, 1_000, declaredSensitivity = Sensitivity.USER_DATA)
        val plan = SupportBundlePlanner.plan(listOf(guarded), policy())
        assertTrue(plan.isEmpty)
        assertEquals(Excluded.Reason.USER_DATA_NOT_ALLOWED, plan.excluded.single().reason)
    }

    @Test
    fun theBudgetIsNeverExceeded() {
        val plan = SupportBundlePlanner.plan(listOf(build, counters, errors), policy(maxBytes = 4_000L))
        assertTrue(plan.totalBytes <= plan.budgetBytes)
        assertFalse(plan.complete)
        assertTrue(plan.excluded.any { it.reason == Excluded.Reason.BUDGET })
        assertTrue(plan.notes.any { it.contains("not truncated") })
    }

    @Test
    fun theManifestReserveReducesTheContentBudget() {
        val plan = SupportBundlePlanner.plan(listOf(build, counters), policy(maxBytes = 2_500L, reserved = 500L))
        assertEquals(2_000L, plan.budgetBytes)
        assertEquals(listOf("build"), plan.included.map { it.id })
        assertTrue(plan.totalBytes <= 2_000L)
    }

    @Test
    fun everyExcludedItemNamesItsReason() {
        val plan = SupportBundlePlanner.plan(
            listOf(build, query, evidence, errors),
            policy(maxBytes = 3_000L)
        )
        assertTrue(plan.excluded.isNotEmpty())
        assertTrue(plan.excluded.all { it.explanation.isNotBlank() })
        assertTrue(plan.excluded.map { it.reason }.toSet().size >= 2)
    }

    @Test
    fun aDuplicateIdIsCountedOnce() {
        val plan = SupportBundlePlanner.plan(listOf(build, build), policy())
        assertEquals(1, plan.included.size)
        assertEquals(Excluded.Reason.DUPLICATE_ID, plan.excluded.single().reason)
        assertEquals(1_000L, plan.totalBytes)
    }

    @Test
    fun planningIsDeterministicAcrossInputOrder() {
        val items = listOf(build, counters, errors, query, evidence)
        val a = SupportBundlePlanner.plan(items, policy(userData = true, securityRelevant = true))
        val b = SupportBundlePlanner.plan(items.reversed(), policy(userData = true, securityRelevant = true))
        assertEquals(a.included.map { it.id }, b.included.map { it.id })
        assertEquals(a.excluded.map { it.id }, b.excluded.map { it.id })
        assertEquals(a.totalBytes, b.totalBytes)
        assertEquals(a.complete, b.complete)
    }

    @Test
    fun aMissingRequiredSectionMakesThePlanIncompleteAndSayIt() {
        val plan = SupportBundlePlanner.plan(listOf(counters), policy())
        assertFalse(plan.complete)
        assertTrue(plan.notes.any { it.contains("required section") })
        assertTrue(SupportBundlePlanner.summaryForUser(plan).contains("incomplete"))
    }

    @Test
    fun anEmptyCandidateListIsReportedAsEmptyNotHealthy() {
        val plan = SupportBundlePlanner.plan(emptyList(), policy())
        assertTrue(plan.isEmpty)
        assertFalse(plan.complete)
        assertTrue(plan.notes.single().contains("empty"))
        assertTrue(SupportBundlePlanner.summaryForUser(plan).contains("no diagnostic items"))
    }

    @Test
    fun theUserSummaryDescribesContentsAndWithholdingWithoutItemIds() {
        val plan = SupportBundlePlanner.plan(listOf(build, query, errors), policy(maxBytes = 2_000L))
        val summary = SupportBundlePlanner.summaryForUser(plan)
        assertTrue(summary.contains("section"))
        assertTrue(summary.contains("left out"))
        assertFalse("item ids can encode a hostname and must not leak into prose", summary.contains("query"))
    }

    @Test
    fun invalidPoliciesAreRejected() {
        var zero = false
        try {
            Policy(maxBytes = 0L)
        } catch (e: IllegalArgumentException) {
            zero = true
        }
        var reserve = false
        try {
            Policy(maxBytes = 100L, reservedBytes = 100L)
        } catch (e: IllegalArgumentException) {
            reserve = true
        }
        assertTrue(zero)
        assertTrue(reserve)
    }
}
