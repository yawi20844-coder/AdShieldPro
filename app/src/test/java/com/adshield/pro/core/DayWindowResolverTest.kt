package com.adshield.pro.core

import com.adshield.pro.core.time.DayWindowResolver
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R21-F01. The defect being prevented: a day assumed to be 24 hours, a day
 * boundary assumed to be UTC, and a retention cutoff that is off by one.
 */
class DayWindowResolverTest {

    private val berlin = ZoneId.of("Europe/Berlin")
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val utc = ZoneOffset.UTC

    private fun ms(iso: String, zone: ZoneId) = Instant.parse(iso).toEpochMilli().let { it }

    private fun instant(date: LocalDate, hour: Int, zone: ZoneId) =
        date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun theDayKeyIsLocalNotUtc() {
        // 22:30 UTC on 1 June is already 2 June in Kolkata (+5:30).
        val at = Instant.parse("2026-06-01T22:30:00Z").toEpochMilli()
        assertEquals(LocalDate.of(2026, 6, 1), DayWindowResolver.dayKey(at, utc))
        assertEquals(LocalDate.of(2026, 6, 2), DayWindowResolver.dayKey(at, kolkata))
    }

    @Test
    fun anOrdinaryDayIsTwentyFourHours() {
        val w = DayWindowResolver.window(LocalDate.of(2026, 6, 1), berlin)
        assertEquals(24, w.lengthHours)
        assertFalse(w.isTransitionDay)
        assertTrue(DayWindowResolver.warnings(LocalDate.of(2026, 6, 1), berlin).isEmpty())
    }

    @Test
    fun theSpringTransitionDayIsTwentyThreeHours() {
        val w = DayWindowResolver.window(LocalDate.of(2026, 3, 29), berlin)
        assertEquals(23, w.lengthHours)
        assertTrue(w.isTransitionDay)
        assertEquals(23, DayWindowResolver.hourlyBuckets(LocalDate.of(2026, 3, 29), berlin))
    }

    @Test
    fun theAutumnTransitionDayIsTwentyFiveHours() {
        val w = DayWindowResolver.window(LocalDate.of(2026, 10, 25), berlin)
        assertEquals(25, w.lengthHours)
        assertTrue(w.isTransitionDay)
    }

    @Test
    fun aTransitionDayProducesExactlyOneWarning() {
        val warns = DayWindowResolver.warnings(LocalDate.of(2026, 3, 29), berlin)
        assertEquals(1, warns.size)
        assertTrue(warns.single().explanation.contains("23 hours"))
    }

    @Test
    fun windowsAreHalfOpenAndContiguous() {
        val first = DayWindowResolver.window(LocalDate.of(2026, 6, 1), berlin)
        val second = DayWindowResolver.window(LocalDate.of(2026, 6, 2), berlin)
        assertEquals(first.endMs, second.startMs)
        assertTrue(first.contains(first.startMs))
        assertFalse(first.contains(first.endMs))
        assertTrue(second.contains(first.endMs))
    }

    @Test
    fun theMidnightInstantBelongsToTheNewDay() {
        val boundary = DayWindowResolver.window(LocalDate.of(2026, 6, 1), berlin).endMs
        assertEquals(
            LocalDate.of(2026, 6, 2),
            DayWindowResolver.windowFor(boundary, berlin).date
        )
    }

    @Test
    fun halfHourOffsetsAreHandled() {
        val w = DayWindowResolver.window(LocalDate.of(2026, 6, 1), kolkata)
        assertEquals(24, w.lengthHours)
        assertEquals(24, DayWindowResolver.hourlyBuckets(LocalDate.of(2026, 6, 1), kolkata))
    }

    @Test
    fun retentionIsCountedInclusively() {
        val today = LocalDate.of(2026, 6, 10)
        val cutoff = DayWindowResolver.retentionCutoff(today, 7)
        assertEquals(LocalDate.of(2026, 6, 4), cutoff)
        assertTrue(DayWindowResolver.isRetained(today, today, 7))
        assertTrue(DayWindowResolver.isRetained(cutoff, today, 7))
        assertFalse(DayWindowResolver.isRetained(cutoff.minusDays(1), today, 7))
    }

    @Test
    fun retentionIsClampedToTheDocumentedRange() {
        val today = LocalDate.of(2026, 6, 10)
        assertEquals(today, DayWindowResolver.retentionCutoff(today, 0))
        assertEquals(today.minusDays(-0L), DayWindowResolver.retentionCutoff(today, 1))
        assertEquals(today.minusDays(89), DayWindowResolver.retentionCutoff(today, 5_000))
    }

    @Test
    fun weekStartIsConfigurable() {
        val wednesday = LocalDate.of(2026, 6, 3)
        assertEquals(LocalDate.of(2026, 6, 1), DayWindowResolver.weekStart(wednesday))
        assertEquals(LocalDate.of(2026, 5, 31), DayWindowResolver.weekStart(wednesday, DayOfWeek.SUNDAY))
        assertEquals(wednesday, DayWindowResolver.weekStart(wednesday, DayOfWeek.WEDNESDAY))
    }

    @Test
    fun rangesAreInclusiveOrderedAndComplete() {
        val r = DayWindowResolver.range(LocalDate.of(2026, 3, 28), LocalDate.of(2026, 3, 30), berlin)
        assertEquals(listOf(LocalDate.of(2026, 3, 28), LocalDate.of(2026, 3, 29), LocalDate.of(2026, 3, 30)), r.days)
        assertEquals(r.days.sorted(), r.days)
        assertEquals(1, r.warnings.size)
        assertFalse(r.truncated)
    }

    @Test
    fun aBackwardsRangeIsEmpty() {
        val r = DayWindowResolver.range(LocalDate.of(2026, 6, 2), LocalDate.of(2026, 6, 1), berlin)
        assertTrue(r.days.isEmpty())
    }

    @Test
    fun anEnormousRangeIsCappedAndSaysSo() {
        val r = DayWindowResolver.range(LocalDate.of(2000, 1, 1), LocalDate.of(2100, 1, 1), utc)
        assertTrue(r.truncated)
        assertEquals(DayWindowResolver.MAX_RANGE_DAYS, r.days.size)
    }

    @Test
    fun keysRoundTripThroughIsoAndJunkIsRejected() {
        val at = instant(LocalDate.of(2026, 6, 7), 13, berlin)
        val key = DayWindowResolver.dayKeyIso(at, berlin)
        assertEquals("2026-06-07", key)
        assertEquals(LocalDate.of(2026, 6, 7), DayWindowResolver.parseDay(key))
        listOf("", "2026-13-01", "07/06/2026", "today", "2026-06-07T00:00").forEach {
            assertNull("junk key \"$it\" must not parse", DayWindowResolver.parseDay(it))
        }
    }

    @Test
    fun anUnknownZoneFallsBackVisibly() {
        val (zone, warning) = DayWindowResolver.zone("Mars/Olympus")
        assertEquals(ZoneOffset.UTC, zone)
        assertTrue(warning!!.explanation.contains("unknown"))
        val (ok, none) = DayWindowResolver.zone("Europe/Berlin")
        assertEquals(berlin, ok)
        assertNull(none)
    }

    @Test
    fun leapDaysAreOrdinaryDays() {
        val w = DayWindowResolver.window(LocalDate.of(2028, 2, 29), berlin)
        assertEquals(24, w.lengthHours)
        assertEquals(LocalDate.of(2028, 3, 1), DayWindowResolver.retentionCutoff(LocalDate.of(2028, 3, 7), 7))
    }

    @Test
    fun theDescriptionNamesTheBoundsAndLength() {
        val text = DayWindowResolver.describe(DayWindowResolver.window(LocalDate.of(2026, 10, 25), berlin))
        assertTrue(text.contains("2026-10-25"))
        assertTrue(text.contains("25h"))
        assertTrue(text.contains("clock change"))
    }

    @Test
    fun resolutionIsDeterministicAndUsesNoClock() {
        val date = LocalDate.of(2026, 6, 1)
        assertEquals(
            DayWindowResolver.window(date, berlin),
            DayWindowResolver.window(date, berlin)
        )
        // A fixed instant always resolves to the same key, no matter when it is asked.
        val at = 1_780_000_000_000L
        assertEquals(DayWindowResolver.dayKey(at, berlin), DayWindowResolver.dayKey(at, berlin))
    }
}
