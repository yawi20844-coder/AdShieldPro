package com.adshield.pro.core

import com.adshield.pro.core.stats.ProtectionDigest
import com.adshield.pro.core.stats.ProtectionDigest.Day
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-04 / EV-017 - the weekly digest must inform, and must refuse to over-claim. */
class ProtectionDigestTest {

    @Test
    fun thinSampleIsReportedAsInsufficient() {
        val digest = ProtectionDigest.build(listOf(Day(1, blocked = 5, allowed = 5)))
        assertTrue(digest.insufficientData)
        assertTrue(digest.headline.contains("Not enough activity"))
        assertTrue(digest.bullets.isEmpty())
    }

    @Test
    fun ratioAndTotalsAreComputed() {
        val digest = ProtectionDigest.build(
            listOf(Day(1, 300, 700), Day(2, 100, 100)),
            minQueries = 10,
        )
        assertEquals(400L, digest.blocked)
        assertEquals(800L, digest.allowed)
        assertEquals(0.3333, digest.blockRatio, 0.001)
        assertFalse(digest.insufficientData)
        assertTrue(digest.headline.contains("blocked 33.3%"))
    }

    @Test
    fun comparisonUsesPreviousPeriod() {
        val digest = ProtectionDigest.build(
            period = listOf(Day(8, 200, 200)),
            previousPeriod = listOf(Day(1, 100, 100)),
            minQueries = 10,
        )
        assertEquals(100.0, digest.changeVsPreviousPercent!!, 0.01)
        assertTrue(digest.bullets.any { it.contains("more than the previous period") })
    }

    @Test
    fun noComparisonWhenPreviousPeriodIsTooSmall() {
        val digest = ProtectionDigest.build(
            period = listOf(Day(8, 200, 200)),
            previousPeriod = listOf(Day(1, 1, 1)),
            minQueries = 10,
        )
        assertNull(digest.changeVsPreviousPercent)
        assertTrue(digest.bullets.any { it.contains("too few queries") })
    }

    @Test
    fun busiestAndQuietestDaysIgnoreEmptyDays() {
        val digest = ProtectionDigest.build(
            listOf(Day(1, 10, 10), Day(2, 0, 0), Day(3, 500, 500)),
            minQueries = 10,
        )
        assertEquals(3L, digest.busiestEpochDay)
        assertEquals(1L, digest.quietestEpochDay)
    }

    @Test
    fun implausibleRatiosAreCalledOut() {
        val low = ProtectionDigest.build(listOf(Day(1, 1, 999)), minQueries = 10)
        assertTrue(low.bullets.any { it.contains("under 5%") })

        val high = ProtectionDigest.build(listOf(Day(1, 900, 100)), minQueries = 10)
        assertTrue(high.bullets.any { it.contains("above 60%") })
    }

    @Test
    fun negativeCountersAreDiscarded() {
        val digest = ProtectionDigest.build(listOf(Day(1, -5, 100), Day(2, 50, 50)), minQueries = 10)
        assertEquals(50L, digest.blocked)
        assertEquals(150L, digest.allowed)
        assertEquals(1, digest.days)
    }

    @Test
    fun notificationLineIsShortAndHonest() {
        val thin = ProtectionDigest.build(listOf(Day(1, 1, 1)))
        assertTrue(ProtectionDigest.notificationLine(thin).contains("Not enough activity"))

        val full = ProtectionDigest.build(
            period = listOf(Day(8, 400, 600)),
            previousPeriod = listOf(Day(1, 200, 300)),
            minQueries = 10,
        )
        val line = ProtectionDigest.notificationLine(full)
        assertTrue(line.contains("400 blocked"))
        assertTrue(line.contains("vs last week"))
        assertTrue(line.contains("up"))
    }
}
