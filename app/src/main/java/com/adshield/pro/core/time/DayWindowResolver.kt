package com.adshield.pro.core.time

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.TemporalAdjusters

/**
 * One rule for where a day begins (R21-F01).
 *
 * Daily statistics bucket rows by a date produced in the write path; retention deletes by a day count;
 * the charts draw labels; the export writes ISO dates. Nothing states that these agree, and nothing
 * accounts for a day that is 23 or 25 hours long.
 *
 * The rules here are deliberately small and boring:
 *  - A day is a local date in the zone the caller supplies; the resolver never reads the clock or the
 *    default zone itself, so it is testable and cannot straddle a change mid-computation.
 *  - A window is half-open: `[start, end)`. The midnight instant belongs to exactly one day.
 *  - A day's length is measured, not assumed. Where a zone transition makes it 23 or 25 hours, the
 *    window says so and reports a warning naming the date.
 *  - Retention is counted in whole days, inclusively: a 7-day window keeps today and the six before it.
 *
 * Pure; no Android types.
 */
object DayWindowResolver {

    val ISO: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    data class Window(
        val date: LocalDate,
        val startMs: Long,
        val endMs: Long,
        val lengthHours: Int,
        val zoneId: String
    ) {
        fun contains(atMs: Long): Boolean = atMs >= startMs && atMs < endMs
        val isTransitionDay: Boolean get() = lengthHours != 24
    }

    data class Warning(val date: LocalDate, val explanation: String)

    data class Range(
        val days: List<LocalDate>,
        val truncated: Boolean,
        val warnings: List<Warning>
    )

    const val MAX_RANGE_DAYS = 3_660
    const val MIN_RETENTION_DAYS = 1
    const val MAX_RETENTION_DAYS = 90

    /** Parses a zone id, falling back to UTC with the fallback made visible. */
    fun zone(id: String?): Pair<ZoneId, Warning?> {
        if (id.isNullOrBlank()) return ZoneOffset.UTC to null
        return try {
            ZoneId.of(id) to null
        } catch (e: Exception) {
            ZoneOffset.UTC to Warning(LocalDate.EPOCH, "the zone id \"$id\" is unknown, so UTC was used")
        }
    }

    fun dayKey(atMs: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate()

    fun dayKeyIso(atMs: Long, zone: ZoneId): String = dayKey(atMs, zone).format(ISO)

    fun parseDay(key: String): LocalDate? = try {
        LocalDate.parse(key, ISO)
    } catch (e: DateTimeParseException) {
        null
    }

    fun window(date: LocalDate, zone: ZoneId): Window {
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val hours = ((end - start) / 3_600_000L).toInt()
        return Window(date, start, end, hours, zone.id)
    }

    fun windowFor(atMs: Long, zone: ZoneId): Window = window(dayKey(atMs, zone), zone)

    fun warnings(date: LocalDate, zone: ZoneId): List<Warning> {
        val w = window(date, zone)
        return if (w.isTransitionDay) {
            listOf(Warning(date, "the clock changes on $date, so this day is ${w.lengthHours} hours long"))
        } else {
            emptyList()
        }
    }

    /** Hours in a day, for per-hour normalisation: divide by this, never by 24. */
    fun hourlyBuckets(date: LocalDate, zone: ZoneId): Int = window(date, zone).lengthHours

    /** First kept day for a retention of [days] counted inclusively from [today]. */
    fun retentionCutoff(today: LocalDate, days: Int): LocalDate {
        val clamped = days.coerceIn(MIN_RETENTION_DAYS, MAX_RETENTION_DAYS)
        return today.minusDays((clamped - 1).toLong())
    }

    fun isRetained(date: LocalDate, today: LocalDate, days: Int): Boolean =
        date in retentionCutoff(today, days)..today

    fun weekStart(date: LocalDate, firstDay: DayOfWeek = DayOfWeek.MONDAY): LocalDate =
        date.with(TemporalAdjusters.previousOrSame(firstDay))

    /** Inclusive day list, capped so a bad range cannot allocate without bound. */
    fun range(from: LocalDate, to: LocalDate, zone: ZoneId): Range {
        if (to < from) return Range(emptyList(), truncated = false, warnings = emptyList())
        val total = (to.toEpochDay() - from.toEpochDay()) + 1
        val capped = if (total > MAX_RANGE_DAYS) MAX_RANGE_DAYS else total.toInt()
        val truncated = total > MAX_RANGE_DAYS
        val days = (0 until capped).map { from.plusDays(it.toLong()) }
        val warns = days.flatMap { warnings(it, zone) }
        return Range(days, truncated, warns)
    }

    fun describe(w: Window): String =
        "${w.date} in ${w.zoneId}: ${w.startMs} to ${w.endMs} (${w.lengthHours}h" +
            (if (w.isTransitionDay) ", clock change" else "") + ")"
}
