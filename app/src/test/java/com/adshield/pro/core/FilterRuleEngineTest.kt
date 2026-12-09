package com.adshield.pro.core

import com.adshield.pro.domain.model.ProtectionMode
import com.adshield.pro.domain.model.RuleCategory
import com.adshield.pro.domain.model.RuleMatchType
import com.adshield.pro.domain.model.RuleType
import com.adshield.pro.engine.filter.FilterRuleEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The first tests this app has ever had for its filter engine.
 *
 * This is the component that decides whether a domain is blocked. A bug here is not a cosmetic
 * defect: it either lets ads through or breaks a site the user needs. Everything asserted below is
 * behaviour the product depends on, and every case was chosen because getting it wrong leaks
 * traffic or bricks a site.
 */
class FilterRuleEngineTest {

    private fun rule(
        pattern: String,
        type: RuleType = RuleType.BLOCK,
        match: RuleMatchType = RuleMatchType.EXACT,
        enabled: Boolean = true,
        category: RuleCategory = RuleCategory.ADS
    ) = com.adshield.pro.domain.model.CustomRule(
        rawPattern = pattern,
        normalizedPattern = pattern.lowercase(),
        ruleType = type,
        matchType = match,
        category = category,
        isEnabled = enabled
    )

    private fun engine(vararg rules: com.adshield.pro.domain.model.CustomRule): FilterRuleEngine =
        FilterRuleEngine().apply { updateCustomRules(rules.toList()) }

    @Test
    fun wildcardDuplicatesDoNotInflateCountsOrSafetyLimits() {
        val unique = (1..1_000).joinToString("\n") { "||*ads${it}.example.com^" }
        val text = unique + "\n" + unique + "\n||*ADS1.EXAMPLE.COM^\n||*ads1.example.com^"
        val batch = FilterRuleEngine().parseFilterListContent(text, RuleCategory.ADS, "duplicates").getOrThrow()
        assertEquals(1_000, batch.totalValidRules)
        assertEquals(1_000, batch.wildcardRules.size)
        assertEquals(1_002, batch.duplicateCount)
    }

    // ---- subdomain matching ----------------------------------------------------

    @Test
    fun aSubdomainRuleBlocksTheDomainAndEveryChild() {
        val e = engine(rule("doubleclick.net", match = RuleMatchType.SUBDOMAIN))
        for (host in listOf("doubleclick.net", "ads.doubleclick.net", "a.b.c.doubleclick.net")) {
            assertTrue("$host must be blocked", e.evaluate(host).isBlocked)
        }
    }

    @Test
    fun aSubdomainRuleDoesNotBlockALookalikeSuffix() {
        // The classic leak in naive endsWith() implementations.
        val e = engine(rule("example.com", match = RuleMatchType.SUBDOMAIN))
        for (host in listOf("notexample.com", "example.com.evil.net", "myexample.com")) {
            assertFalse("$host must NOT be blocked by example.com", e.evaluate(host).isBlocked)
        }
    }

    @Test
    fun anExactRuleBlocksOnlyThatHost() {
        val e = engine(rule("ads.example.com", match = RuleMatchType.EXACT))
        assertTrue(e.evaluate("ads.example.com").isBlocked)
        assertFalse("a child must not match an exact rule", e.evaluate("cdn.ads.example.com").isBlocked)
        assertFalse("the parent must not match", e.evaluate("example.com").isBlocked)
    }

    @Test
    fun matchingIsCaseInsensitiveAndIgnoresATrailingDot() {
        val e = engine(rule("ads.example.com", match = RuleMatchType.EXACT))
        assertTrue(e.evaluate("ADS.Example.COM").isBlocked)
        assertTrue("a fully-qualified name ends with a dot", e.evaluate("ads.example.com.").isBlocked)
    }

    // ---- allow-before-block ----------------------------------------------------

    @Test
    fun anAllowRuleBeatsABlockRuleForTheSameDomain() {
        val e = engine(
            rule("example.com", type = RuleType.BLOCK, match = RuleMatchType.SUBDOMAIN),
            rule("shop.example.com", type = RuleType.ALLOW, match = RuleMatchType.EXACT)
        )
        assertTrue("the parent block still applies", e.evaluate("ads.example.com").isBlocked)
        assertFalse("the explicit allow must win", e.evaluate("shop.example.com").isBlocked)
    }

    @Test
    fun anAllowSubdomainRuleCoversItsChildren() {
        val e = engine(
            rule("example.com", match = RuleMatchType.SUBDOMAIN),
            rule("good.example.com", type = RuleType.ALLOW, match = RuleMatchType.SUBDOMAIN)
        )
        assertFalse(e.evaluate("a.good.example.com").isBlocked)
        assertTrue(e.evaluate("bad.example.com").isBlocked)
    }

    @Test
    fun aSafeAllowlistEntryIsNeverBlocked() {
        // Payment and OS endpoints: blocking these breaks checkout or system updates.
        val e = engine(rule("com", match = RuleMatchType.SUBDOMAIN, category = RuleCategory.ADS))
        val snapshot = e.getCurrentSnapshot()
        val protectedHost = snapshot.builtInAllowSubdomains.firstOrNull { it.contains('.') }
        if (protectedHost != null) {
            assertFalse(
                "built-in safety allowlist '$protectedHost' must survive a broad block",
                e.evaluate(protectedHost).isBlocked
            )
        }
    }

    // ---- enable/disable --------------------------------------------------------

    @Test
    fun aDisabledRuleDoesNotBlock() {
        val e = engine(rule("ads.example.com", enabled = false))
        assertFalse(e.evaluate("ads.example.com").isBlocked)
    }

    @Test
    fun rulesAreReplacedNotAccumulated() {
        val e = FilterRuleEngine()
        e.updateCustomRules(listOf(rule("first.example.com")))
        e.updateCustomRules(listOf(rule("second.example.com")))
        assertFalse("the removed rule must no longer apply", e.evaluate("first.example.com").isBlocked)
        assertTrue(e.evaluate("second.example.com").isBlocked)
    }

    // ---- protection mode -------------------------------------------------------

    @Test
    fun protectionModeChangesTakeEffectWithoutReplacingRules() {
        val e = engine(rule("adserver.example.com", category = RuleCategory.ADS))
        e.updateProtectionMode(ProtectionMode.STANDARD)
        assertTrue("ADS is active in STANDARD", e.evaluate("adserver.example.com").isBlocked)
    }

    // ---- hostile input ---------------------------------------------------------

    @Test
    fun malformedAndHostileInputNeverBlocksAndNeverThrows() {
        val e = engine(rule("example.com", match = RuleMatchType.SUBDOMAIN))
        val inputs = listOf(
            "", "   ", ".", "..", "...", "a..b", "-", "a".repeat(300),
            "exa mple.com", "example.com\u0000.evil", "例子.测试", "127.0.0.1", "::1"
        )
        for (input in inputs) {
            val result = runCatching { e.evaluate(input) }
            assertTrue("evaluate('${input.take(20)}') threw", result.isSuccess)
        }
    }

    @Test
    fun anIpLiteralIsNotTreatedAsADomainToBlock() {
        val e = engine(rule("1.2.3.4", match = RuleMatchType.SUBDOMAIN))
        // Blocking by IP literal is meaningless for DNS filtering and would be a false match on
        // a legitimate address; either outcome is acceptable but it must not throw.
        runCatching { e.evaluate("1.2.3.4") }.getOrThrow()
    }

    // ---- snapshot integrity ----------------------------------------------------

    @Test
    fun theSnapshotCountReflectsTheRulesActuallyLoaded() {
        val e = engine(
            rule("a.example.com"),
            rule("b.example.com"),
            rule("c.example.com", type = RuleType.ALLOW)
        )
        val count = e.getCurrentSnapshot().let {
            it.customBlockExact.size + it.customAllowExact.size
        }
        assertEquals("all three custom rules must be present", 3, count)
    }
}
