package com.adshield.pro.core

import com.adshield.pro.core.storage.LogWritePolicy
import com.adshield.pro.core.storage.LogWritePolicy.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for finding F-03: the query log was bounded only by age, so a busy device wrote
 * tens of thousands of rows a day, most of them repeats of the same name.
 */
class LogWritePolicyTest {

    private fun policy(
        allowedPerMinute: Int = 3,
        priorityPerMinute: Int = 5,
        dedupeWindowMs: Long = 30_000L,
        maxTracked: Int = 64
    ) = LogWritePolicy(allowedPerMinute, priorityPerMinute, dedupeWindowMs, maxTracked)

    @Test
    fun theFirstQueryForANameIsStored() {
        val p = policy()
        val d = p.decide("example.com", blocked = false, securityRelevant = false, nowMs = 1_000L)
        assertEquals(Verdict.PERSIST, d.verdict)
        assertFalse("one stored row means the log is still complete", d.logIsIncomplete)
        assertEquals(1L, p.counters().persisted)
    }

    @Test
    fun aRepeatInsideTheWindowIsFoldedRatherThanWrittenAgain() {
        val p = policy()
        p.decide("ads.example.com", blocked = true, securityRelevant = false, nowMs = 0L)
        repeat(39) {
            val d = p.decide("ads.example.com", blocked = true, securityRelevant = false, nowMs = 100L + it)
            assertEquals(Verdict.FOLDED_REPEAT, d.verdict)
        }
        val c = p.counters()
        assertEquals("exactly one row for forty identical lookups", 1L, c.persisted)
        assertEquals(39L, c.foldedRepeats)
        assertTrue("the UI must be told the list is not exhaustive", !c.isComplete)
        assertTrue(c.footnote().contains("folded"))
    }

    @Test
    fun aRepeatAfterTheWindowIsStoredAgain() {
        val p = policy(dedupeWindowMs = 1_000L)
        p.decide("a.example", blocked = true, securityRelevant = false, nowMs = 0L)
        val later = p.decide("a.example", blocked = true, securityRelevant = false, nowMs = 1_500L)
        assertEquals(Verdict.PERSIST, later.verdict)
        assertEquals(2L, p.counters().persisted)
    }

    @Test
    fun blockedAndAllowedForTheSameNameAreDifferentRows() {
        val p = policy()
        assertEquals(Verdict.PERSIST, p.decide("x.example", blocked = true, securityRelevant = false, nowMs = 0L).verdict)
        assertEquals(
            "an allow after a block must be recorded, not folded into the block",
            Verdict.PERSIST,
            p.decide("x.example", blocked = false, securityRelevant = false, nowMs = 1L).verdict
        )
    }

    @Test
    fun theAllowedCeilingSuppressesAllowedRowsButNeverPriorityRows() {
        val p = policy(allowedPerMinute = 2, priorityPerMinute = 5)
        assertEquals(Verdict.PERSIST, p.decide("a.example", false, false, 0L).verdict)
        assertEquals(Verdict.PERSIST, p.decide("b.example", false, false, 1L).verdict)
        assertEquals(Verdict.SUPPRESSED_RATE, p.decide("c.example", false, false, 2L).verdict)
        // Blocked rows still get through in the same window.
        assertEquals(Verdict.PERSIST, p.decide("tracker.example", true, false, 3L).verdict)
        val d = p.decide("c.example", false, false, 2_000L)
        assertEquals(Verdict.SUPPRESSED_RATE, d.verdict)
        assertEquals("both suppressed attempts are counted, so the footnote stays honest", 2L, p.counters().suppressed)
        val footnote = p.counters().footnote()
        assertTrue("the footnote must disclose sampling: $footnote", footnote.contains("not listed"))
        assertTrue("and it must say the skipped rows were still counted: $footnote", footnote.contains("counted"))
    }

    @Test
    fun securityRelevantNamesArePriorityRows() {
        val p = policy(allowedPerMinute = 1, priorityPerMinute = 5)
        p.decide("a.example", false, false, 0L)      // consumes the only allowed slot
        val flagged = p.decide("paypa1.example", blocked = false, securityRelevant = true, nowMs = 1L)
        assertEquals(
            "a flagged name must not be silently sampled away",
            Verdict.PERSIST,
            flagged.verdict
        )
        assertTrue(flagged.priority)
    }

    @Test
    fun thePriorityCeilingStopsADistinctNameStorm() {
        val p = policy(allowedPerMinute = 10, priorityPerMinute = 3, dedupeWindowMs = 1L)
        var persisted = 0
        var suppressed = 0
        repeat(50) { i ->
            when (p.decide("d$i.dga.example", true, false, i * 10L).verdict) {
                Verdict.PERSIST -> persisted++
                Verdict.SUPPRESSED_RATE -> suppressed++
                Verdict.FOLDED_REPEAT -> Unit
            }
        }
        assertEquals("ceiling must hold for 50 distinct blocked names", 3, persisted)
        assertEquals(47, suppressed)
        assertEquals(47L, p.counters().suppressed)
    }

    @Test
    fun countsRollOverOnANewMinuteButDeduplicationKeepsItsOwnWindow() {
        val p = policy(allowedPerMinute = 1, priorityPerMinute = 1, dedupeWindowMs = 5_000L)
        assertEquals(Verdict.PERSIST, p.decide("a.example", false, false, 0L).verdict)
        assertEquals(Verdict.SUPPRESSED_RATE, p.decide("b.example", false, false, 1_000L).verdict)
        assertEquals(Verdict.PERSIST, p.decide("b.example", false, false, 61_000L).verdict)
        // Same name inside the dedupe window is still folded even across a minute boundary.
        assertEquals(Verdict.FOLDED_REPEAT, p.decide("b.example", false, false, 62_000L).verdict)
    }

    @Test
    fun aBackwardsClockDoesNotLiftTheCeiling() {
        val p = policy(allowedPerMinute = 1, priorityPerMinute = 1, dedupeWindowMs = 1L)
        assertEquals(Verdict.PERSIST, p.decide("a.example", false, false, 100_000L).verdict)
        // Time moves backwards (NTP correction / user change): the window restarts, never widens.
        assertEquals(Verdict.PERSIST, p.decide("b.example", false, false, 1_000L).verdict)
        assertEquals(Verdict.SUPPRESSED_RATE, p.decide("c.example", false, false, 1_001L).verdict)
    }

    @Test
    fun theDedupeMapIsBoundedUnderAStormOfDistinctNames() {
        val p = policy(allowedPerMinute = 1_000, priorityPerMinute = 1_000, dedupeWindowMs = 30_000L, maxTracked = 16)
        repeat(500) { i -> p.decide("n$i.example", false, false, 0L) }
        // Nothing above asserted the map directly; the observable guarantee is that it kept working
        // and kept storing: a bounded map must not corrupt counters or throw.
        assertEquals(500L, p.counters().persisted)
        assertEquals(Verdict.PERSIST, p.decide("fresh.example", false, false, 1L).verdict)
    }

    @Test
    fun resetWindowKeepsTheCumulativeFootnoteHonest() {
        val p = policy(allowedPerMinute = 1, priorityPerMinute = 1)
        p.decide("a.example", false, false, 0L)
        p.decide("a.example", false, false, 1L)
        assertEquals(Verdict.SUPPRESSED_RATE, p.decide("b.example", false, false, 2L).verdict)
        p.resetWindow()
        assertEquals("window reset must clear the ceiling", Verdict.PERSIST, p.decide("b.example", false, false, 3L).verdict)
        assertEquals("but it must not erase what was already skipped", 1L, p.counters().suppressed)
        p.resetAll()
        assertEquals(0L, p.counters().suppressed)
        assertEquals(0L, p.counters().persisted)
        assertTrue(p.counters().isComplete)
    }

    @Test
    fun invalidConstructionFailsLoudly() {
        var threw = false
        try {
            LogWritePolicy(allowedRowsPerMinute = 0)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
