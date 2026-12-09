package com.adshield.pro.core.presentation

import com.adshield.pro.core.stats.ProtectionDigest
import com.adshield.pro.domain.model.TimeBucketStat

/**
 * Turns the chart buckets into a weekly digest (R3-03, Round 3).
 *
 * The Activity screen already draws these buckets; the digest is the sentence nobody has to read
 * a chart to understand. Buckets are summed per epoch day first, because the chart range can be
 * daily or weekly and a digest must not double-count.
 */
object DigestPresenter {

    private const val DAY_MS = 86_400_000L
    private const val PERIOD_DAYS = 7L

    fun toDays(buckets: List<TimeBucketStat>): List<ProtectionDigest.Day> {
        val byDay = LinkedHashMap<Long, LongArray>()
        for (bucket in buckets) {
            if (bucket.startEpochMs <= 0L) continue
            val day = bucket.startEpochMs / DAY_MS
            val current = byDay.getOrPut(day) { longArrayOf(0L, 0L) }
            current[0] = (current[0] + bucket.blockedQueries.coerceAtLeast(0))
            current[1] = (current[1] + bucket.allowedQueries.coerceAtLeast(0))
        }
        return byDay.map { (day, sums) ->
            ProtectionDigest.Day(epochDay = day, blocked = sums[0], allowed = sums[1])
        }
            .sortedBy { it.epochDay }
    }

    /**
     * Splits the buckets into "the last seven days" and "the seven before that", relative to
     * [nowMs]. When the data does not reach back that far the comparison is simply absent, which
     * is the honest outcome - [ProtectionDigest] already refuses to compare thin periods.
     */
    fun weekly(buckets: List<TimeBucketStat>, nowMs: Long): ProtectionDigest.Digest {
        val days = toDays(buckets)
        val today = nowMs / DAY_MS
        val periodStart = today - (PERIOD_DAYS - 1)
        val previousStart = periodStart - PERIOD_DAYS

        val period = days.filter { it.epochDay in periodStart..today }
        val previous = days.filter { it.epochDay in previousStart until periodStart }

        val effectivePeriod = if (period.isEmpty()) days else period
        val effectivePrevious = if (period.isEmpty()) emptyList() else previous

        return ProtectionDigest.build(effectivePeriod, effectivePrevious)
    }

    /** One-line version for compact surfaces (Home, widget, tile). */
    fun oneLine(buckets: List<TimeBucketStat>, nowMs: Long): String =
        ProtectionDigest.notificationLine(weekly(buckets, nowMs))
}
