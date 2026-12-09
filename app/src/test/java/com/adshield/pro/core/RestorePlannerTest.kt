package com.adshield.pro.core

import com.adshield.pro.core.backup.RestorePlan
import com.adshield.pro.core.backup.RestorePlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for configuration restore.
 *
 * Each case is a way the previous implementation lost user data: it cleared the rule table first
 * and asked questions later, dropped invalid rules silently, and only ever added exceptions.
 */
class RestorePlannerTest {

    private val modes = setOf("STANDARD", "AGGRESSIVE", "PARANOID")

    private fun rule(pattern: String, enabled: Boolean = true) =
        RestorePlan.RuleInput(rawPattern = pattern, ruleType = "DOMAIN", matchType = "EXACT", isEnabled = enabled)

    private fun incoming(
        version: Int? = 2,
        rules: List<RestorePlan.RuleInput?> = listOf(rule("ads.example.com"), rule("tracker.example.net")),
        rulesArrayPresent: Boolean = true,
        mode: String? = "STANDARD",
        exceptions: Set<String> = setOf("news.example.com"),
        excluded: Set<String> = setOf("com.example.game")
    ) = RestorePlanner.Incoming(version, rules, rulesArrayPresent, mode, exceptions, excluded)

    private val acceptAll: (RestorePlan.RuleInput) -> Boolean = { true }

    @Test
    fun aHealthyBackupIsApplicableAndSaysItReplacesEverything() {
        val plan = RestorePlanner.plan(incoming(), acceptAll, modes)
        assertTrue(plan.applicable)
        assertEquals(2, plan.validRules.size)
        assertTrue("the user must be told the restore replaces, not merges", plan.notes.any { it.contains("REPLACES") })
        assertEquals(setOf("news.example.com"), plan.browserSiteExceptions)
        assertEquals(setOf("com.example.game"), plan.excludedAppPackages)
    }

    @Test
    fun aNewerBackupVersionIsRefusedWithoutChangingAnything() {
        val plan = RestorePlanner.plan(incoming(version = 99), acceptAll, modes)
        assertFalse(plan.applicable)
        assertTrue(plan.fatalReason!!.contains("newer"))
        assertTrue("must state nothing changed", plan.fatalReason!!.contains("Nothing was changed"))
        assertTrue(plan.validRules.isEmpty())
    }

    @Test
    fun aMissingProtectionModeIsRefused() {
        assertFalse(RestorePlanner.plan(incoming(mode = null), acceptAll, modes).applicable)
        assertFalse(RestorePlanner.plan(incoming(mode = "NOT_A_MODE"), acceptAll, modes).applicable)
    }

    @Test
    fun partiallyInvalidRulesAreKeptButTheLossIsReported() {
        // THE regression: previously these were dropped with no mention at all.
        val plan = RestorePlanner.plan(
            incoming(rules = listOf(rule("good.example.com"), rule("##garbage##"), rule("ok.example.org"))),
            validateRule = { it.rawPattern != "##garbage##" },
            presentProtectionModes = modes
        )
        assertTrue(plan.applicable)
        assertEquals(2, plan.validRules.size)
        assertEquals(1, plan.rejectedRules.size)
        assertTrue("the user must be told a rule was dropped", plan.notes.any { it.contains("1 of 3") })
    }

    @Test
    fun anEntirelyRejectedBackupDoesNotWipeTheExistingRules() {
        val plan = RestorePlanner.plan(
            incoming(rules = listOf(rule("a"), rule("b"))),
            validateRule = { false },
            presentProtectionModes = modes
        )
        assertFalse("must not clear rules and replace them with nothing", plan.applicable)
        assertTrue(plan.fatalReason!!.contains("not touched"))
        assertEquals(2, plan.rejectedRules.size)
    }

    @Test
    fun nonObjectEntriesAreReportedNotCrashed() {
        val plan = RestorePlanner.plan(
            incoming(rules = listOf(rule("real.example.com"), null)),
            acceptAll, modes
        )
        assertTrue(plan.applicable)
        assertEquals(1, plan.validRules.size)
        assertTrue(plan.rejectedRules.single().contains("#2"))
    }

    @Test
    fun aBackupWithNoRulesArrayIsStillRestorable() {
        val plan = RestorePlanner.plan(
            incoming(rules = emptyList(), rulesArrayPresent = false),
            acceptAll, modes
        )
        assertTrue("a settings-only backup must be applicable", plan.applicable)
        assertTrue(plan.validRules.isEmpty())
        assertFalse("a missing rules array must never clear existing rules", plan.replaceCustomRules)
        assertTrue(plan.notes.any { it.contains("preserved") })
    }

    @Test
    fun anExplicitEmptyRulesArrayIsAnIntentionalReplacement() {
        val plan = RestorePlanner.plan(incoming(rules = emptyList(), rulesArrayPresent = true), acceptAll, modes)
        assertTrue(plan.applicable)
        assertTrue(plan.replaceCustomRules)
    }

    @Test
    fun nonpositiveBackupVersionsAreRefused() {
        listOf(0, -1, Int.MIN_VALUE).forEach { version ->
            val plan = RestorePlanner.plan(incoming(version = version), acceptAll, modes)
            assertFalse("version $version must be refused", plan.applicable)
            assertTrue(plan.fatalReason!!.contains("invalid"))
        }
    }

    @Test
    fun versionDefaultsToOneWhenAbsent() {
        val plan = RestorePlanner.plan(incoming(version = null), acceptAll, modes)
        assertTrue("a v1 file must still restore", plan.applicable)
    }

    @Test
    fun disabledRulesStayDisabled() {
        val plan = RestorePlanner.plan(incoming(rules = listOf(rule("x.example.com", enabled = false))), acceptAll, modes)
        assertFalse("a disabled rule must not come back enabled", plan.validRules.single().isEnabled)
    }
}
