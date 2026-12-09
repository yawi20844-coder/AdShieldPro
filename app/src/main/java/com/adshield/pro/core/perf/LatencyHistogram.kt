package com.adshield.pro.core.perf

/**
 * Fixed-memory latency measurement (R07-F01).
 *
 * The project contains no performance number of any kind, so every statement about speed — in the
 * README, in a review, in a future round — is currently unverifiable. An average would not fix that:
 * DNS latency is a tail problem. A user does not experience "3 ms average"; they experience the one
 * lookup that took 400 ms and the page that waited for it.
 *
 * So this records a *distribution*, at constant cost:
 *
 *  - **O(1) record, no allocation.** Two integer increments and a counter update per sample, so it can
 *    sit on the DNS path without changing what it measures.
 *  - **Logarithmic buckets.** Each bucket covers a range up to twice the previous one, so 40 buckets
 *    span from 1 µs to about 12 days. Reported percentiles are the bucket's **upper bound**, which is
 *    an over-estimate, never an under-estimate. That direction is deliberate: a measurement that
 *    flatters the app is worse than no measurement.
 *  - **Honest sample gates.** Below [minSamplesForPercentiles] the percentiles are `null` and
 *    [Snapshot.hasEnoughSamples] is false. Reporting "p99 = 1 ms" from twelve samples is noise dressed
 *    as evidence.
 *  - **Warm-up separation.** The first [warmUpSamples] samples include class loading and JIT cost; they
 *    are counted but excluded from percentiles, and the exclusion is reported rather than hidden.
 *  - **Two views.** A rotating window (recent behaviour) and lifetime totals (long-run truth), because
 *    a window that only remembers the last minute cannot answer "has this got worse since the update?".
 *
 * Durations are microseconds and come from a monotonic clock supplied by the caller. This class never
 * reads a clock itself, which keeps it deterministic in tests.
 */
class LatencyHistogram(
    private val bucketCount: Int = DEFAULT_BUCKET_COUNT,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val minSamplesForPercentiles: Int = DEFAULT_MIN_SAMPLES,
    private val warmUpSamples: Int = DEFAULT_WARM_UP_SAMPLES
) {

    init {
        require(bucketCount in 8..62) { "bucketCount must be between 8 and 62" }
        require(windowMs > 0L) { "windowMs must be positive" }
        require(minSamplesForPercentiles > 0) { "minSamplesForPercentiles must be positive" }
        require(warmUpSamples >= 0) { "warmUpSamples must not be negative" }
    }

    data class Snapshot(
        val lifetimeSamples: Long,
        val windowSamples: Long,
        val warmUpExcluded: Long,
        /** Microseconds, the bucket upper bound, or null when there are too few samples. */
        val p50Us: Long?,
        val p90Us: Long?,
        val p95Us: Long?,
        val p99Us: Long?,
        val maxUs: Long,
        val meanUs: Long?,
        val hasEnoughSamples: Boolean
    ) {
        /** One line for diagnostics; states the resolution limit instead of hiding it. */
        fun describe(): String {
            if (!hasEnoughSamples) {
                return "insufficient samples ($lifetimeSamples of $MIN_SAMPLES_HINT needed); " +
                    "no percentiles reported"
            }
            return "p50=${p50Us}us p90=${p90Us}us p95=${p95Us}us p99=${p99Us}us max=${maxUs}us " +
                "n=$lifetimeSamples (bucket upper bounds; warm-up samples excluded: $warmUpExcluded)"
        }

        companion object {
            const val MIN_SAMPLES_HINT = 200
        }
    }

    private val lifetimeBuckets = LongArray(bucketCount)
    private val windowBuckets = LongArray(bucketCount)
    private var lifetimeCount = 0L
    private var windowCount = 0L
    private var warmUpSeen = 0L
    private var lifetimeSumUs = 0L
    private var lifetimeMaxUs = 0L
    private var windowStartedMs = Long.MIN_VALUE

    /** Records one measurement. Negative and zero durations are clamped to a single bucket. */
    fun record(durationUs: Long, nowMs: Long) = synchronized(this) {
        rollWindowIfNeeded(nowMs)
        val clamped = if (durationUs < 0L) 0L else durationUs
        if (warmUpSeen < warmUpSamples) {
            // Counted so the exclusion is visible, not silently dropped.
            warmUpSeen++
            return
        }
        val index = bucketFor(clamped)
        lifetimeBuckets[index]++
        windowBuckets[index]++
        lifetimeCount++
        windowCount++
        if (clamped > lifetimeMaxUs) lifetimeMaxUs = clamped
        // Saturating sum: a pathological caller must not wrap the mean into nonsense.
        lifetimeSumUs = if (Long.MAX_VALUE - lifetimeSumUs < clamped) Long.MAX_VALUE else lifetimeSumUs + clamped
    }

    fun snapshot(nowMs: Long): Snapshot = synchronized(this) {
        rollWindowIfNeeded(nowMs)
        val enough = lifetimeCount >= minSamplesForPercentiles
        Snapshot(
            lifetimeSamples = lifetimeCount,
            windowSamples = windowCount,
            warmUpExcluded = warmUpSeen,
            p50Us = if (enough) percentileLocked(lifetimeBuckets, 0.50) else null,
            p90Us = if (enough) percentileLocked(lifetimeBuckets, 0.90) else null,
            p95Us = if (enough) percentileLocked(lifetimeBuckets, 0.95) else null,
            p99Us = if (enough) percentileLocked(lifetimeBuckets, 0.99) else null,
            maxUs = lifetimeMaxUs,
            meanUs = if (enough && lifetimeCount > 0 && lifetimeSumUs != Long.MAX_VALUE) {
                lifetimeSumUs / lifetimeCount
            } else {
                null
            },
            hasEnoughSamples = enough
        )
    }

    /** Clears everything, including counters — only for an explicit user-initiated reset. */
    fun reset() = synchronized(this) {
        lifetimeBuckets.fill(0L)
        windowBuckets.fill(0L)
        lifetimeCount = 0L
        windowCount = 0L
        warmUpSeen = 0L
        lifetimeSumUs = 0L
        lifetimeMaxUs = 0L
        windowStartedMs = Long.MIN_VALUE
    }

    /** Clears only the recent window; lifetime samples and warm-up state are preserved. */
    fun resetWindow(nowMs: Long) = synchronized(this) {
        windowBuckets.fill(0L)
        windowCount = 0L
        windowStartedMs = nowMs
    }

    private fun rollWindowIfNeeded(nowMs: Long) {
        if (windowStartedMs == Long.MIN_VALUE) {
            windowStartedMs = nowMs
            return
        }
        if (nowMs < windowStartedMs || nowMs - windowStartedMs >= windowMs) {
            windowBuckets.fill(0L)
            windowCount = 0L
            windowStartedMs = nowMs
        }
    }

    /**
     * Index of the logarithmic bucket for [value]: bucket i covers `2^i .. 2^(i+1)-1`, so its upper
     * bound is at most 100% larger than its lower bound. Values at or above the last bucket are
     * clamped there and still update [lifetimeMaxUs] with the true maximum.
     */
    private fun bucketFor(value: Long): Int {
        if (value <= 0L) return 0
        val bitLength = 64 - java.lang.Long.numberOfLeadingZeros(value) // 1..63
        return (bitLength - 1).coerceAtMost(bucketCount - 1)
    }

    /** Upper bound of the bucket at [index], i.e. an over-estimate of every sample inside it. */
    private fun upperBoundUs(index: Int): Long {
        val shift = index + 1
        return if (shift >= 62) Long.MAX_VALUE else (1L shl shift) - 1L
    }

    private fun percentileLocked(buckets: LongArray, fraction: Double): Long? {
        if (lifetimeCount <= 0L) return null
        val target = kotlin.math.max(1L, kotlin.math.ceil(lifetimeCount * fraction).toLong())
        var seen = 0L
        for (i in buckets.indices) {
            seen += buckets[i]
            if (seen >= target) return upperBoundUs(i)
        }
        return upperBoundUs(buckets.size - 1)
    }

    companion object {
        /** 40 buckets: 1 µs to roughly 12 days, with ≤2× resolution per bucket. */
        const val DEFAULT_BUCKET_COUNT = 40
        const val DEFAULT_WINDOW_MS = 60_000L
        /** Below this, percentiles are noise. Chosen to match the reporting bar used elsewhere. */
        const val DEFAULT_MIN_SAMPLES = 200
        /** Class loading and JIT dominate the first queries; they are counted but excluded. */
        const val DEFAULT_WARM_UP_SAMPLES = 20
    }
}
