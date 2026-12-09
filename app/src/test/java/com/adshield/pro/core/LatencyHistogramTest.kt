package com.adshield.pro.core

import com.adshield.pro.core.perf.LatencyHistogram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R07-F01. The property that matters: reported percentiles may over-estimate a
 * bucket's contents but must never under-estimate them, and must never be reported at all below the
 * sample gate.
 */
class LatencyHistogramTest {

    private fun histogram(
        minSamples: Int = 10,
        warmUp: Int = 0,
        windowMs: Long = 60_000L
    ) = LatencyHistogram(bucketCount = 40, windowMs = windowMs, minSamplesForPercentiles = minSamples, warmUpSamples = warmUp)

    @Test
    fun samplesAreCountedAndPercentilesReportedAboveTheGate() {
        val h = histogram(minSamples = 10)
        repeat(100) { h.record(1_000L, 0L) }
        val s = h.snapshot(0L)
        assertTrue(s.hasEnoughSamples)
        assertEquals(100L, s.lifetimeSamples)
        // 1,000 µs sits in the bucket 512..1023, whose upper bound is reported.
        assertEquals(1_023L, s.p50Us)
        assertEquals(100L, s.windowSamples)
    }

    @Test
    fun percentilesAreMonotonicAndNeverBelowTheTrueValue() {
        val h = histogram(minSamples = 10)
        // A realistic spread: fast local decisions plus a tail.
        repeat(90) { h.record(500L, 0L) }
        repeat(9) { h.record(20_000L, 0L) }
        h.record(200_000L, 0L)
        val s = h.snapshot(0L)
        assertTrue("p50 ${s.p50Us} ≤ p90 ${s.p90Us}", s.p50Us!! <= s.p90Us!!)
        assertTrue("p90 ≤ p95", s.p90Us!! <= s.p95Us!!)
        assertTrue("p95 ≤ p99", s.p95Us!! <= s.p99Us!!)
        assertTrue("p99 ≤ max", s.p99Us!! <= s.maxUs)
        // With 100 samples the 99th percentile is the 99th smallest value (20,000 µs); only the
        // maximum covers the single 200,000 µs outlier. Asserting otherwise would be a misconception.
        assertTrue("p99 must cover the 99th sample: ${s.p99Us}", s.p99Us!! >= 20_000L)
        assertTrue("only max covers the outlier", s.p99Us!! < 200_000L)
        assertEquals(200_000L, s.maxUs)
    }

    @Test
    fun belowTheGateNoPercentilesAreInvented() {
        val h = histogram(minSamples = 50)
        repeat(20) { h.record(1_000L, 0L) }
        val s = h.snapshot(0L)
        assertFalse(s.hasEnoughSamples)
        assertNull(s.p50Us)
        assertNull(s.p99Us)
        assertNull(s.meanUs)
        assertTrue("the description must explain the refusal", s.describe().contains("insufficient samples"))
    }

    @Test
    fun warmUpSamplesAreCountedButExcluded() {
        val h = histogram(minSamples = 5, warmUp = 20)
        // Twenty slow warm-up samples that would ruin the p99 if they were included.
        repeat(20) { h.record(5_000_000L, 0L) }
        repeat(100) { h.record(300L, 0L) }
        val s = h.snapshot(0L)
        assertEquals("warm-up must be visible", 20L, s.warmUpExcluded)
        assertEquals(100L, s.lifetimeSamples)
        assertTrue("warm-up must not pollute the tail: p99=${s.p99Us}", s.p99Us!! < 1_000L)
        assertEquals(300L, s.maxUs)
        assertTrue(s.describe().contains("warm-up samples excluded: 20"))
    }

    @Test
    fun theWindowRotatesWhileLifetimeTotalsSurvive() {
        val h = histogram(minSamples = 5, windowMs = 1_000L)
        repeat(50) { h.record(1_000L, 0L) }
        assertEquals(50L, h.snapshot(0L).windowSamples)

        repeat(50) { h.record(2_000L, 1_500L) }
        val s = h.snapshot(1_500L)
        assertEquals("lifetime keeps accumulating", 100L, s.lifetimeSamples)
        assertEquals("the window only holds the new minute", 50L, s.windowSamples)

        val quiet = h.snapshot(10_000L)
        assertEquals(100L, quiet.lifetimeSamples)
        assertEquals("a quiet window reports zero rather than stale samples", 0L, quiet.windowSamples)
    }

    @Test
    fun aBackwardsClockRotatesTheWindowInsteadOfWideningIt() {
        val h = histogram(minSamples = 1, windowMs = 1_000L)
        h.record(100L, 100_000L)
        h.record(100L, 1_000L)
        assertEquals(2L, h.snapshot(1_000L).lifetimeSamples)
        assertEquals("the clock jump reset the window", 1L, h.snapshot(1_000L).windowSamples)
    }

    @Test
    fun negativeAndZeroDurationsAreClampedInsteadOfCorruptingTheDistribution() {
        val h = histogram(minSamples = 1)
        h.record(-5L, 0L)
        h.record(0L, 0L)
        h.record(1L, 0L)
        val s = h.snapshot(0L)
        assertEquals(3L, s.lifetimeSamples)
        assertEquals("the smallest bucket's upper bound", 1L, s.p50Us)
        assertEquals("the maximum reflects the clamped 1 µs sample", 1L, s.maxUs)
    }

    @Test
    fun veryLargeDurationsAreClampedButTheTrueMaximumIsRetained() {
        val h = histogram(minSamples = 1)
        h.record(Long.MAX_VALUE, 0L)
        val s = h.snapshot(0L)
        assertEquals(Long.MAX_VALUE, s.maxUs)
        assertTrue("the percentile must remain a finite bucket bound", s.p99Us!! > 0L)
    }

    @Test
    fun meanIsReportedOnlyWithEnoughSamplesAndMatchesTheArithmetic() {
        val h = histogram(minSamples = 4)
        repeat(4) { h.record(1_000L, 0L) }
        assertEquals(1_000L, h.snapshot(0L).meanUs)
        repeat(2) { h.record(2_000L, 0L) }
        assertEquals(1_333L, h.snapshot(0L).meanUs)
    }

    @Test
    fun resetClearsEverythingAndResetWindowKeepsLifetime() {
        val h = histogram(minSamples = 1, warmUp = 2)
        h.record(10L, 0L)
        h.record(10L, 0L)
        repeat(5) { h.record(10L, 0L) }
        h.resetWindow(1L)
        val afterWindow = h.snapshot(1L)
        assertEquals("lifetime survives a window reset", 5L, afterWindow.lifetimeSamples)
        assertEquals(0L, afterWindow.windowSamples)
        assertEquals("warm-up state survives too", 2L, afterWindow.warmUpExcluded)

        h.reset()
        val afterAll = h.snapshot(2L)
        assertEquals(0L, afterAll.lifetimeSamples)
        assertEquals(0L, afterAll.warmUpExcluded)
        assertNull(afterAll.p50Us)
    }

    @Test
    fun theDescriptionNeverHidesTheResolutionLimit() {
        val h = histogram(minSamples = 1)
        repeat(10) { h.record(100L, 0L) }
        val text = h.snapshot(0L).describe()
        assertTrue("must state that values are bucket upper bounds: $text", text.contains("bucket upper bounds"))
        assertTrue(text.contains("p95="))
    }

    @Test
    fun concurrentRecordingKeepsAnExactCount() {
        val h = histogram(minSamples = 1000)
        val threads = (1..4).map { index ->
            Thread {
                repeat(2_500) { h.record(100L + index, 0L) }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(10_000L, h.snapshot(0L).lifetimeSamples)
    }

    @Test
    fun invalidConfigurationIsRejected() {
        var threw = false
        try {
            LatencyHistogram(bucketCount = 4)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
