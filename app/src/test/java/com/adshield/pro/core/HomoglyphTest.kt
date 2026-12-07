package com.adshield.pro.core

import com.adshield.pro.core.intel.Homoglyph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the IDN skeleton used by the typosquat engine.
 *
 * The defect these pin: `skeleton()` folded digits in its FIRST pass while `CONFUSABLES` maps
 * 0->o, 1->l, 3->e, 4->a, 5->s, 7->t. The later "fold digits only when the token is mostly
 * letters" guard therefore counted the substitutes rather than the input, and the guarded pass
 * itself was unreachable. `skeleton("4chan")` returned "achan" and `skeleton("1password")`
 * returned "lpassword": the function documented as keeping those digits did the opposite, and
 * every brand comparison keyed on the skeleton compared against a name the user never typed.
 *
 * The rule now: digits fold only when the token begins with a letter, which separates
 * "g00gle" (interior substitution - a forgery) from "4chan"/"1337" (leading digit - the name).
 */
class HomoglyphTest {

    @Test
    fun aLeadingDigitIsPartOfTheNameAndIsNotFolded() {
        assertEquals("4chan", Homoglyph.skeleton("4chan"))
        assertEquals("1password", Homoglyph.skeleton("1password"))
        assertEquals("1337hax0r", Homoglyph.skeleton("1337hax0r"))
        assertEquals("7zip", Homoglyph.skeleton("7zip"))
    }

    @Test
    fun interiorDigitSubstitutionIsStillFolded() {
        assertEquals("google", Homoglyph.skeleton("g00gle"))
        assertEquals("paypal", Homoglyph.skeleton("paypa1"))
        assertEquals("apple", Homoglyph.skeleton("app1e"))
        assertEquals("microsoft", Homoglyph.skeleton("micr0soft"))
    }

    @Test
    fun cyrillicAndGreekConfusablesFoldToLatin() {
        assertEquals("paypal", Homoglyph.skeleton("p\u0430yp\u0430l")) // Cyrillic a
        assertEquals("apple", Homoglyph.skeleton("\u0430pple"))
        assertEquals("google", Homoglyph.skeleton("g\u03bf\u03bfgle")) // Greek omicron for the o's
        assertEquals("apple", Homoglyph.skeleton("\u03b1pple"))       // Greek alpha
    }

    @Test
    fun aBrandNameWithADigitIsNotAForgeryOfItsLetterForm() {
        // The two names are different sites; a skeleton that conflates them produces a false
        // accusation against a legitimate registration.
        assertFalse(
            "4chan and achan are not the same name",
            Homoglyph.skeleton("4chan") == Homoglyph.skeleton("achan")
        )
        assertFalse(
            "1password and lpassword are not the same name",
            Homoglyph.skeleton("1password") == Homoglyph.skeleton("lpassword")
        )
    }

    @Test
    fun skeletonTextKeepsDigitsSoTypoDistanceStaysHonest() {
        // skeletonText is used for edit distance: "paypa1" must be one edit from "paypal",
        // not zero edits (which would make it indistinguishable).
        assertEquals("paypa1", Homoglyph.skeletonText("paypa1"))
        assertFalse(Homoglyph.skeletonText("paypa1") == Homoglyph.skeletonText("paypal"))
    }

    @Test
    fun nonAsciiAndMixedScriptDetectionStillWork() {
        assertTrue(Homoglyph.containsNonAscii("p\u0430ypal.com"))
        assertFalse(Homoglyph.containsNonAscii("paypal.com"))
        assertTrue(Homoglyph.containsMixedScript("p\u0430ypal"))
        assertFalse("pure ASCII is not mixed script", Homoglyph.containsMixedScript("paypal"))
        assertFalse("pure Cyrillic is not mixed script", Homoglyph.containsMixedScript("\u0440\u0430\u0443"))
    }

    @Test
    fun idnDecodingNeverThrows() {
        assertEquals("paypal.com", Homoglyph.decodeIdnLabel("paypal.com"))
        // Garbage must come back unchanged rather than as an exception.
        assertEquals("xn--not-valid-", Homoglyph.decodeIdnLabel("xn--not-valid-"))
        assertEquals("", Homoglyph.decodeIdnLabel(""))
    }
}
