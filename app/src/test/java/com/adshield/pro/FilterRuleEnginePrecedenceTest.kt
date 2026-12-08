package com.adshield.pro

import com.adshield.pro.domain.model.RuleMatchType
import com.adshield.pro.domain.model.RuleType
import com.adshield.pro.engine.filter.FilterRuleEngine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM precedence regressions for restored/imported custom rules. */
class FilterRuleEnginePrecedenceTest {

    @Test
    fun customAllowWildcardWinsEvenWhenImportedBlockHasAnomalousPriority() {
        val engine = FilterRuleEngine()
        val allow = engine.validateAndParseRuleInput(
            rawInput = "*.example.com",
            explicitType = RuleType.ALLOW,
            explicitMatchType = RuleMatchType.WILDCARD
        ).getOrThrow()
        val block = engine.validateAndParseRuleInput(
            rawInput = "*.example.com",
            explicitType = RuleType.BLOCK,
            explicitMatchType = RuleMatchType.WILDCARD
        ).getOrThrow().copy(priority = 10_000)

        engine.updateCustomRules(listOf(block, allow))

        assertFalse("Custom allow wildcards must always beat custom block wildcards", engine.evaluate("ads.example.com").isBlocked)
    }

    @Test
    fun wildcardMatcherHandlesLiteralsStarsAndNonMatchesWithoutRegexBacktracking() {
        assertTrue(FilterRuleEngine.matchesWildcard("*.example.com", "ads.example.com"))
        assertTrue(FilterRuleEngine.matchesWildcard("ad*.example.*", "ads.example.com"))
        assertTrue(FilterRuleEngine.matchesWildcard("*a*a*a*b", "aaaaaaaaab"))
        assertFalse(FilterRuleEngine.matchesWildcard("a*a", "a"))
        assertFalse(FilterRuleEngine.matchesWildcard("*.example.com", "example.com"))
        assertFalse(FilterRuleEngine.isValidWildcardPattern("*"))
    }

    @Test
    fun explicitCustomBlockStillBeatsBundledSafetyAllow() {
        val engine = FilterRuleEngine()
        val allowBatch = engine.parseFilterListContent(
            content = "@@||connectivitycheck.gstatic.com^",
            defaultCategory = com.adshield.pro.domain.model.RuleCategory.SAFETY,
            sourceName = "Safety"
        ).getOrThrow()
        engine.updateFilterListRules(emptyMap(), emptyMap(), emptyList(), allowBatch.allowSubdomains)
        engine.updateCustomRules(
            listOf(engine.validateAndParseRuleInput("||connectivitycheck.gstatic.com^").getOrThrow())
        )

        assertTrue(engine.evaluate("connectivitycheck.gstatic.com").isBlocked)
    }
}
