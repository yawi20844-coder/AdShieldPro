package com.adshield.pro.core

import com.adshield.pro.core.intel.BreakageTriage
import com.adshield.pro.core.intel.BreakageTriage.Failure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R20-05 / EV-018 - "this app is broken, what do I allow?" must produce one narrow, ranked answer.
 */
class BreakageTriageTest {

    private val now = 1_800_000_000_000L
    private val minute = 60_000L

    @Test
    fun subdomainsCollapseIntoOneRegistrableDomain() {
        val suggestions = BreakageTriage.analyse(
            listOf(
                Failure("api.shop.example.com", "Shop", 2, now - minute),
                Failure("img.shop.example.com", "Shop", 2, now - minute),
            ),
            now,
        )
        assertEquals(1, suggestions.size)
        assertEquals("example.com", suggestions.single().allowDomain)
        assertEquals(2, suggestions.single().observedHosts.size)
    }

    @Test
    fun multiLabelSuffixesAreNotSplitWrong() {
        assertEquals("example.co.uk", BreakageTriage.registrableDomain("shop.example.co.uk"))
        assertEquals("example.com.ph", BreakageTriage.registrableDomain("www.example.com.ph"))
        assertEquals("example.com", BreakageTriage.registrableDomain("a.b.example.com"))
    }

    @Test
    fun frequentMultiAppFailuresOutrankSingleBlips() {
        val suggestions = BreakageTriage.analyse(
            listOf(
                Failure("cdn.a.example.com", "Game", 2, now - minute),
                Failure("cdn.a.example.com", "Chat", 2, now - minute),
                Failure("cdn.a.example.com", "Game", 2, now - 2 * minute),
                Failure("once.b.example.net", "Chat", 3, now - minute),
            ),
            now,
        )
        assertEquals("example.com", suggestions.first().allowDomain)
        assertEquals("high", suggestions.first().confidence)
        assertEquals("low", suggestions.first { it.allowDomain == "example.net" }.confidence)
    }

    @Test
    fun successfulLookupsAreNotBreakage() {
        assertTrue(BreakageTriage.analyse(listOf(Failure("ok.example.com", "App", 0, now)), now).isEmpty())
    }

    @Test
    fun staleFailuresFallOutsideTheWindow() {
        val old = now - 3 * 24 * 60 * minute
        assertTrue(BreakageTriage.analyse(listOf(Failure("old.example.com", "App", 2, old)), now).isEmpty())
    }

    @Test
    fun junkHostsAreIgnored() {
        val junk = listOf(
            Failure("", "App", 2, now),
            Failure("not a host", "App", 2, now),
            Failure("a/b", "App", 2, now),
        )
        assertTrue(BreakageTriage.analyse(junk, now).isEmpty())
    }

    @Test
    fun rationaleNamesTheResponseCode() {
        val suggestion = BreakageTriage.analyse(
            listOf(Failure("api.example.com", "Bank", 2, now - minute)),
            now,
        ).single()
        assertTrue(suggestion.rationale.contains("SERVFAIL"))
        assertTrue(suggestion.rationale.contains("Bank"))
    }

    @Test
    fun rcodesAreNamedForTheUi() {
        assertEquals("NOERROR", BreakageTriage.rcodeName(0))
        assertEquals("SERVFAIL", BreakageTriage.rcodeName(2))
        assertEquals("NXDOMAIN", BreakageTriage.rcodeName(3))
        assertEquals("REFUSED", BreakageTriage.rcodeName(5))
        assertEquals("RCODE9", BreakageTriage.rcodeName(9))
    }
}
