package com.adshield.pro.core

import com.adshield.pro.core.lists.ListHealthScorecard
import com.adshield.pro.core.lists.ListHealthScorecard.SourceStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-03 / EV-016 - turning list sync counters into a score the user can understand. */
class ListHealthScorecardTest {

    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun stats(
        entries: Int = 5_000,
        duplicates: Int = 10,
        invalid: Int = 5,
        fetchedDaysAgo: Long? = 1,
        error: String? = null,
        enabled: Boolean = true,
    ) = SourceStats(
        name = "EasyList",
        entryCount = entries,
        duplicateCount = duplicates,
        invalidCount = invalid,
        fetchedAtEpochMs = fetchedDaysAgo?.let { now - it * day },
        nowEpochMs = now,
        lastError = error,
        enabled = enabled,
    )

    @Test
    fun freshCleanListScoresAnA() {
        val card = ListHealthScorecard.score(stats(invalid = 0))
        assertTrue("score was ${card.score}", card.score >= 90)
        assertEquals("A", card.grade)
        assertTrue(card.usable)
        assertEquals("List looks healthy.", card.findings.single().message)
    }

    @Test
    fun staleListIsNotUsableAndSaysWhy() {
        val card = ListHealthScorecard.score(stats(fetchedDaysAgo = 60))
        assertFalse(card.usable)
        assertTrue(card.findings.any { it.message.contains("Not refreshed for 60 days") })
    }

    @Test
    fun emptySourceIsAnF() {
        val card = ListHealthScorecard.score(stats(entries = 0))
        assertEquals(0, card.score)
        assertEquals("F", card.grade)
        assertFalse(card.usable)
    }

    @Test
    fun duplicateHeavyListIsPenalised() {
        val card = ListHealthScorecard.score(stats(duplicates = 3_000))
        assertTrue("score was ${card.score}", card.score < 80)
        assertTrue(card.findings.any { it.message.contains("duplicates") })
    }

    @Test
    fun tinyListLooksLikeAPartialDownload() {
        val card = ListHealthScorecard.score(stats(entries = 12, duplicates = 0, invalid = 0))
        assertFalse(card.usable)
        assertTrue(card.findings.any { it.message.contains("partial download") })
    }

    @Test
    fun syncErrorIsSurfacedFirst() {
        val card = ListHealthScorecard.score(stats(error = "HTTP 503"))
        assertTrue(card.findings.first().message.contains("503"))
    }

    @Test
    fun disabledSourceScoresZero() {
        val card = ListHealthScorecard.score(stats(enabled = false))
        assertEquals("OFF", card.grade)
        assertFalse(card.usable)
    }

    @Test
    fun missingRefreshDateIsDisclosed() {
        val card = ListHealthScorecard.score(stats(fetchedDaysAgo = null))
        assertTrue(card.findings.any { it.message.contains("freshness cannot be verified") })
    }

    @Test
    fun summaryNamesTheWeakestSource() {
        val bad = ListHealthScorecard.score(stats(entries = 10, duplicates = 5, invalid = 3, fetchedDaysAgo = 100))
        val good = ListHealthScorecard.score(stats())
        assertTrue(ListHealthScorecard.summarise(listOf(good, bad)).contains("EasyList"))
        assertEquals("No filter sources configured.", ListHealthScorecard.summarise(emptyList()))
    }
}
