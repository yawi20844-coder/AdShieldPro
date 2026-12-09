package com.adshield.pro.core.intel

import java.util.Locale

/**
 * Weighs sources by their record, not their marketing (R12-08, Round 12).
 *
 * Two lists are not equally reliable: one may be maintained daily and never reported broken, the
 * other may ship a million over-broad entries that users complain about. Trust is computed from what
 * happened on this device - confirmations, breakage reports and staleness - and it is used only to
 * order evidence, never to silently lower a block.
 */
object SourceReputation {

    data class Record(
        val sourceId: String,
        val confirmations: Int = 0,
        val breakageReports: Int = 0,
        val daysSinceUpdate: Int = 0,
    )

    data class Score(val sourceId: String, val trust: Double, val label: String, val reason: String) {
        val trusted: Boolean get() = trust >= 0.6
    }

    fun score(record: Record, staleAfterDays: Int = 30): Score {
        val base = 0.5
        val confirmBonus = (record.confirmations.coerceIn(0, 10)) * 0.03
        val breakagePenalty = (record.breakageReports.coerceIn(0, 10)) * 0.05
        val stalenessPenalty = if (record.daysSinceUpdate > staleAfterDays) {
            ((record.daysSinceUpdate - staleAfterDays).coerceAtMost(90) / 90.0) * 0.25
        } else {
            0.0
        }
        val trust = (base + confirmBonus - breakagePenalty - stalenessPenalty).coerceIn(0.0, 1.0)
        val label = when {
            trust >= 0.75 -> "high"
            trust >= 0.5 -> "normal"
            trust >= 0.3 -> "low"
            else -> "poor"
        }
        val reason = String.format(
            Locale.ROOT,
            "%s: %d confirmation(s), %d breakage report(s), %d day(s) since update -> %s trust.",
            record.sourceId,
            record.confirmations,
            record.breakageReports,
            record.daysSinceUpdate,
            label,
        )
        return Score(record.sourceId, trust, label, reason)
    }

    /** Source count weighted by trust, so three poor sources cannot outweigh one good one. */
    fun weightedCorroboration(scores: List<Score>): Double =
        scores.filter { it.trust > 0.0 }.sumOf { it.trust }.coerceAtMost(5.0)
}
