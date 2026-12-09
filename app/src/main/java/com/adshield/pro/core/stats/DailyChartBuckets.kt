package com.adshield.pro.core.stats

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Labels for the "last N days" DNS chart.
 *
 * Daily aggregates are stored under `date_epoch_day = epochMillis / 86_400_000`, i.e. **UTC**
 * calendar days. The label for a bucket therefore has to be rendered in UTC as well: formatting
 * the bucket's start instant in the device's local zone moves the instant into the previous
 * calendar day for every zone west of Greenwich. A user in Los Angeles would see the newest bar
 * labelled with yesterday's weekday while the data under it was today's, and a bar for a day with
 * no traffic would carry a label that never existed locally.
 *
 * This lives in the platform-free core so the rule can be executed by the JVM suite: a wrong label
 * is not a crash, it is a quiet misreport of the user's own history.
 */
object DailyChartBuckets {

    const val MILLIS_PER_DAY = 86_400_000L

    /** Bucket boundaries are UTC days; see the class comment. */
    private val UTC = ZoneOffset.UTC

    /** Weekday for a week-long chart, calendar date for anything longer. */
    fun patternFor(daysCount: Int): String = if (daysCount <= 7) "EEE" else "MM/dd"

    fun formatterFor(daysCount: Int): DateTimeFormatter =
        DateTimeFormatter.ofPattern(patternFor(daysCount), Locale.US).withZone(UTC)

    /** Epoch-day index of [epochMs] (UTC day, floor). */
    fun epochDayOf(epochMs: Long): Long = Math.floorDiv(epochMs, MILLIS_PER_DAY)

    /** First instant of an epoch-day bucket. */
    fun startEpochMs(epochDay: Long): Long = epochDay * MILLIS_PER_DAY

    /** Oldest epoch-day that belongs in a chart of [daysCount] buckets ending at [todayEpochDay]. */
    fun firstEpochDay(todayEpochDay: Long, daysCount: Int): Long =
        todayEpochDay - (daysCount.coerceAtLeast(1) - 1)

    /** UTC label for one bucket, e.g. "Wed" or "12/03". */
    fun label(epochDay: Long, daysCount: Int): String =
        formatterFor(daysCount).format(Instant.ofEpochMilli(startEpochMs(epochDay)))
}
