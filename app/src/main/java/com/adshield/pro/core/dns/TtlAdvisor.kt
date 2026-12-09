package com.adshield.pro.core.dns

import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Recommends cache lifetime bounds from what the network actually hands out (R20-06, EV-019).
 *
 * The cache bounds are currently fixed constants. On a network whose answers carry 30-second
 * TTLs, a 1800-second ceiling is unreachable; on one with 24-hour TTLs the ceiling throws away
 * useful lifetime. This reads the observed distribution and suggests bounds *inside* the safety
 * envelope enforced by [DnsCachePolicy]: it can narrow, never widen, and it never changes a
 * setting by itself.
 */
object TtlAdvisor {

    /** Below this many samples a percentile is a guess, not a measurement. */
    const val MIN_SAMPLES = 20

    data class Advice(
        val sufficient: Boolean,
        val minTtlSeconds: Int,
        val maxTtlSeconds: Int,
        val observedMedianSeconds: Int?,
        val currentHitRate: Double,
        val projectedHitRateGain: Double?,
        val rationale: String,
    )

    fun advise(
        observedTtls: List<Int>,
        currentHitRate: Double,
        currentMin: Int = DnsCachePolicy.MIN_TTL_SECONDS,
        currentMax: Int = DnsCachePolicy.MAX_TTL_SECONDS,
    ): Advice {
        val clean = observedTtls.filter { it >= 0 }.sorted()
        val hitRate = currentHitRate.coerceIn(0.0, 1.0)
        if (clean.size < MIN_SAMPLES) {
            return Advice(
                sufficient = false,
                minTtlSeconds = currentMin,
                maxTtlSeconds = currentMax,
                observedMedianSeconds = clean.takeIf { it.isNotEmpty() }?.let { percentile(it, 0.5) },
                currentHitRate = hitRate,
                projectedHitRateGain = null,
                rationale = "Only ${clean.size} TTL sample(s); keeping current bounds until $MIN_SAMPLES are available.",
            )
        }

        val p10 = percentile(clean, 0.10)
        val p50 = percentile(clean, 0.50)
        val p90 = percentile(clean, 0.90)

        // Narrow-only: never below the policy floor, never above the policy ceiling.
        val minTtl = p10.coerceIn(DnsCachePolicy.MIN_TTL_SECONDS, 300)
        var maxTtl = (p90 * 2).coerceIn(60, DnsCachePolicy.MAX_TTL_SECONDS)
        if (maxTtl < minTtl * 4) maxTtl = (minTtl * 4).coerceAtMost(DnsCachePolicy.MAX_TTL_SECONDS)
        if (maxTtl < minTtl) maxTtl = minTtl

        // A low hit rate on a long-TTL network means the bounds, not the network, are the limit.
        val gain = if (hitRate < 0.5 && p50 > currentMax) {
            ((p50.toDouble() / currentMax) - 1.0).coerceAtMost(0.5)
        } else {
            null
        }

        val rationale = buildString {
            append(
                String.format(
                    Locale.ROOT,
                    "Observed TTLs: p10 %ds, median %ds, p90 %ds across %d answers. ",
                    p10, p50, p90, clean.size,
                ),
            )
            append("Suggest ${minTtl}s floor and ${maxTtl}s ceiling")
            if (minTtl == currentMin && maxTtl == currentMax) {
                append(" - this matches what is already configured.")
            } else {
                append(" instead of ${currentMin}s/${currentMax}s.")
            }
            if (gain != null) {
                append(" The cache is only ${(hitRate * 100).roundToInt()}% effective; a longer ceiling should help.")
            }
        }

        return Advice(
            sufficient = true,
            minTtlSeconds = minTtl,
            maxTtlSeconds = maxTtl,
            observedMedianSeconds = p50,
            currentHitRate = hitRate,
            projectedHitRateGain = gain,
            rationale = rationale,
        )
    }

    /** Nearest-rank percentile over an already-sorted list. */
    fun percentile(sorted: List<Int>, fraction: Double): Int {
        if (sorted.isEmpty()) return 0
        if (sorted.size == 1) return sorted[0]
        val clamped = fraction.coerceIn(0.0, 1.0)
        val index = floor((sorted.size - 1) * clamped).toInt()
        return sorted[index.coerceIn(0, sorted.size - 1)]
    }
}
