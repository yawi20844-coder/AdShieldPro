package com.adshield.pro.core

import com.adshield.pro.core.browser.CosmeticSelectorPolicy
import com.adshield.pro.core.browser.CosmeticSelectorPolicy.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R16-F01. The defect being prevented: a saved selector such as `div` or `*`
 * hides every element on every page the in-app browser opens, and rejections happen silently.
 */
class CosmeticSelectorPolicyTest {

    private fun plan(vararg selectors: String) = CosmeticSelectorPolicy.plan(selectors.toSet())

    @Test
    fun aSpecificClassSelectorIsAccepted() {
        val plan = plan("div.ad-slot")
        assertEquals(listOf("div.ad-slot"), plan.selectors)
        assertTrue(plan.rejected.isEmpty())
        assertTrue(plan.cssRule()!!.startsWith("div.ad-slot { display: none"))
    }

    @Test
    fun anIdSelectorIsAccepted() {
        assertEquals(listOf("#sponsored"), plan("#sponsored").selectors)
    }

    @Test
    fun anAttributeSelectorIsAccepted() {
        assertEquals(listOf("[data-ad-slot]"), plan("[data-ad-slot]").selectors)
    }

    @Test
    fun aBareTypeSelectorIsRejectedAsTooBroad() {
        val rejected = plan("div").rejected.single()
        assertEquals(Reason.TOO_BROAD, rejected.reason)
        assertTrue(rejected.explanation.contains("class"))
        assertTrue(plan("div").selectors.isEmpty())
    }

    @Test
    fun theUniversalSelectorIsRejected() {
        assertEquals(Reason.TOO_BROAD, plan("*").rejected.single().reason)
    }

    @Test
    fun aBareBodySelectorIsRejected() {
        assertEquals(Reason.TOO_BROAD, plan("body").rejected.single().reason)
    }

    @Test
    fun aMultiTypeCompoundWithoutAnyHookIsRejected() {
        assertEquals(Reason.TOO_BROAD, plan("div span").rejected.single().reason)
    }

    @Test
    fun everyInjectionCharacterIsRejected() {
        val forbidden = listOf("<", "'", "\"", "{", "}", ";", "\\")
        forbidden.forEach { char ->
            val result = plan("div.ad$char")
            assertEquals("character $char must be rejected", Reason.INJECTION, result.rejected.single().reason)
        }
    }

    @Test
    fun urlAndAtRulesAreRejected() {
        assertEquals(Reason.INJECTION, plan("div.ad url(http://example.com)").rejected.single().reason)
        assertEquals(Reason.INJECTION, plan("@media div.ad").rejected.single().reason)
    }

    @Test
    fun aControlCharacterIsRejected() {
        // A NUL cannot be normalised away and must never reach the injected literal.
        assertEquals(Reason.INJECTION, plan("div.ad\u0000span").rejected.single().reason)
    }

    @Test
    fun aNewlineIsNormalisedToASpaceRatherThanRejected() {
        // Pasted selectors commonly contain line breaks; collapsing them is lossless for CSS here.
        assertEquals(listOf("div.ad span"), plan("div.ad\nspan").selectors)
    }

    @Test
    fun anOverlongSelectorIsRejected() {
        val long = "div." + "a".repeat(CosmeticSelectorPolicy.MAX_SELECTOR_LENGTH)
        assertEquals(Reason.TOO_LONG, plan(long).rejected.single().reason)
    }

    @Test
    fun emptyAndWhitespaceEntriesAreRejected() {
        assertEquals(Reason.EMPTY, plan("   ").rejected.single().reason)
        assertEquals(Reason.EMPTY, plan("").rejected.single().reason)
    }

    @Test
    fun whitespaceVariantsCollapseToASingleEntry() {
        val plan = CosmeticSelectorPolicy.plan(setOf("div.ad  >  span.msg", "div.ad > span.msg"))
        assertEquals(listOf("div.ad > span.msg"), plan.selectors)
        assertTrue(plan.rejected.isEmpty())
    }

    @Test
    fun caseIsPreservedBecauseClassNamesAreCaseSensitive() {
        val plan = CosmeticSelectorPolicy.plan(setOf("div.AdSlot"))
        assertEquals(listOf("div.AdSlot"), plan.selectors)
    }

    @Test
    fun hasAndRootAreRejectedAsPageWide() {
        assertEquals(Reason.PAGE_WIDE_PSEUDO, plan("div:has(> a)").rejected.single().reason)
        assertEquals(Reason.PAGE_WIDE_PSEUDO, plan(":root").rejected.single().reason)
    }

    @Test
    fun theCountBudgetTruncatesDeterministically() {
        val selectors = (1..10).map { "div.ad-$it" }.toSet()
        val plan = CosmeticSelectorPolicy.plan(selectors, maxSelectors = 4)
        assertEquals(4, plan.selectors.size)
        assertTrue(plan.truncated)
        assertEquals(6, plan.rejected.count { it.reason == Reason.OVER_BUDGET })
        assertEquals(listOf("div.ad-1", "div.ad-10", "div.ad-2", "div.ad-3"), plan.selectors)
        assertTrue(plan.rejected.first { it.reason == Reason.OVER_BUDGET }.explanation.contains("limited to 4"))
    }

    @Test
    fun theByteBudgetTruncatesEvenUnderTheCountCap() {
        val long = "div." + "a".repeat(40)
        val selectors = (1..5).map { "$long-$it" }.toSet()
        val plan = CosmeticSelectorPolicy.plan(selectors, maxSelectors = 50, maxBytes = 100)
        assertTrue(plan.truncated)
        assertTrue(plan.selectorBytes <= 100)
        assertTrue(plan.rejected.any { it.explanation.contains("bytes") })
    }

    @Test
    fun planningIsDeterministicAcrossInputOrder() {
        val selectors = setOf("div.ad", "#promo", "[data-x]", "div", "*")
        val a = CosmeticSelectorPolicy.plan(selectors)
        val b = CosmeticSelectorPolicy.plan(selectors.reversed().toSet())
        assertEquals(a.selectors, b.selectors)
        assertEquals(a.rejected.map { it.selector to it.reason }, b.rejected.map { it.selector to it.reason })
        assertEquals(a.cssRule(), b.cssRule())
    }

    @Test
    fun anEmptySetProducesAnEmptyPlanAndNoCss() {
        val plan = CosmeticSelectorPolicy.plan(emptySet())
        assertTrue(plan.selectors.isEmpty())
        assertNull(plan.cssRule())
        assertEquals(0, plan.selectorBytes)
        assertFalse(plan.truncated)
        assertTrue(plan.summaryForUser().contains("No custom cosmetic selectors"))
    }

    @Test
    fun everyRejectionExplainsItselfAndTheSummaryCountsThem() {
        val plan = plan("div", "*", "div.ad")
        assertTrue(plan.rejected.all { it.explanation.isNotBlank() })
        assertTrue(plan.summaryForUser().contains("1 selector(s) will be applied"))
    }

    @Test
    fun theSerialisedCssCarriesTheHideDeclaration() {
        val plan = plan("div.ad")
        val css = plan.cssRule()!!
        assertTrue(css.endsWith(CosmeticSelectorPolicy.HIDE_DECLARATION))
        assertEquals(css.toByteArray(Charsets.UTF_8).size, plan.bytesIfSerialised())
    }

    @Test
    fun invalidBudgetsAreRejected() {
        var count = false
        try {
            CosmeticSelectorPolicy.plan(setOf("div.ad"), maxSelectors = 0)
        } catch (e: IllegalArgumentException) {
            count = true
        }
        var bytes = false
        try {
            CosmeticSelectorPolicy.plan(setOf("div.ad"), maxBytes = 0)
        } catch (e: IllegalArgumentException) {
            bytes = true
        }
        assertTrue(count)
        assertTrue(bytes)
    }
}
