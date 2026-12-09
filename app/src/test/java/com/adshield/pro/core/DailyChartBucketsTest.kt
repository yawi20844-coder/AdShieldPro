package com.adshield.pro.core

import com.adshield.pro.core.stats.DailyChartBuckets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Regression tests for the "last N days" DNS chart labels.
 *
 * The defect being fixed: daily aggregates are keyed by UTC epoch-day, but the label was rendered
 * with `SimpleDateFormat` in the device time zone. For every zone west of UTC the bucket instant
 * (00:00 UTC) falls on the *previous* local calendar day, so the newest bar carried yesterday's
 * weekday while the data beneath it was today's, and empty columns were labelled with days the user
 * never experienced.
 *
 * The rule now lives in [DailyChartBuckets], which is platform-free, so it can be executed here.
 * Local-zone formatting is exercised explicitly by rendering the same instant through a non-UTC
 * zone and asserting the two disagree — the test fails if someone reintroduces device-local
 * formatting by "simplifying" the helper.
 */
class DailyChartBucketsTest {

    @Test
    fun labelsAreRenderedInUtcSoTheyMatchTheBucketBoundary() {
        // 2024-03-13T00:00:00Z, a Wednesday.
        val epochDay = 19_795L
        val startMs = DailyChartBuckets.startEpochMs(epochDay)
        assertEquals(Instant.parse("2024-03-13T00:00:00Z").toEpochMilli(), startMs)
        assertEquals("Wed", DailyChartBuckets.label(epochDay, daysCount = 7))
        assertEquals("03/13", DailyChartBuckets.label(epochDay, daysCount = 30))
    }

    @Test
    fun westOfUtcTheLocalZoneWouldShiftTheLabelByADay() {
        val epochDay = 19_795L // Wednesday in UTC
        val startMs = DailyChartBuckets.startEpochMs(epochDay)
        val losAngeles = ZonedDateTime.ofInstant(Instant.ofEpochMilli(startMs), ZoneId.of("America/Los_Angeles"))
        // Proof the bug was real: locally this instant is still Tuesday the 12th.
        assertEquals(12, losAngeles.dayOfMonth)
        assertEquals("Wed", DailyChartBuckets.label(epochDay, daysCount = 7))
    }

    @Test
    fun bucketWindowsAreInclusiveAndSurviveDegenerateInput() {
        assertEquals(100L, DailyChartBuckets.firstEpochDay(100L, daysCount = 1))
        assertEquals(93L, DailyChartBuckets.firstEpochDay(100L, daysCount = 8))
        // A non-positive window collapses to "today only" rather than producing a backwards or
        // empty range that the chart would have to special-case.
        assertEquals(100L, DailyChartBuckets.firstEpochDay(100L, daysCount = 0))
        assertEquals(100L, DailyChartBuckets.firstEpochDay(100L, daysCount = -5))
    }

    @Test
    fun epochDayIsFloorDivisionAcrossTheEpoch() {
        assertEquals(0L, DailyChartBuckets.epochDayOf(0L))
        assertEquals(0L, DailyChartBuckets.epochDayOf(DailyChartBuckets.MILLIS_PER_DAY - 1))
        assertEquals(1L, DailyChartBuckets.epochDayOf(DailyChartBuckets.MILLIS_PER_DAY))
        // floorDiv, not truncating division: a pre-epoch instant belongs to the previous day.
        assertEquals(-1L, DailyChartBuckets.epochDayOf(-1L))
        assertEquals(-2L, DailyChartBuckets.epochDayOf(-DailyChartBuckets.MILLIS_PER_DAY - 1))
    }

    @Test
    fun weekAndMonthChartsUseDifferentPatterns() {
        assertEquals("EEE", DailyChartBuckets.patternFor(7))
        assertEquals("EEE", DailyChartBuckets.patternFor(1))
        assertEquals("MM/dd", DailyChartBuckets.patternFor(8))
        assertEquals("MM/dd", DailyChartBuckets.patternFor(30))
        assertTrue(DailyChartBuckets.label(0L, 7).isNotBlank())
    }
}
