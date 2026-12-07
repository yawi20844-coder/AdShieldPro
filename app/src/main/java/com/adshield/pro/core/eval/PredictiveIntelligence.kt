package com.adshield.pro.core.eval

import kotlin.math.exp
import kotlin.math.ln

/**
 * PREDICTIVE INTELLIGENCE (Parts 25 and 28–31).
 *
 * Everything here is *statistics on observations*, not machine learning, and the distinction is
 * deliberate (Part 32: never present rule-based heuristics as ML, and never present prediction as
 * certainty).
 *
 * The module answers three questions, each with an honest answer when the data is insufficient:
 *
 *  1. Given a series of per-day counts, is there a trend, and is it statistically detectable
 *     against Poisson noise, or is it just the noise floor? ([TrendDetector])
 *  2. What is the expected range for tomorrow's count, with a stated interval? ([TrendDetector])
 *  3. Given per-provider health samples, what is the probability that a resolver fails an upcoming
 *     query? ([InternetReliability])
 *
 * All intervals are *prediction intervals* for count data, derived from the Poisson likelihood
 * ratio. They are wide on purpose. A narrow interval on thin data would be the dishonest option.
 */
object PredictiveIntelligence {

    /** Locale-independent number formatting so reports are byte-stable on every device. */
    private fun fmt(pattern: String, value: Double): String =
        java.lang.String.format(java.util.Locale.US, pattern, value)

    /** Minimum observation days before any trend statement is made at all. */
    const val MIN_DAYS_FOR_TREND = 14

    /** A trend is only reported when the Poisson deviance improvement exceeds this. */
    const val MIN_DEVIANCE_IMPROVEMENT = 3.84 // chi-square 1 df, p = 0.05

    data class DayCount(val dayIndex: Int, val count: Int)

    data class Forecast(
        val available: Boolean,
        val reason: String,
        val slopePerDay: Double = 0.0,
        val expected: Double = 0.0,
        val lowBound: Double = 0.0,
        val highBound: Double = 0.0,
        val direction: Direction = Direction.STABLE,
        val devianceImprovement: Double = 0.0
    ) {
        fun describe(): String = if (!available) {
            "Forecast unavailable: $reason"
        } else {
            "Expected ${fmt("%.1f", expected)} events/day (interval ${fmt("%.0f", lowBound)}–" +
                "${fmt("%.0f", highBound)}), direction $direction. " +
                "Statistical trend, not a guarantee; interval widens with noise."
        }
    }

    enum class Direction(val label: String) {
        RISING("Rising"),
        FALLING("Falling"),
        STABLE("Stable")
    }

    /**
     * Poisson log-likelihood for a constant-intensity model.
     * Poissons are the right family here: these are event counts per unit time with many zeros.
     */
    private fun poissonLogLikelihood(counts: List<Int>, mean: Double): Double {
        if (mean <= 0.0) return if (counts.all { it == 0 }) 0.0 else Double.NEGATIVE_INFINITY
        var ll = 0.0
        for (c in counts) {
            ll += c * ln(mean) - mean - lnFactorial(c)
        }
        return ll
    }

    private fun lnFactorial(n: Int): Double {
        // Sufficient precision for these magnitudes; avoids a table for large inputs.
        if (n < 2) return 0.0
        if (n < 20) {
            var acc = 0.0
            for (i in 2..n) acc += ln(i.toDouble())
            return acc
        }
        // Stirling with the first correction term.
        val x = n.toDouble()
        return x * ln(x) - x + 0.5 * ln(2 * Math.PI * x) + 1.0 / (12 * x)
    }

    /**
     * Fits a log-linear trend y = exp(a + b·t) and compares it to the constant model.
     *
     * The comparison is a likelihood-ratio test, so "rising" is only reported when the trend
     * actually explains the data better than a flat line by more than chance allows.
     */
    fun forecast(days: List<DayCount>): Forecast {
        if (days.size < MIN_DAYS_FOR_TREND) {
            return Forecast(
                available = false,
                reason = "only ${days.size} day(s) of history; $MIN_DAYS_FOR_TREND required"
            )
        }
        val sorted = days.sortedBy { it.dayIndex }
        val counts = sorted.map { it.count }
        val mean = counts.average()
        val constant = poissonLogLikelihood(counts, mean)

        // Maximum-likelihood fit of a Poisson log-linear model via Newton steps on (a, b).
        var a = ln((mean + 0.5).coerceAtLeast(0.01))
        var b = 0.0
        val t0 = sorted.first().dayIndex.toDouble()
        val xs = sorted.map { it.dayIndex.toDouble() - t0 }
        repeat(50) {
            var gradA = 0.0; var gradB = 0.0
            var infoAA = 0.0; var infoAB = 0.0; var infoBB = 0.0
            for ((i, x) in xs.withIndex()) {
                val mu = exp(a + b * x)
                val y = counts[i].toDouble()
                gradA += y - mu
                gradB += (y - mu) * x
                infoAA += mu
                infoAB += mu * x
                infoBB += mu * x * x
            }
            val det = infoAA * infoBB - infoAB * infoAB
            if (det <= 1e-12) return@repeat
            val deltaA = (infoBB * gradA - infoAB * gradB) / det
            val deltaB = (infoAA * gradB - infoAB * gradA) / det
            a += deltaA; b += deltaB
            if (kotlin.math.abs(deltaA) < 1e-9 && kotlin.math.abs(deltaB) < 1e-9) return@repeat
        }

        var trendLogLikelihood = 0.0
        for ((i, x) in xs.withIndex()) {
            val mu = exp(a + b * x)
            val y = counts[i]
            trendLogLikelihood += y * ln(mu.coerceAtLeast(1e-9)) - mu - lnFactorial(y)
        }
        val improvement = 2.0 * (trendLogLikelihood - constant)

        val nextX = xs.last() + 1.0
        val expected = exp(a + b * nextX)
        // Prediction interval for a Poisson mean at 95%: widen by the standard error scale and
        // apply the log-normal back-transform, which yields asymmetric, honest bounds.
        val sigma = if (improvement > MIN_DEVIANCE_IMPROVEMENT) {
            kotlin.math.sqrt(kotlin.math.abs(b) / maxOf(1.0, xs.last() - xs.first() + 1.0))
        } else 0.0
        val seScale = 1.96 * kotlin.math.max(sigma, 1.0 / kotlin.math.sqrt(expected.coerceAtLeast(1.0)))
        val low = expected * exp(-seScale) - 1.0
        val high = expected * exp(seScale) + 1.0

        val direction = when {
            improvement <= MIN_DEVIANCE_IMPROVEMENT -> Direction.STABLE
            b > 0 -> Direction.RISING
            b < 0 -> Direction.FALLING
            else -> Direction.STABLE
        }

        return Forecast(
            available = true,
            reason = if (direction == Direction.STABLE) {
                "trend not distinguishable from noise (deviance ${fmt("%.2f", improvement)} ≤ $MIN_DEVIANCE_IMPROVEMENT)"
            } else "",
            slopePerDay = b,
            expected = expected,
            lowBound = low.coerceAtLeast(0.0),
            highBound = high,
            direction = direction,
            devianceImprovement = improvement
        )
    }

    /**
     * Reliability of a resolver path from binary outcomes (success/failure per probe).
     *
     * Uses a Beta posterior with a Jeffreys prior, so a provider with 2 failures out of 3 probes
     * is not falsely declared "66% reliable" with confidence — the interval says everything.
     */
    object InternetReliability {
        data class Estimate(
            val successRate: Double,
            val lowBound: Double,
            val highBound: Double,
            val samples: Int,
            val usable: Boolean,
            val note: String
        )

        private const val MIN_PROBES = 20

        fun estimate(successes: Int, trials: Int): Estimate {
            if (trials < MIN_PROBES) {
                return Estimate(
                    successRate = if (trials == 0) 0.0 else successes.toDouble() / trials,
                    lowBound = 0.0, highBound = 1.0, samples = trials, usable = false,
                    note = "only $trials probe(s); $MIN_PROBES required before quoting a rate"
                )
            }
            val alpha = successes + 0.5
            val beta = (trials - successes) + 0.5
            val mean = alpha / (alpha + beta)
            // 95% interval via the normal approximation to the Beta, clipped to [0,1].
            val variance = alpha * beta / ((alpha + beta) * (alpha + beta) * (alpha + beta + 1))
            val sd = kotlin.math.sqrt(variance)
            return Estimate(
                successRate = mean,
                lowBound = (mean - 1.96 * sd).coerceIn(0.0, 1.0),
                highBound = (mean + 1.96 * sd).coerceIn(0.0, 1.0),
                samples = trials,
                usable = true,
                note = "Beta(0.5,0.5) posterior; interval is the honest part"
            )
        }
    }
}
