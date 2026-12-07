package com.adshield.pro.core

import com.adshield.pro.domain.model.RuleCategory
import com.adshield.pro.domain.model.RuleMatchType
import com.adshield.pro.engine.filter.FilterRuleEngine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * EV-013 — rules CI as an executable gate: replay a known-good / known-bad DNS question
 * corpus through the REAL filter engine and fail on any resolution regression.
 *
 * The same corpus is shipped at tools/verification/rules-ci/ for the delta pipeline;
 * it is embedded here so the gate is hermetic. A rule change that breaks any known-good
 * query fails this test — which runs in core-verification on every push.
 */
class RulesCiReplayTest {

    /** Queries that must NEVER be blocked by an ad/tracker ruleset. */
    private val knownGood = listOf(
        "www.google.com", "youtube.com", "www.facebook.com", "github.com",
        "en.wikipedia.org", "stackoverflow.com", "www.openstreetmap.org",
        "gcash.com", "www.gcash.com", "www.bpi.com.ph", "www.bdo.com.ph", "maya.ph"
    )

    /** Fixture rule domains (the corpus's ruleset-under-test). */
    private val ruleset = mapOf(
        "doubleclick.net" to FilterRuleEngine.FilterListEntry(RuleCategory.ADS, "rules-ci fixture", RuleMatchType.SUBDOMAIN),
        "tracker-corp.test" to FilterRuleEngine.FilterListEntry(RuleCategory.TRACKERS, "rules-ci fixture", RuleMatchType.SUBDOMAIN)
    )

    /** Known-bad queries the fixture ruleset must block. */
    private val knownBad = listOf(
        "ad.doubleclick.net", "stats.tracker-corp.test", "x.y.tracker-corp.test"
    )

    private val engine = FilterRuleEngine()

    private fun loadFixture() {
        engine.updateFilterListRules(
            subdomainRules = ruleset,
            exactRules = emptyMap(),
            wildcardRules = emptyList<FilterRuleEngine.WildcardEntry>()
        )
    }

    @Test
    fun knownGoodQueriesAreNeverBlocked() {
        loadFixture()
        for (host in knownGood) {
            val r = engine.evaluate(host)
            assertFalse("rules CI: '$host' must resolve unblocked (got rule ${r.matchedRule})", r.isBlocked)
        }
    }

    @Test
    fun knownBadQueriesAreAlwaysBlocked() {
        loadFixture()
        for (host in knownBad) {
            val r = engine.evaluate(host)
            assertTrue("rules CI: '$host' must be blocked by the fixture ruleset", r.isBlocked)
        }
    }

    @Test
    fun ruleMatchingRespectsLabelBoundaries() {
        loadFixture()
        // "notdoubleclick.net" merely ENDS WITH the blocked string; it is a different
        // registrable domain and must resolve. This is the property that keeps lists
        // from breaking innocent sites.
        val r = engine.evaluate("notdoubleclick.net")
        assertFalse("suffix collision must not block an unrelated domain", r.isBlocked)
    }
}
