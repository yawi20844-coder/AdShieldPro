package com.adshield.pro.core

import com.adshield.pro.core.eval.DetectionMetrics
import com.adshield.pro.core.eval.DetectionMetrics.LabelledSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for detection metrics - the numbers this platform is allowed to quote about
 * itself.
 *
 * Defect pinned: on a single-class dataset the report returned `accuracy = 1.0` in the structured
 * field while a prose note said precision/FPR "cannot be computed honestly". A caller reading the
 * field rather than the note got the misleading value - and a one-class dataset scores 100% for a
 * detector that flags everything, or for one that flags nothing. That is exactly the claim Parts
 * 31/32/42 forbid.
 *
 * Accuracy, and every rate whose denominator does not exist, are now null on a single-class set.
 */
class DetectionMetricsTest {

    private fun balanced() =
        (0 until 100).map { LabelledSample("p$it", label = true, score = 0.9) } +
            (0 until 100).map { LabelledSample("n$it", label = false, score = 0.1) }

    @Test
    fun aPerfectBalancedDetectorScoresPerfectly() {
        val r = DetectionMetrics.evaluate(balanced(), 0.5)
        assertEquals(100, r.counts.tp)
        assertEquals(100, r.counts.tn)
        assertEquals(0, r.counts.fp)
        assertEquals(1.0, r.precision!!, 1e-9)
        assertEquals(1.0, r.recall!!, 1e-9)
        assertEquals(1.0, r.accuracy!!, 1e-9)
    }

    @Test
    fun anInvertedDetectorScoresZeroAccuracy() {
        val inverted = (0 until 100).map { LabelledSample("p$it", true, 0.1) } +
            (0 until 100).map { LabelledSample("n$it", false, 0.9) }
        val r = DetectionMetrics.evaluate(inverted, 0.5)
        assertEquals(0, r.counts.tp)
        assertEquals(0, r.counts.tn)
        assertEquals(0.0, r.accuracy!!, 1e-9)
        assertEquals(0.0, r.precision!!, 1e-9)
    }

    @Test
    fun aPositiveOnlyDatasetCannotClaimAccuracy() {
        val onlyPos = (0 until 100).map { LabelledSample("p$it", true, 0.9) }
        val r = DetectionMetrics.evaluate(onlyPos, 0.5)
        assertNull(
            "a one-class dataset scores 100% for a detector that flags everything",
            r.accuracy
        )
        assertNull("precision has no predicted-negative class to calibrate against", r.precision)
        assertNull("FPR has no real negatives", r.falsePositiveRate)
        assertNull("F1 is meaningless without both classes", r.f1)
        assertNotNull("recall is still computable", r.recall)
        assertTrue(
            "the note must explain why, not merely omit the number",
            r.notes.any { it.contains("withheld") && it.contains("flags everything") }
        )
    }

    @Test
    fun aNegativeOnlyDatasetCannotClaimAccuracy() {
        val onlyNeg = (0 until 100).map { LabelledSample("n$it", false, 0.1) }
        val r = DetectionMetrics.evaluate(onlyNeg, 0.5)
        assertNull("a one-class dataset scores 100% for a detector that flags nothing", r.accuracy)
        assertNull("recall has no real positives", r.recall)
        assertNull("FNR has no real positives", r.falseNegativeRate)
        // All scores are below threshold, so nothing was predicted positive: precision has no
        // denominator and null is the honest answer, not 0.0 or 1.0.
        assertNull("precision has no predicted positives to divide by", r.precision)
        assertTrue(
            "the note must explain why",
            r.notes.any { it.contains("withheld") && it.contains("flags nothing") }
        )
    }

    @Test
    fun aNegativeOnlyDatasetStillComputesPrecisionWhenSomethingWasPredicted() {
        // Every negative scored above threshold: there IS a precision denominator now, and the
        // honest value is 0.0 - not null, and certainly not 1.0.
        val onlyNegHigh = (0 until 100).map { LabelledSample("n$it", false, 0.9) }
        val r = DetectionMetrics.evaluate(onlyNegHigh, 0.5)
        assertEquals(100, r.counts.fp)
        assertEquals(0.0, r.precision!!, 1e-9)
        assertNull("accuracy is still withheld on a one-class set", r.accuracy)
    }

    @Test
    fun theThresholdBoundaryCountsAsAPrediction() {
        val boundary = listOf(
            LabelledSample("a", true, 0.5),
            LabelledSample("b", false, 0.5)
        )
        val r = DetectionMetrics.evaluate(boundary, 0.5)
        assertEquals("score == threshold is a positive prediction", 2, r.counts.tp + r.counts.fp)
        assertEquals(0, r.counts.tn + r.counts.fn)
    }

    @Test
    fun anEmptyDatasetProducesNoRatesAndSaysWhy() {
        val r = DetectionMetrics.evaluate(emptyList(), 0.5)
        assertEquals(0, r.counts.total)
        assertNull(r.accuracy)
        assertNull(r.precision)
        assertNull(r.f1)
        assertTrue("must warn about the sample size", r.notes.any { it.contains("Sample size") })
    }

    @Test
    fun aSmallDatasetIsFlaggedAsNotQuotable() {
        val small = (0 until 10).map { LabelledSample("p$it", true, 0.9) } +
            (0 until 10).map { LabelledSample("n$it", false, 0.1) }
        val r = DetectionMetrics.evaluate(small, 0.5)
        assertNotNull("rates are still computed", r.accuracy)
        assertTrue(
            "but the report must say they are unstable",
            r.notes.any { it.contains("must not be quoted as accuracy") }
        )
    }

    @Test
    fun calibrationIsOnlyReportedAboveTheSampleFloor() {
        // Confidence present, so Brier is computable, but there are too few scored samples for
        // an honest ECE.
        val few = (0 until 20).map { LabelledSample("p$it", true, 0.9, confidence = 0.9) } +
            (0 until 20).map { LabelledSample("n$it", false, 0.1, confidence = 0.1) }
        val r = DetectionMetrics.evaluate(few, 0.5)
        assertNull("ECE must be withheld below the floor", r.expectedCalibrationError)
        assertTrue(
            "must say the floor was not met",
            r.notes.any { it.contains("Calibration ECE") && it.contains("100") }
        )
        assertNotNull("Brier needs no floor", r.brierScore)
    }

    @Test
    fun aReportWithNoConfidenceDataSaysWhyCalibrationIsMissing() {
        // Defect pinned: with no confidence on any sample, Brier and ECE came back null with NO
        // note, so a null ECE was ambiguous - "never attempted" looked identical to "too few
        // samples". A report whose purpose is stating what cannot be claimed must distinguish them.
        val noConfidence = (0 until 100).map { LabelledSample("p$it", true, 0.9) } +
            (0 until 100).map { LabelledSample("n$it", false, 0.1) }
        val r = DetectionMetrics.evaluate(noConfidence, 0.5)
        assertNull(r.brierScore)
        assertNull(r.expectedCalibrationError)
        assertTrue(
            "the absence must be explained, not silent",
            r.notes.any { it.contains("No sample carried a confidence value") }
        )
        // The confusion matrix is still fully usable - only calibration is unavailable.
        assertEquals(200, r.counts.total)
        assertNotNull(r.accuracy)
    }

    @Test
    fun brierScoreMeasuresConfidenceHonestly() {
        // Well-calibrated: confidence 0.9 for positives, 0.1 for negatives.
        val good = (0 until 100).map { LabelledSample("p$it", true, 0.9, confidence = 0.9) } +
            (0 until 100).map { LabelledSample("n$it", false, 0.1, confidence = 0.1) }
        val r = DetectionMetrics.evaluate(good, 0.5)
        assertTrue("a well-calibrated detector has low Brier, was ${r.brierScore}", r.brierScore!! < 0.05)

        val bad = (0 until 100).map { LabelledSample("p$it", true, 0.9, confidence = 0.99) } +
            (0 until 100).map { LabelledSample("n$it", false, 0.1, confidence = 0.99) }
        val rb = DetectionMetrics.evaluate(bad, 0.5)
        assertTrue("an overconfident wrong detector has high Brier", rb.brierScore!! > r.brierScore!!)
    }

    @Test
    fun perGroupPartitionsAndNeverThrowsOnUnknownGroups() {
        val samples = listOf(
            LabelledSample("a", true, 0.9, group = "phish"),
            LabelledSample("b", true, 0.95, group = "phish"),
            LabelledSample("c", false, 0.1, group = "ads"),
            LabelledSample("d", false, 0.05, group = "ads")
        )
        val groups = DetectionMetrics.perGroup(samples, 0.5)
        assertEquals(setOf("phish", "ads"), groups.keys)
        assertTrue(DetectionMetrics.perGroup(emptyList(), 0.5).isEmpty())
    }

    @Test
    fun bestThresholdReturnsAPointInsideTheSweep() {
        val (threshold, report) = DetectionMetrics.bestThresholdF1(balanced(), steps = 10)
        assertTrue("threshold must be in (0,1), was $threshold", threshold > 0.0 && threshold < 1.0)
        assertEquals("the returned report must use that threshold", threshold, report.threshold, 1e-9)
        assertNotNull("a two-class set yields an F1", report.f1)
    }
}
