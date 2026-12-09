package com.adshield.pro.core

import com.adshield.pro.core.presentation.LocalizationGlossary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-16 / EV-029 - a Filipino UI is only shippable if it is complete and format-safe. */
class LocalizationGlossaryTest {

    private fun fullTranslations() = LocalizationGlossary.TERMS.associate { it.key to it.filipino }

    @Test
    fun reviewedGlossaryHasNoDuplicateKeys() {
        val keys = LocalizationGlossary.TERMS.map { it.key }
        assertEquals(keys.size, keys.distinct().size)
        assertTrue(LocalizationGlossary.TERMS.all { it.english.isNotBlank() && it.filipino.isNotBlank() })
    }

    @Test
    fun lookupWorksForFilipinoOnly() {
        assertEquals("Naka-on ang proteksyon", LocalizationGlossary.translate("protection_on"))
        assertEquals("Naka-on ang proteksyon", LocalizationGlossary.translate("protection_on", "fil-PH"))
        assertNull(LocalizationGlossary.translate("protection_on", "en"))
        assertNull(LocalizationGlossary.translate("does_not_exist"))
    }

    @Test
    fun completeTranslationScoresOneHundred() {
        val coverage = LocalizationGlossary.audit("fil", fullTranslations())
        assertTrue(coverage.complete)
        assertEquals(100.0, coverage.percent, 0.0001)
        assertEquals(coverage.totalKeys, coverage.translated)
    }

    @Test
    fun missingAndEmptyStringsAreReported() {
        val partial = fullTranslations().toMutableMap()
        partial.remove("settings")
        partial["battery"] = "  "
        val coverage = LocalizationGlossary.audit("fil", partial)
        assertFalse(coverage.complete)
        assertEquals(listOf("settings"), coverage.missingKeys)
        assertEquals(listOf("battery"), coverage.emptyTranslations)
        assertTrue(coverage.percent < 100.0)
    }

    @Test
    fun placeholderMismatchIsCaught() {
        val broken = fullTranslations().toMutableMap()
        broken["blocked_count"] = "%2\$d ang naharang"
        val coverage = LocalizationGlossary.audit("fil", broken)
        assertEquals(listOf("blocked_count"), coverage.placeholderMismatches)
        assertTrue(LocalizationGlossary.coverageLine(coverage).contains("placeholder mismatch"))
    }

    @Test
    fun placeholdersAreExtractedAndSorted() {
        assertEquals(listOf("format:1\$d", "named:count"), LocalizationGlossary.placeholders("%1\$d of {count}"))
        assertEquals(
            LocalizationGlossary.placeholders("Allowed %1\$d"),
            LocalizationGlossary.placeholders("Pinayagan %1\$d"),
        )
    }

    @Test
    fun coverageLineIsHumanReadable() {
        val line = LocalizationGlossary.coverageLine(LocalizationGlossary.audit("fil", fullTranslations()))
        assertTrue(line.startsWith("Filipino: "))
        assertTrue(line.contains("100%"))
    }
}
