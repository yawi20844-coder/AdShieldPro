package com.adshield.pro.core.lists

import java.util.Locale

/**
 * What one parse of one source actually produced (R5-04, Round 5).
 *
 * The sync worker currently updates the source's rule count and a status string. That is not
 * enough to decide whether the new snapshot is *better* than the one it would replace, or to tell
 * the user why a list shrank. This report is the unit of evidence for both questions.
 */
data class ListParseReport(
    val sourceId: String,
    val sourceName: String,
    val parsedEntries: Int,
    val duplicateEntries: Int = 0,
    val invalidEntries: Int = 0,
    val commentLines: Int = 0,
    val truncated: Boolean = false,
    val asOfEpochMs: Long = 0L,
) {
    val validEntries: Int get() = (parsedEntries - duplicateEntries - invalidEntries).coerceAtLeast(0)

    val validityRatio: Double
        get() = if (parsedEntries <= 0) 0.0 else validEntries.toDouble() / parsedEntries

    val isEmpty: Boolean get() = validEntries == 0

    fun summary(): String = when {
        parsedEntries == 0 -> "$sourceName: no entries parsed."
        isEmpty -> "$sourceName: every entry was invalid or duplicate."
        else -> String.format(
            Locale.ROOT,
            "%s: %d usable of %d parsed (%d duplicate, %d invalid)%s.",
            sourceName,
            validEntries,
            parsedEntries,
            duplicateEntries,
            invalidEntries,
            if (truncated) ", truncated at the source budget" else "",
        )
    }

    companion object {
        val EMPTY = ListParseReport(sourceId = "", sourceName = "", parsedEntries = 0)
    }
}
