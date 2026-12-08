package com.adshield.pro.core

import com.adshield.pro.core.intel.TyposquatEngine
import com.adshield.pro.core.intel.TyposquatEngine.Technique
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for lookalike-domain detection.
 *
 * Three defects these pin, all found by probing analyze() rather than by reading it:
 *
 * 1. Digit-forged brands were invisible. `regSkeleton` was computed as
 *    `Homoglyph.skeleton(regUnicode)`, i.e. the WHOLE registrable domain, so for "g00gle.com"
 *    it evaluated to "google.com" - a value that can never equal a brand name. It was
 *    consequently never read. Pure-ASCII digit forgeries ("g00gle", "micros0ft", "faceb00k")
 *    were reported as clean.
 *
 * 2. "pay--pal.com" was classified HYPHENATION. Doubling the brand's own character (the 'p') is
 *    a repetition forgery; inserting a single separator into "paypal" is hyphenation. Collapsing
 *    both into one label hid which one the operator was looking at.
 *
 * 3. A brand whose own name contains a digit must not be compared against its own renamed
 *    skeleton - that would accuse the brand's real customers.
 */
class TyposquatEngineTest {

    private fun techniques(host: String, knownOfficial: Set<String> = emptySet()) =
        TyposquatEngine.analyze(host, knownOfficial).map { it.technique }.toSet()

    @Test
    fun digitForgedBrandsAreDetected() {
        // Each of these is a pure-ASCII name that only differs from the brand by digits that
        // look like letters. None of them were detected before the fix.
        assertTrue("g00gle.com must be flagged", techniques("g00gle.com").isNotEmpty())
        assertTrue("micros0ft.com must be flagged", techniques("micros0ft.com").isNotEmpty())
        assertTrue("faceb00k.com must be flagged", techniques("faceb00k.com").isNotEmpty())
        assertTrue("netfl1x.com must be flagged", techniques("netfl1x.com").isNotEmpty())
    }

    @Test
    fun digitForgeryIsReportedAsHomoglyphNotAsATypo() {
        // A digit standing in for a letter is a rendering forgery, so the evidence shown to the
        // user must name that technique rather than "typo".
        assertTrue(
            "g00gle is a homoglyph substitution",
            Technique.HOMOGLYPH in techniques("g00gle.com")
        )
    }

    @Test
    fun aBrandWhoseRealNameHasDigitsIsNotSelfAccused() {
        // "1password" skeletons to "lpassword"; the comparison must not be made at all.
        assertTrue(
            "the brand's own domain must stay clean",
            TyposquatEngine.analyze("1password.com").isEmpty()
        )
        val official = TyposquatEngine.PROTECTED_BRANDS.firstOrNull { it.name == "1password" }
        if (official != null) {
            assertTrue(
                "an official domain of a digit-bearing brand must stay clean",
                TyposquatEngine.analyze(official.officialDomains.first()).isEmpty()
            )
        }
    }

    @Test
    fun doubledSeparatorIsRepetitionNotHyphenation() {
        // pay--pal.com repeats the brand's own 'p' with separators; pay-pal.com inserts one.
        assertTrue("pay--pal.com is a repetition", Technique.TYPO_REPETITION in techniques("pay--pal.com"))
        assertTrue("pay-pal.com is hyphenation-free lookalike", techniques("pay-pal.com").isNotEmpty())
        assertFalse(
            "a doubled separator must not be labelled hyphenation",
            Technique.HYPHENATION in techniques("pay--pal.com")
        )
    }

    @Test
    fun genuineHyphenationIsStillHyphenation() {
        assertTrue(
            "single separator is hyphenation",
            Technique.HYPHENATION in techniques("pay_pal.com")
        )
        // The underscore variant must not be mistaken for a doubled separator.
        assertFalse(
            "a single underscore is not a doubled separator",
            Technique.TYPO_REPETITION in techniques("pay_pal.com")
        )
    }

    @Test
    fun officialDomainsAndTheirSubdomainsStayClean() {
        assertTrue(TyposquatEngine.analyze("google.com").isEmpty())
        assertTrue(TyposquatEngine.analyze("www.google.com").isEmpty())
        assertTrue(TyposquatEngine.analyze("login.paypal.com").isEmpty())
        assertTrue(TyposquatEngine.analyze("accounts.google.com").isEmpty())
    }

    @Test
    fun ipLiteralsAndEmptyInputsAreSkipped() {
        assertTrue("an IP has no brand to squat", TyposquatEngine.analyze("192.168.1.1").isEmpty())
        assertTrue(TyposquatEngine.analyze("").isEmpty())
        assertTrue(TyposquatEngine.analyze("   ").isEmpty())
    }

    @Test
    fun unrelatedDomainsStayClean() {
        assertTrue(TyposquatEngine.analyze("example.org").isEmpty())
        assertTrue(TyposquatEngine.analyze("wikipedia.org").isEmpty())
        // A short brand must not fire on an unrelated name merely sharing letters.
        assertTrue("'maya' must not flag 'mayacare'", TyposquatEngine.analyze("mayacare.com").isEmpty())
    }

    @Test
    fun operatorTrustedDomainsAreNeverFlagged() {
        assertTrue(
            TyposquatEngine.analyze("paypa1.myshop.com", setOf("myshop.com")).isEmpty()
        )
        // ...but the trust set must not leak to other domains.
        assertTrue(
            TyposquatEngine.analyze("paypa1.othershop.com", setOf("myshop.com")).isNotEmpty()
        )
    }

    @Test
    fun combosquatNeedsBothABrandTokenAndALureToken() {
        assertTrue(Technique.COMBO_SQUAT in techniques("paypal-support.com"))
        assertTrue(Technique.COMBO_SQUAT in techniques("secure-paypal.com"))
        // Brand alone in a subdomain position is a different technique, not combo-squat.
        assertFalse(Technique.COMBO_SQUAT in techniques("paypal.evil.com"))
    }

    @Test
    fun subdomainSquattingIsDetectedWithoutFlaggingRealSubdomains() {
        assertTrue(Technique.SUBDOMAIN_SQUAT in techniques("paypal.evil-host.tk"))
        assertTrue(
            "a brand's own subdomain is not squatting",
            Technique.SUBDOMAIN_SQUAT !in techniques("paypal.com")
        )
    }

    @Test
    fun tldSwapOnlyFiresOnAbuseTlds() {
        assertTrue(Technique.TLD_SWAP in techniques("paypal.tk"))
        // A ccTLD the brand plausibly owns must not be guesswork-flagged.
        assertFalse("paypal.de must not be a TLD-swap verdict", Technique.TLD_SWAP in techniques("paypal.de"))
    }

    @Test
    fun evidenceCarriesTheTechniqueAndStaysProportionate() {
        val results = TyposquatEngine.analyze("paypal-support.com")
        assertTrue(results.isNotEmpty())
        val records = TyposquatEngine.toEvidence(results, "paypal-support.com", 1_700_000_000_000)
        assertEquals(results.size, records.size)
        val first = records.first()
        assertTrue("evidence must name the brand", first.detail.contains("paypal"))
        assertTrue("weight must be a real probability-like score", first.weight in 0.0..1.0)
        assertEquals("paypal-support.com", first.subject)
    }

    @Test
    fun shingleSimilarityIsSymmetricAndBounded() {
        val a = TyposquatEngine.shingleSimilarity("google.com", "google.net")
        val b = TyposquatEngine.shingleSimilarity("google.net", "google.com")
        assertEquals(a, b, 1e-9)
        assertTrue(a in 0.0..1.0)
        assertEquals(0.0, TyposquatEngine.shingleSimilarity("a.com", "b.com"), 1e-9)
    }
}
