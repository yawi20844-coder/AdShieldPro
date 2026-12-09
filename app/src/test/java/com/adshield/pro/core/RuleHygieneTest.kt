package com.adshield.pro.core

import com.adshield.pro.core.rules.RuleHygiene
import com.adshield.pro.core.rules.RuleHygiene.Action
import com.adshield.pro.core.rules.RuleHygiene.Finding
import com.adshield.pro.core.rules.RuleHygiene.LastHit
import com.adshield.pro.core.rules.RuleHygiene.Match
import com.adshield.pro.core.rules.RuleHygiene.Rule
import com.adshield.pro.core.rules.RuleHygiene.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R11-F01. The defect being prevented: an audit that recommends deleting rules
 * it cannot prove are dead, or that calls an unused rule useless.
 */
class RuleHygieneTest {

    private fun rule(
        id: String,
        pattern: String,
        action: Action = Action.BLOCK,
        match: Match = Match.EXACT,
        hits: Long = 5L,
        lastHit: LastHit = LastHit.WITHIN_WEEK
    ) = Rule(id, pattern, action, match, hits = hits, lastHit = lastHit)

    @Test
    fun anExactDuplicateIsSafeToRemoveButOnlyTheRedundantCopy() {
        val report = RuleHygiene.audit(
            listOf(
                rule("a", "ads.example.com", hits = 3),
                rule("b", "ads.example.com", hits = 9),
                rule("c", "ads.example.com", hits = 4)
            )
        )
        val duplicates = report.insights.filter { it.finding == Finding.DUPLICATE }
        assertEquals(setOf("a", "c"), duplicates.map { it.ruleId }.toSet())
        assertEquals(listOf("a", "c"), report.safeToRemove())
        assertTrue(duplicates.all { it.safeToRemove })
    }

    @Test
    fun aDuplicateTieKeepsTheLowestIdSoTheChoiceIsDeterministic() {
        val report = RuleHygiene.audit(
            listOf(rule("z", "track.example.com", hits = 0, lastHit = LastHit.NEVER), rule("m", "track.example.com", hits = 0, lastHit = LastHit.NEVER))
        )
        assertEquals(listOf("z"), report.insights.filter { it.finding == Finding.DUPLICATE }.map { it.ruleId })
        assertTrue(report.safeToRemove().contains("z"))
    }

    @Test
    fun theSamePatternWithDifferentActionsIsNotADuplicate() {
        val report = RuleHygiene.audit(
            listOf(
                rule("allow", "example.com", Action.ALLOW, Match.SUBDOMAIN),
                rule("block", "example.com", Action.BLOCK, Match.SUBDOMAIN)
            )
        )
        assertTrue(report.insights.none { it.finding == Finding.DUPLICATE })
    }

    @Test
    fun anAllowExactRuleShadowsTheIdenticalBlockRule() {
        val report = RuleHygiene.audit(
            listOf(
                rule("allow", "login.example.com", Action.ALLOW, Match.EXACT),
                rule("block", "login.example.com", Action.BLOCK, Match.EXACT)
            )
        )
        val shadow = report.insights.single { it.finding == Finding.SHADOWED_BY_ALLOW }
        assertEquals("block", shadow.ruleId)
        assertTrue("the engine evaluates allow first, so removal is provably safe", shadow.safeToRemove)
        assertTrue(shadow.explanation.contains("allow"))
    }

    @Test
    fun anAllowSubdomainRuleShadowsAChildBlockRule() {
        val report = RuleHygiene.audit(
            listOf(
                rule("allow", "example.com", Action.ALLOW, Match.SUBDOMAIN),
                rule("block", "ads.example.com", Action.BLOCK, Match.SUBDOMAIN),
                rule("block2", "example.com", Action.BLOCK, Match.SUBDOMAIN)
            )
        )
        assertEquals(
            setOf("block", "block2"),
            report.insights.filter { it.finding == Finding.SHADOWED_BY_ALLOW }.map { it.ruleId }.toSet()
        )
    }

    @Test
    fun anUnrelatedBlockRuleIsNotCalledShadowed() {
        val report = RuleHygiene.audit(
            listOf(
                rule("allow", "example.com", Action.ALLOW, Match.SUBDOMAIN),
                rule("block", "notexample.com", Action.BLOCK, Match.SUBDOMAIN)
            )
        )
        assertTrue(report.insights.none { it.finding == Finding.SHADOWED_BY_ALLOW })
    }

    @Test
    fun anAllowWildcardDoesNotGiveAProofForAWildcardBlock() {
        val report = RuleHygiene.audit(
            listOf(
                rule("allow", "*.example.com", Action.ALLOW, Match.WILDCARD),
                rule("block", "*.example.com", Action.BLOCK, Match.WILDCARD)
            )
        )
        assertTrue(
            "wildcard-under-wildcard coverage cannot be proven and must not be claimed",
            report.insights.none { it.finding == Finding.SHADOWED_BY_ALLOW }
        )
    }

    @Test
    fun anAllowWildcardThatMatchesALiteralBlockIsAProof() {
        val report = RuleHygiene.audit(
            listOf(
                rule("allow", "*.example.com", Action.ALLOW, Match.WILDCARD),
                rule("block", "ads.example.com", Action.BLOCK, Match.EXACT)
            )
        )
        assertTrue(report.insights.any { it.finding == Finding.SHADOWED_BY_ALLOW && it.ruleId == "block" })
    }

    @Test
    fun aSingleLabelWildcardIsCriticalAndNotSafeToRemove() {
        val report = RuleHygiene.audit(listOf(rule("tld", "*.tk", match = Match.WILDCARD)))
        val insight = report.insights.single { it.finding == Finding.OVERBROAD_WILDCARD }
        assertEquals(Severity.CRITICAL, insight.severity)
        assertFalse(insight.safeToRemove)
        assertTrue(insight.explanation.contains("top-level domain"))
    }

    @Test
    fun aNormalWildcardIsNotFlaggedOverbroad() {
        val report = RuleHygiene.audit(listOf(rule("site", "*.ads.example.com", match = Match.WILDCARD)))
        assertTrue(report.insights.none { it.finding == Finding.OVERBROAD_WILDCARD })
    }

    @Test
    fun aBareWildcardIsFlagged() {
        val report = RuleHygiene.audit(listOf(rule("all", "*", match = Match.WILDCARD)))
        assertTrue(report.insights.any { it.finding == Finding.OVERBROAD_WILDCARD })
    }

    @Test
    fun aRuleCoveringTheSafetyAllowlistIsReportedAndNotRemovable() {
        val report = RuleHygiene.audit(
            listOf(rule("bad", "google.com", match = Match.SUBDOMAIN)),
            safetyAllow = setOf("google.com", "connectivitycheck.example")
        )
        val collision = report.insights.single { it.finding == Finding.SAFETY_ALLOW_COLLISION }
        assertEquals("bad", collision.ruleId)
        assertEquals(Severity.HIGH, collision.severity)
        assertFalse(collision.safeToRemove)
        assertTrue(collision.explanation.contains("google.com"))
    }

    @Test
    fun aRuleThatMissesTheSafetyAllowlistIsSilent() {
        val report = RuleHygiene.audit(
            listOf(rule("ok", "ads.example.com", match = Match.SUBDOMAIN)),
            safetyAllow = setOf("google.com")
        )
        assertTrue(report.insights.none { it.finding == Finding.SAFETY_ALLOW_COLLISION })
    }

    @Test
    fun aRuleThatNeverFiredIsReportedButNeverCalledUseless() {
        val report = RuleHygiene.audit(
            listOf(rule("fresh", "rare.example.com", hits = 0, lastHit = LastHit.NEVER))
        )
        val insight = report.insights.single { it.finding == Finding.NEVER_FIRED }
        assertFalse("absence of hits is not proof of uselessness", insight.safeToRemove)
        assertEquals(Severity.INFO, insight.severity)
        assertTrue(insight.explanation.contains("not proof"))
        assertTrue(report.summaryForUser().contains("not necessarily useless"))
    }

    @Test
    fun aRuleWithUnknownHitDataIsNotReportedAtAll() {
        val report = RuleHygiene.audit(
            listOf(rule("unknown", "x.example.com", hits = 0, lastHit = LastHit.UNKNOWN))
        )
        assertTrue(report.insights.isEmpty())
    }

    @Test
    fun aRuleThatFiredIsNotReportedAsNeverFired() {
        val report = RuleHygiene.audit(listOf(rule("used", "ads.example.com", hits = 12, lastHit = LastHit.OLDER)))
        assertTrue(report.insights.none { it.finding == Finding.NEVER_FIRED })
    }

    @Test
    fun theReportIsDeterministicAcrossInputOrder() {
        val rules = listOf(
            rule("a", "ads.example.com", hits = 1),
            rule("b", "ads.example.com", hits = 5),
            rule("c", "*.tk", match = Match.WILDCARD),
            rule("d", "never.example.com", hits = 0, lastHit = LastHit.NEVER)
        )
        val forward = RuleHygiene.audit(rules)
        val backward = RuleHygiene.audit(rules.reversed())
        assertEquals(forward.insights.map { it.ruleId to it.finding }, backward.insights.map { it.ruleId to it.finding })
        assertEquals(forward.safeToRemove(), backward.safeToRemove())
    }

    @Test
    fun theAuditCapIsReportedRatherThanHidden() {
        val rules = (1..20).map { rule("r%02d".format(it), "host$it.example.com") }
        val report = RuleHygiene.audit(rules, maxRules = 10)
        assertEquals(10, report.analysedRules)
        assertEquals(10, report.skippedRules)
        assertFalse(report.complete)
        assertTrue(report.notes.any { it.contains("capped") })
        assertTrue(report.summaryForUser().contains("were not audited"))
    }

    @Test
    fun anEmptyRuleSetIsReportedPlainly() {
        val report = RuleHygiene.audit(emptyList())
        assertEquals(0, report.analysedRules)
        assertTrue(report.insights.isEmpty())
        assertEquals("No rules were audited.", report.summaryForUser())
    }

    @Test
    fun aCleanRuleSetSaysSoInsteadOfInventingFindings() {
        val report = RuleHygiene.audit(
            listOf(
                rule("a", "ads.example.com"),
                rule("b", "tracker.example.net"),
                rule("allow", "login.example.com", Action.ALLOW, Match.SUBDOMAIN)
            )
        )
        assertTrue(report.insights.isEmpty())
        assertTrue(report.notes.any { it.contains("no hygiene findings") })
        assertTrue(report.safeToRemove().isEmpty())
    }

    @Test
    fun everyInsightExplainsItselfAndCarriesAPattern() {
        val report = RuleHygiene.audit(
            listOf(
                rule("dup1", "ads.example.com", hits = 1),
                rule("dup2", "ads.example.com", hits = 8),
                rule("tld", "*.tk", match = Match.WILDCARD)
            ),
            safetyAllow = setOf("ads.example.com")
        )
        assertTrue(report.insights.isNotEmpty())
        assertTrue(report.insights.all { it.explanation.isNotBlank() && it.pattern.isNotBlank() })
    }

    @Test
    fun duplicateIdsAreAProgrammingError() {
        var threw = false
        try {
            RuleHygiene.audit(listOf(rule("same", "a.example.com"), rule("same", "b.example.com")))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
