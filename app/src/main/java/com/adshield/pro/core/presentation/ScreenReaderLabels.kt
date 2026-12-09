package com.adshield.pro.core.presentation

import java.util.Locale

/**
 * Sentences that make sense when read aloud (R10-04, Round 10).
 *
 * A screen reader currently announces "Blocked Ads: 1284" as "Blocked ads colon one two eight
 * four". These labels say the number as a number, handle singular and plural, and include the
 * comparison when there is one.
 */
object ScreenReaderLabels {

    fun blockedCount(count: Long, languageTag: String = "en"): String =
        PluralFormat.blockedAds(count, languageTag)

    fun blockedCountWithChange(count: Long, percentChangeVsYesterday: Int?, languageTag: String = "en"): String {
        val base = blockedCount(count, languageTag)
        if (percentChangeVsYesterday == null) return base
        val change = if (percentChangeVsYesterday >= 0) {
            "up $percentChangeVsYesterday percent from yesterday"
        } else {
            "down ${-percentChangeVsYesterday} percent from yesterday"
        }
        return "$base, $change"
    }

    fun trackerCount(count: Long): String = String.format(Locale.ROOT, "%s stripped", plural(count, "tracking parameter", "tracking parameters"))

    fun protectionStatus(status: String, detail: String): String =
        if (detail.isBlank()) status else "$status. $detail"

    fun listHealth(name: String, score: Int, usable: Boolean): String =
        if (usable) "$name, health $score out of 100" else "$name is not usable right now"

    /** "no ads blocked" rather than "0 ads blocked". */
    fun blockedCountFriendly(count: Long): String =
        if (count <= 0L) "No ads blocked yet" else blockedCount(count)

    private fun plural(count: Long, singular: String, plural: String): String {
        val safe = count.coerceAtLeast(0L)
        return String.format(Locale.ROOT, "%d %s", safe, if (safe == 1L) singular else plural)
    }
}
