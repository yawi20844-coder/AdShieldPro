package com.adshield.pro.core.eval

import com.adshield.pro.core.util.NumFormat.fixed

/**
 * Detection-quality measurement.
 *
 * The product rules forbid fabricated percentages, so every number this class emits is
 * computed from a labelled dataset the caller supplies. If the dataset is too small for a
 * metric to mean anything, the metric reports why instead of pretending.
 *
 * Definitions used (stated explicitly so they cannot be quietly redefined):
 *  - TP: positive labelled sample classified positive
 *  - FP: negative labelled sample classified positive  → user-visible false alarm
 *  - FN: positive labelled sample classified negative  → missed detection
 *  - TN: negative labelled sample classified negative
 *  - precision = TP/(TP+FP), recall/sensitivity = TP/(TP+FN)
 *  - specificity = TN/(TN+FP), F1 = harmonic mean of precision and recall
 *  - Brier score = mean((p̂ - y)²) over confidence-scored predictions (lower is better)
 *  - ECE = expected calibration error over confidence bins
 */
object DetectionMetrics {

    data class LabelledSample(
        val id: String,
        val label: Boolean,
        val score: Double,
        /** Optional confidence in the same units as score; used for calibration metrics. */
        val confidence: Double? = null,
        val group: String = "default"
    )

    data class Counts(val tp: Int, val fp: Int, val fn: Int, val tn: Int) {
        val total: Int get() = tp + fp + fn + tn
    }

    data class Report(
        val counts: Counts,
        val threshold: Double,
        val precision: Double?,
        val recall: Double?,
        val specificity: Double?,
        val f1: Double?,
        val falsePositiveRate: Double?,
        val falseNegativeRate: Double?,
        val accuracy: Double?,
        val brierScore: Double?,
        val expectedCalibrationError: Double?,
        val notes: List<String>
    ) {
        fun summaryLine(): String {
            fun pct(v: Double?) = v?.let { "${fixed(it * 100, 1)}%" } ?: "n/a"
            return "n=${counts.total} P=${pct(precision)} R=${pct(recall)} " +
                "FPR=${pct(falsePositiveRate)} FNR=${pct(falseNegativeRate)} F1=${pct(f1)}"
        }
    }

    /**
     * Below this count any rate is noise. Chosen deliberately high: a 24-sample set cannot
     * support an accuracy claim, and the report must say so rather than invite one.
     */
    const val MIN_SAMPLES_FOR_RATE = 100
    const val MIN_SAMPLES_FOR_CALIBRATION = 100

    fun evaluate(
        samples: List<LabelledSample>,
        threshold: Double = 0.5,
        calibrationBins: Int = 10
    ): Report {
        var tp = 0; var fp = 0; var fn = 0; var tn = 0
        val notes = ArrayList<String>()
        val scored = samples.filter { it.confidence != null }

        for (s in samples) {
            val predicted = s.score >= threshold
            when {
                predicted && s.label -> tp++
                predicted && !s.label -> fp++
                !predicted && s.label -> fn++
                else -> tn++
            }
        }
        val counts = Counts(tp, fp, fn, tn)
        if (samples.size < MIN_SAMPLES_FOR_RATE) {
            notes.add("Sample size ${samples.size} < $MIN_SAMPLES_FOR_RATE: rates shown are unstable and must not be quoted as accuracy.")
        }
        // A rate is only meaningful when its denominator exists. Precision needs predicted
        // positives, recall needs real positives, specificity/FPR need real negatives.
        val precision = if (tp + fp > 0) tp.toDouble() / (tp + fp) else null
        val recall = if (tp + fn > 0) tp.toDouble() / (tp + fn) else null
        val specificity = if (tn + fp > 0) tn.toDouble() / (tn + fp) else null
        val f1 = if (precision != null && recall != null && precision + recall > 0) {
            2 * precision * recall / (precision + recall)
        } else null
        val fpr = if (tn + fp > 0) fp.toDouble() / (tn + fp) else null
        val fnr = if (tp + fn > 0) fn.toDouble() / (tp + fn) else null

        // A one-class dataset cannot support any accuracy claim. With only positives, "accuracy"
        // is just the flag rate: predicting everything positive scores 100% while detecting
        // nothing, which is trivially gameable and is exactly the number a calibration report
        // must never hand over. The previous code reported accuracy = 1.0 AND the note saying
        // precision/FPR "cannot be computed honestly" in the same object, so a caller reading the
        // structured field rather than the prose got the misleading value. Accuracy is now null
        // on a single-class dataset, and precision/recall/specificity are nulled too when their
        // class is absent rather than computed from a vacuous denominator.
        val hasPositives = samples.any { it.label }
        val hasNegatives = samples.any { !it.label }
        val singleClass = !(hasPositives && hasNegatives) && samples.isNotEmpty()
        val accuracy = if (samples.isNotEmpty() && !singleClass) {
            (tp + tn).toDouble() / samples.size
        } else null
        if (hasPositives && !hasNegatives) {
            notes.add(
                "Dataset contains only positive samples: precision/FPR cannot be computed honestly, " +
                    "and accuracy is withheld because a one-class dataset scores 100% for a detector " +
                    "that flags everything."
            )
        }
        if (!hasPositives && hasNegatives) {
            notes.add(
                "Dataset contains only negative samples: recall/FNR cannot be computed honestly, " +
                    "and accuracy is withheld because a one-class dataset scores 100% for a detector " +
                    "that flags nothing."
            )
        }

        var brier: Double? = null
        var ece: Double? = null
        if (scored.isNotEmpty()) {
            brier = scored.sumOf { s ->
                val y = if (s.label) 1.0 else 0.0
                val p = (s.confidence ?: s.score).coerceIn(0.0, 1.0)
                (p - y) * (p - y)
            } / scored.size
            if (scored.size >= MIN_SAMPLES_FOR_CALIBRATION) {
                var error = 0.0
                for (bin in 0 until calibrationBins) {
                    val lo = bin.toDouble() / calibrationBins
                    val hi = (bin + 1).toDouble() / calibrationBins
                    val inBin = scored.filter {
                        val p = (it.confidence ?: it.score).coerceIn(0.0, 0.9999)
                        p >= lo && p < hi
                    }
                    if (inBin.isNotEmpty()) {
                        val avgConf = inBin.sumOf { (it.confidence ?: it.score).coerceIn(0.0, 1.0) } / inBin.size
                        val actual = inBin.count { it.label }.toDouble() / inBin.size
                        error += inBin.size.toDouble() / scored.size * kotlin.math.abs(avgConf - actual)
                    }
                }
                ece = error
            } else {
                notes.add("Calibration ECE needs ≥ $MIN_SAMPLES_FOR_CALIBRATION scored samples; have ${scored.size}.")
            }
        } else {
            // No sample carried a confidence. Returning null here with no note would make a null
            // ECE mean two different things - "calibration was never attempted" and "too few
            // samples" - and this report exists precisely to state what cannot be claimed. Say
            // which one it is.
            notes.add(
                "No sample carried a confidence value, so Brier score and calibration ECE are " +
                    "unavailable (scores alone do not express confidence)."
            )
        }

        return Report(
            counts = counts,
            threshold = threshold,
            precision = if (singleClass && !hasNegatives) null else precision,
            recall = if (singleClass && !hasPositives) null else recall,
            specificity = if (singleClass && !hasNegatives) null else specificity,
            f1 = if (singleClass) null else f1,
            falsePositiveRate = if (singleClass && !hasNegatives) null else fpr,
            falseNegativeRate = if (singleClass && !hasPositives) null else fnr,
            accuracy = accuracy,
            brierScore = brier,
            expectedCalibrationError = ece,
            notes = notes
        )
    }

    /** Chooses the threshold that maximises F1, reporting the trade-off honestly. */
    fun bestThresholdF1(samples: List<LabelledSample>, steps: Int = 50): Pair<Double, Report> {
        if (samples.isEmpty()) return 0.5 to evaluate(samples)
        var best = 0.5 to evaluate(samples, 0.5)
        for (i in 1 until steps) {
            val t = i.toDouble() / steps
            val r = evaluate(samples, t)
            val score = r.f1 ?: -1.0
            if (score > (best.second.f1 ?: -2.0)) best = t to r
        }
        return best
    }

    /**
     * Per-group breakdown, used to catch a detector that is good on average and terrible
     * on one family (e.g. great on banking lures, blind to shipping lures).
     */
    fun perGroup(samples: List<LabelledSample>, threshold: Double = 0.5): Map<String, Report> =
        samples.groupBy { it.group }.mapValues { (_, group) -> evaluate(group, threshold) }
}
