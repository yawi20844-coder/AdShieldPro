package com.adshield.pro.core.presentation

import com.adshield.pro.core.lists.ListHealthScorecard
import com.adshield.pro.domain.model.FilterListSource
import java.util.Locale

/**
 * Maps a configured filter source (R3-02, Round 3).
 *
 * [FilterListSource] already carries everything the scorecard needs - rule count, duplicates,
 * last sync time, the last status message - so the health grade can be shown where the source
 * lives instead of in a separate audit screen. Pure mapping, injected clock, no I/O.
 */
object FilterSourceHealthPresenter {

    fun scorecard(source: FilterListSource, nowMs: Long): ListHealthScorecard.Scorecard =
        ListHealthScorecard.score(
            ListHealthScorecard.SourceStats(
                name = source.name,
                entryCount = source.ruleCount.coerceAtLeast(0),
                duplicateCount = source.duplicateCount.coerceAtLeast(0),
                invalidCount = 0,
                fetchedAtEpochMs = source.lastUpdatedEpochMs.takeIf { it > 0L },
                nowEpochMs = nowMs,
                lastError = source.lastStatusMessage.takeIf { looksLikeFailure(it) },
                enabled = source.isEnabled,
            ),
        )

    /** "A · 96" or "F · 0" - compact enough for a chip in the source card. */
    fun badge(card: ListHealthScorecard.Scorecard): String =
        String.format(Locale.ROOT, "%s · %d", card.grade, card.score)

    /** The single most useful sentence for the user, or null when everything is fine. */
    fun headline(card: ListHealthScorecard.Scorecard): String? =
        card.findings.firstOrNull { it.severity > 0 }?.message

    fun summary(sources: List<FilterListSource>, nowMs: Long): String =
        ListHealthScorecard.summarise(sources.map { scorecard(it, nowMs) })

    private fun looksLikeFailure(message: String): Boolean {
        if (message.isBlank()) return false
        val lower = message.lowercase(Locale.ROOT)
        return lower.contains("fail") || lower.contains("error") || lower.contains("timeout") ||
            lower.contains("unreachable")
    }
}
