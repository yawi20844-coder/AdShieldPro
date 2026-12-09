package com.adshield.pro.core

import com.adshield.pro.core.presentation.DateTimeFormatPolicy
import com.adshield.pro.core.presentation.GraphemeText
import com.adshield.pro.core.presentation.LocaleTagNormalizer
import com.adshield.pro.core.presentation.PluralCategory
import com.adshield.pro.core.presentation.PluralFormat
import com.adshield.pro.core.presentation.TextExpansionEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R11-01 … R11-06 - plural rules, tags, expansion, date shape and safe truncation. */
class LocalizationPolicyTest {

    @Test
    fun englishAndFilipinoUseTwoForms() {
        assertEquals(PluralCategory.Category.ONE, PluralCategory.forCount(1, "en"))
        assertEquals(PluralCategory.Category.OTHER, PluralCategory.forCount(0, "en"))
        assertEquals(PluralCategory.Category.OTHER, PluralCategory.forCount(7, "fil-PH"))
        assertFalse(PluralCategory.requiresMultipleForms("ja"))
        assertTrue(PluralCategory.requiresMultipleForms("en"))
    }

    @Test
    fun russianFollowsItsThreeWayRule() {
        assertEquals(PluralCategory.Category.ONE, PluralCategory.forCount(1, "ru"))
        assertEquals(PluralCategory.Category.FEW, PluralCategory.forCount(2, "ru"))
        assertEquals(PluralCategory.Category.FEW, PluralCategory.forCount(24, "ru"))
        assertEquals(PluralCategory.Category.MANY, PluralCategory.forCount(5, "ru"))
        assertEquals(PluralCategory.Category.MANY, PluralCategory.forCount(11, "ru"))
        assertEquals(PluralCategory.Category.ONE, PluralCategory.forCount(21, "ru"))
    }

    @Test
    fun arabicUsesAllSixCategories() {
        assertEquals(PluralCategory.Category.ZERO, PluralCategory.forCount(0, "ar"))
        assertEquals(PluralCategory.Category.ONE, PluralCategory.forCount(1, "ar"))
        assertEquals(PluralCategory.Category.TWO, PluralCategory.forCount(2, "ar"))
        assertEquals(PluralCategory.Category.FEW, PluralCategory.forCount(4, "ar"))
        assertEquals(PluralCategory.Category.MANY, PluralCategory.forCount(11, "ar"))
        assertEquals(PluralCategory.Category.OTHER, PluralCategory.forCount(100, "ar"))
    }

    @Test
    fun cjkAndFrenchHaveTheirOwnShapes() {
        assertEquals(PluralCategory.Category.OTHER, PluralCategory.forCount(1, "ja"))
        assertEquals(PluralCategory.Category.ONE, PluralCategory.forCount(0, "fr"))
        assertEquals(PluralCategory.Category.ONE, PluralCategory.forCount(1, "fr"))
        assertEquals(PluralCategory.Category.OTHER, PluralCategory.forCount(2, "fr"))
    }

    @Test
    fun formattedCountsReadCorrectly() {
        assertEquals("1 ad blocked", PluralFormat.blockedAds(1, "en"))
        assertEquals("1284 ads blocked", PluralFormat.blockedAds(1284, "en"))
        assertEquals("No ads blocked yet", PluralFormat.blockedAds(0, "en"))
        assertEquals("3 ads blocked", PluralFormat.blockedAds(3, "ru"))
        // Russian takes the singular form for 21, so the noun follows the rule, not the digits.
        assertEquals("21 ad blocked", PluralFormat.blockedAds(21, "ru"))
    }

    @Test
    fun missingFormFallsBackInsteadOfRenderingNothing() {
        val onlyOther = PluralFormat.Forms(other = "%d things")
        assertEquals("5 things", PluralFormat.format(5, "ru", onlyOther))
        assertEquals("1 things", PluralFormat.format(1, "en", onlyOther))
    }

    @Test
    fun localeTagsAreCanonicalised() {
        assertEquals("en-US", LocaleTagNormalizer.normalize("en_US").tag)
        assertEquals("de-DE", LocaleTagNormalizer.normalize("DE-de").tag)
        assertEquals("fil-PH", LocaleTagNormalizer.normalize("fil_PH").tag)
        assertEquals(LocaleTagNormalizer.Support.FULL, LocaleTagNormalizer.normalize("fil-PH").support)
        assertEquals("sr-Latn", LocaleTagNormalizer.normalize("b+sr+Latn").tag)
    }

    @Test
    fun unknownLanguagesFallBackToEnglish() {
        val unknown = LocaleTagNormalizer.normalize("xx-QQ")
        assertEquals(LocaleTagNormalizer.Support.FALLBACK, unknown.support)
        assertTrue(unknown.description.contains("English"))
        assertEquals("en", LocaleTagNormalizer.effectiveTag("xx-QQ"))
        assertEquals("en", LocaleTagNormalizer.effectiveTag(null))
        assertEquals("de-DE", LocaleTagNormalizer.effectiveTag("de-DE"))
    }

    @Test
    fun expansionEstimatesMatchKnownGrowth() {
        assertEquals(0.35, TextExpansionEstimator.growthFor("de-AT"), 0.001)
        assertEquals(13, TextExpansionEstimator.estimatedLength(10, "de"))
        assertEquals(7, TextExpansionEstimator.estimatedLength(10, "ja"))
        assertFalse(TextExpansionEstimator.fits("Very long label here", "de", availableWidthDp = 40f, approximateCharWidthDp = 7f))
        assertEquals(
            TextExpansionEstimator.Layout.ABBREVIATE,
            TextExpansionEstimator.layoutFor("Very long label here", "de", availableWidthDp = 40f, charWidthDp = 7f),
        )
    }

    @Test
    fun dateShapeComesFromTheRegion() {
        val us = DateTimeFormatPolicy.forTag("en-US")
        assertEquals(DateTimeFormatPolicy.DateOrder.MONTH_DAY_YEAR, us.order)
        assertEquals(DateTimeFormatPolicy.HourCycle.H12, us.hourCycle)
        assertFalse(us.weekStartsOnMonday)
        assertEquals("1:05 PM", DateTimeFormatPolicy.hourMinute(13, 5, us))
        assertEquals("12:30 AM", DateTimeFormatPolicy.hourMinute(0, 30, us))

        val de = DateTimeFormatPolicy.forTag("de-DE")
        assertEquals(DateTimeFormatPolicy.DateOrder.DAY_MONTH_YEAR, de.order)
        assertEquals(DateTimeFormatPolicy.HourCycle.H24, de.hourCycle)
        assertTrue(de.weekStartsOnMonday)
        assertEquals("13:05", DateTimeFormatPolicy.hourMinute(13, 5, de))
        assertEquals("dd MMM", de.pattern())
    }

    @Test
    fun truncationNeverSplitsACharacter() {
        assertEquals("abc\u2026", GraphemeText.truncate("abcdef", 3))
        assertEquals("abc", GraphemeText.truncate("abc", 10))
        // Emoji are surrogate pairs: two of them is four chars, and must not be cut in half.
        assertEquals("\uD83D\uDE00\uD83D\uDE00\u2026", GraphemeText.truncate("\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00", 2))
        assertEquals(3, GraphemeText.length("\uD83D\uDE00ab"))
    }

    @Test
    fun fittingKeepsCombiningMarksWithTheirBase() {
        val accented = "e\u0301xyz"
        assertEquals("e\u0301\u2026", GraphemeText.fit(accented, 1))
        assertEquals("e\u0301xyz", GraphemeText.fit(accented, 10))
        assertEquals("", GraphemeText.fit(accented, 0))
    }
}
