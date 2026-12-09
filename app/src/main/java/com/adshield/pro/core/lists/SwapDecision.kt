package com.adshield.pro.core.lists

import java.util.Locale

/**
 * Decides whether a freshly parsed list may replace the one in use (R5-05, Round 5).
 *
 * "Atomic swap with automatic rollback" is claimed in the UI. This is the rule that makes it true:
 * a source that suddenly parses to nothing, or to a fraction of its previous size, is treated as a
 * broken download rather than a smaller list, and the previous snapshot stays active.
 */
object SwapDecision {

    enum class Action { APPLY, KEEP_PREVIOUS, REJECT_PARSE }

    data class Decision(
        val action: Action,
        val reason: String,
    ) {
        val changed: Boolean get() = action == Action.APPLY
    }

    /** A list that lost more than this share of its entries is treated as a broken download. */
    const val MAX_SHRINK_RATIO = 0.70
    /** Below this share of usable entries the payload is probably an error page. */
    const val MIN_VALIDITY_RATIO = 0.20
    /** A list that has always been valid may not collapse to this few entries in one update. */
    const val MIN_ENTRIES_FOR_EXISTING_SOURCE = 10

    /**
     * @param previous the report from the snapshot currently in use, or null for a first sync
     */
    fun decide(previous: ListParseReport?, incoming: ListParseReport): Decision {
        if (incoming.isEmpty) {
            return Decision(Action.REJECT_PARSE, "${incoming.sourceName}: the download contained no usable entries.")
        }
        if (incoming.validityRatio < MIN_VALIDITY_RATIO) {
            return Decision(
                Action.REJECT_PARSE,
                String.format(
                    Locale.ROOT,
                    "%s: only %.0f%% of entries were usable; this looks like an error page, not a list.",
                    incoming.sourceName,
                    incoming.validityRatio * 100,
                ),
            )
        }
        if (previous == null || previous.isEmpty) {
            return Decision(Action.APPLY, "${incoming.sourceName}: first usable snapshot adopted.")
        }

        val shrink = if (previous.validEntries <= 0) 0.0 else {
            ((previous.validEntries - incoming.validEntries).toDouble() / previous.validEntries).coerceAtLeast(0.0)
        }
        val collapsed = incoming.validEntries < MIN_ENTRIES_FOR_EXISTING_SOURCE &&
            previous.validEntries >= MIN_ENTRIES_FOR_EXISTING_SOURCE
        if (collapsed) {
            return Decision(
                Action.KEEP_PREVIOUS,
                "${incoming.sourceName}: the update collapsed to ${incoming.validEntries} entries; keeping the previous snapshot.",
            )
        }
        if (shrink > MAX_SHRINK_RATIO) {
            return Decision(
                Action.KEEP_PREVIOUS,
                String.format(
                    Locale.ROOT,
                    "%s: the update lost %.0f%% of its entries; keeping the previous snapshot.",
                    incoming.sourceName,
                    shrink * 100,
                ),
            )
        }
        return Decision(Action.APPLY, incoming.summary())
    }
}
