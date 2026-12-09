package com.adshield.pro.core.lists

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Health scorecard for one filter-list source (R20-03, EV-016).
 *
 * A list can be "green" in the UI while being useless: 90% duplicates, a stale as-of date, or an
 * HTML error page parsed as a list. This turns the counters the sync worker already collects into
 * a single score, a grade, and concrete findings the user can act on. It does not fetch, retry or
 * disable anything - it only reports.
 */
object ListHealthScorecard {

    data class SourceStats(
        val name: String,
        val entryCount: Int,
        val duplicateCount: Int,
        val invalidCount: Int,
        val commentCount: Int = 0,
        val fetchedAtEpochMs: Long? = null,
        val asOfEpochMs: Long? = null,
        val nowEpochMs: Long,
        val lastError: String? = null,
        val enabled: Boolean = true,
    )

    data class Finding(val severity: Int, val message: String)

    data class Scorecard(
        val name: String,
        val score: Int,
        val grade: String,
        val findings: List<Finding>,
        val usable: Boolean,
    )

    /** A list older than this is stale: new ad domains age in at the bottom by definition. */
    const val STALE_AFTER_DAYS = 14
    /** Below this many entries a list is probably a partial download. */
    const val MIN_USEFUL_ENTRIES = 25

    fun score(stats: SourceStats): Scorecard {
        val findings = ArrayList<Finding>()
        if (!stats.enabled) {
            return Scorecard(stats.name, 0, "OFF", listOf(Finding(1, "List is disabled; it contributes nothing.")), false)
        }
        if (!stats.lastError.isNullOrBlank()) {
            findings += Finding(4, "Last sync failed: ${stats.lastError.trim().take(160)}")
        }

        val entries = stats.entryCount.coerceAtLeast(0)
        if (entries == 0) {
            return Scorecard(
                name = stats.name,
                score = 0,
                grade = "F",
                findings = listOf(Finding(4, "No entries were parsed from this source.")),
                usable = false,
            )
        }
        val duplicates = stats.duplicateCount.coerceAtMost(entries)
        val invalid = stats.invalidCount.coerceAtMost(entries)

        val validity = if (entries == 0) 0.0 else (entries - invalid - duplicates).toDouble() / entries
        val duplicateRatio = if (entries == 0) 0.0 else duplicates.toDouble() / entries
        val ageDays = ageDays(stats.fetchedAtEpochMs ?: stats.asOfEpochMs, stats.nowEpochMs)
        val freshness = freshness(ageDays)

        var score = (validity * 55.0) + ((1.0 - duplicateRatio) * 15.0) + (freshness * 20.0)
        score += sizePoints(entries)

        if (entries < MIN_USEFUL_ENTRIES) {
            findings += Finding(3, "Only $entries usable entries; a partial download is likely.")
        }
        if (duplicateRatio > 0.30) {
            findings += Finding(2, "${(duplicateRatio * 100).roundToInt()}% of entries are duplicates; parsing may be wrong.")
        }
        if (invalid > 0) {
            findings += Finding(2, "$invalid entr${if (invalid == 1) "y" else "ies"} failed syntax validation.")
        }
        if (ageDays != null && ageDays > STALE_AFTER_DAYS) {
            findings += Finding(3, "Not refreshed for ${ageDays.toInt()} days; known-bad domains may have moved on.")
        }
        if (ageDays == null && entries > 0) {
            findings += Finding(1, "No refresh date recorded, so freshness cannot be verified.")
        }
        if (findings.none { it.severity >= 3 }) {
            findings += Finding(0, "List looks healthy.")
        }

        val bounded = score.coerceIn(0.0, 100.0).roundToInt()
        return Scorecard(
            name = stats.name,
            score = bounded,
            grade = grade(bounded),
            findings = findings.sortedByDescending { it.severity },
            usable = entries >= MIN_USEFUL_ENTRIES && bounded >= 40 && (ageDays == null || ageDays <= 30),
        )
    }

    fun grade(score: Int): String = when {
        score >= 90 -> "A"
        score >= 80 -> "B"
        score >= 65 -> "C"
        score >= 50 -> "D"
        score >= 30 -> "E"
        else -> "F"
    }

    private fun sizePoints(entries: Int): Double = when {
        entries >= 1_000 -> 10.0
        entries >= MIN_USEFUL_ENTRIES -> 6.0
        entries > 0 -> 2.0
        else -> 0.0
    }

    private fun freshness(ageDays: Double?): Double = when {
        ageDays == null -> 0.35
        ageDays <= 2 -> 1.0
        ageDays <= 7 -> 0.85
        ageDays <= STALE_AFTER_DAYS -> 0.6
        ageDays <= 30 -> 0.3
        else -> 0.0
    }

    private fun ageDays(timestamp: Long?, nowMs: Long): Double? {
        if (timestamp == null || timestamp <= 0L) return null
        val delta = nowMs - timestamp
        if (delta <= 0L) return 0.0
        return delta / 86_400_000.0
    }

    /** One-line roll-up used on the Filters screen header. */
    fun summarise(cards: List<Scorecard>): String {
        if (cards.isEmpty()) return "No filter sources configured."
        val usable = cards.count { it.usable }
        val average = cards.map { it.score }.average().roundToInt()
        val worst = cards.minByOrNull { it.score }
        return String.format(
            Locale.ROOT,
            "%d of %d sources healthy (average grade %s)%s",
            usable,
            cards.size,
            grade(average),
            if (worst != null && worst.score < 50) "; weakest: ${worst.name}" else "",
        )
    }
}
