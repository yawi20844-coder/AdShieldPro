package com.adshield.pro.core

import com.adshield.pro.core.rules.AdaptiveConfig
import com.adshield.pro.core.rules.AdaptiveDecision
import com.adshield.pro.core.rules.AdaptiveRuleEngine
import com.adshield.pro.core.rules.ProposalResult
import com.adshield.pro.core.rules.RuleState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * EV-006 — adaptive vendor rules. Each test pins one safety property: heuristics can
 * grow coverage, but consent, probation, auto-revert and the user allowlist together
 * bound every way this could break a website or an app.
 */
class AdaptiveRuleEngineTest {

    private val now = 1_780_000_000_000L
    private val dayMs = 24L * 60 * 60 * 1000

    private fun engine(
        allowlist: Set<String> = emptySet(),
        enabled: Boolean = true,
        threshold: Int = 2,
        ttlMs: Long = 7 * dayMs
    ) = AdaptiveRuleEngine(
        AdaptiveConfig(enabled = enabled, breakageFailureThreshold = threshold, probationTtlMs = ttlMs),
        allowlistProvider = { allowlist }
    )

    @Test
    fun proposal_stripsAllowlistedDomainsAndRejectsWhenNoneRemain() {
        val e = engine(allowlist = setOf("keep.com"))
        val ok = e.propose("AdsRUs", listOf("ads.adsrus.example", "keep.com"), "CNAME cloaking", now)
        assertTrue(ok is ProposalResult.Accepted)
        val rule = e.ruleSnapshot((ok as ProposalResult.Accepted).ruleId)!!
        assertFalse("allowlisted domain must never join a rule", "keep.com" in rule.domains)
        assertTrue("evidence domains survive", "ads.adsrus.example" in rule.domains)

        val allFiltered = e.propose("AdsRUs2", listOf("keep.com"), "beacon", now)
        assertTrue(allFiltered is ProposalResult.Rejected)
    }

    @Test
    fun activation_requiresExplicitConsent() {
        val e = engine()
        val id = (e.propose("AdsRUs", listOf("ads.adsrus.example"), "beacon", now) as ProposalResult.Accepted).ruleId

        assertFalse("no consent, no activation", e.activate(id, consent = false, now))
        assertEquals(RuleState.PROPOSED, e.ruleSnapshot(id)!!.state)
        assertTrue(
            "a proposed rule must never block",
            e.decide("ads.adsrus.example", now) is AdaptiveDecision.Allowed
        )

        assertTrue(e.activate(id, consent = true, now))
        assertEquals(RuleState.PROBATION, e.ruleSnapshot(id)!!.state)
    }

    @Test
    fun probationBlocks_thenPromotesAfterCleanWindow() {
        val e = engine(ttlMs = 7 * dayMs)
        val id = (e.propose("AdsRUs", listOf("ads.adsrus.example"), "beacon", now) as ProposalResult.Accepted).ruleId
        e.activate(id, consent = true, now)

        val d = e.decide("ads.adsrus.example", now + dayMs)
        assertTrue("probation still blocks", d is AdaptiveDecision.Blocked)

        val late = e.decide("ads.adsrus.example", now + 8 * dayMs)
        assertTrue("clean window promotes and keeps blocking", late is AdaptiveDecision.Blocked)
        assertEquals(RuleState.PROMOTED, e.ruleSnapshot(id)!!.state)
    }

    @Test
    fun userBreakageReportRevertsImmediately() {
        val e = engine()
        val id = (e.propose("AdsRUs", listOf("ads.adsrus.example"), "beacon", now) as ProposalResult.Accepted).ruleId
        e.activate(id, consent = true, now)

        assertTrue(e.reportBreakage(id, now + dayMs))
        assertEquals(RuleState.REVERTED, e.ruleSnapshot(id)!!.state)
        assertTrue(
            "a reverted rule stops blocking at once",
            e.decide("ads.adsrus.example", now + dayMs) is AdaptiveDecision.Allowed
        )
    }

    @Test
    fun anchoredResolutionFailuresAutoRevertAtThreshold() {
        val e = engine(threshold = 2)
        val id = (e.propose("AdsRUs", listOf("ads.adsrus.example"), "beacon", now) as ProposalResult.Accepted).ruleId
        e.activate(id, consent = true, now)

        assertTrue(e.reportResolutionFailure(id, now + dayMs))
        assertEquals("one failure is noise, not fate", RuleState.PROBATION, e.ruleSnapshot(id)!!.state)
        assertTrue(e.reportResolutionFailure(id, now + dayMs))
        assertEquals("threshold reached: auto-revert", RuleState.REVERTED, e.ruleSnapshot(id)!!.state)
    }

    @Test
    fun noisyProbationExtendsOnceThenReverts() {
        val e = engine(threshold = 3, ttlMs = 7 * dayMs) // one failure never hits the threshold
        val id = (e.propose("AdsRUs", listOf("ads.adsrus.example"), "beacon", now) as ProposalResult.Accepted).ruleId
        e.activate(id, consent = true, now)
        e.reportResolutionFailure(id, now + dayMs)

        e.advance(now + 8 * dayMs)
        assertEquals("noise below threshold extends once", RuleState.PROBATION, e.ruleSnapshot(id)!!.state)
        assertEquals(1, e.ruleSnapshot(id)!!.extensions)

        e.advance(now + 16 * dayMs)
        assertEquals("second noisy window reverts", RuleState.REVERTED, e.ruleSnapshot(id)!!.state)
    }

    @Test
    fun allowlistBeatsAnActiveRule() {
        val allow = mutableSetOf<String>()
        val e = AdaptiveRuleEngine(AdaptiveConfig(enabled = true), allowlistProvider = { allow })
        val id = (e.propose("AdsRUs", listOf("ads.adsrus.example"), "beacon", now) as ProposalResult.Accepted).ruleId
        e.activate(id, consent = true, now)
        assertTrue(e.decide("ads.adsrus.example", now) is AdaptiveDecision.Blocked)

        allow.add("ads.adsrus.example")
        val d = e.decide("ads.adsrus.example", now)
        assertTrue("the user allowlist always wins", d is AdaptiveDecision.Allowed)
        assertEquals("user allowlist wins", (d as AdaptiveDecision.Allowed).reason)
    }

    @Test
    fun anAllowlistedSiteAlsoProtectsItsSubdomains() {
        val e = engine(allowlist = setOf("Example.COM."))
        val id = (e.propose("AdsRUs", listOf("cdn.example.com", "notexample.com"), "beacon", now) as ProposalResult.Accepted).ruleId
        val rule = e.ruleSnapshot(id)!!
        assertFalse("subdomains of an allowed site must be stripped", "cdn.example.com" in rule.domains)
        assertTrue("a lookalike suffix is not covered", "notexample.com" in rule.domains)
        e.activate(id, consent = true, now)
        assertTrue(e.decide("cdn.example.com", now) is AdaptiveDecision.Allowed)
        assertTrue(e.decide("notexample.com", now) is AdaptiveDecision.Blocked)
    }

    @Test
    fun duplicateProposalsAreRefusedUntilReverted() {
        val e = engine()
        val first = e.propose("AdsRUs", listOf("ads.adsrus.example"), "beacon", now) as ProposalResult.Accepted
        val dup = e.propose("AdsRUs", listOf("ads.adsrus.example"), "beacon again", now + 1000)
        assertTrue("repeated analysis runs must not pile up rules", dup is ProposalResult.Rejected)

        e.activate(first.ruleId, consent = true, now)
        e.reportBreakage(first.ruleId, now + 1000)
        val rebuild = e.propose("AdsRUs", listOf("ads.adsrus.example"), "fresh evidence", now + 2000)
        assertTrue("a reverted rule may be rebuilt with fresh evidence", rebuild is ProposalResult.Accepted)
    }

    @Test
    fun disabledEngineNeverBlocks_andHistoryRecordsEverything() {
        val e = engine(enabled = false)
        val id = (e.propose("AdsRUs", listOf("ads.adsrus.example"), "beacon", now) as ProposalResult.Accepted).ruleId
        e.activate(id, consent = true, now)
        e.reportResolutionFailure(id, now + dayMs)

        assertTrue(
            "feature flag off = rollback: no adaptive blocking at all",
            e.decide("ads.adsrus.example", now + dayMs) is AdaptiveDecision.Allowed
        )
        val events = e.historySnapshot.map { it.event }
        assertTrue("proposal is auditable", "proposed" in events)
        assertTrue("activation is auditable", "activated" in events)
        assertTrue("failures are auditable", "failure recorded" in events || "reverted" in events)
    }
}
