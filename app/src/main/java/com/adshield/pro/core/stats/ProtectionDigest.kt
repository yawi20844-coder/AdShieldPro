package com.adshield.pro.core.stats

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Weekly protection digest built only from local counters (R20-04, EV-017).
 *
 * The dashboard shows "now"; users have no way to see whether the app is actually doing anything
 * over time. This produces a short, honest summary: totals, block ratio, best/worst day, and the
 * change against the previous period. It refuses to draw a conclusion from a thin sample, because
 * "you blocked 900% more ads" from a day with four queries is noise dressed as insight.
 */
object ProtectionDigest {

    data class Day(val epochDay: Long, val blocked: Long, val allowed: Long) {
        val total: Long get() = blocked + allowed
    }

    data class Digest(
        val days: Int,
        val blocked: Long,
        val allowed: Long,
        val blockRatio: Double,
        val busiestEpochDay: Long?,
        val quietestEpochDay: Long?,
        val changeVsPreviousPercent: Double?,
        val insufficientData: Boolean,
        val headline: String,
        val bullets: List<String>,
    )

    /** Fewer queries than this in a period makes a percentage meaningless. */
    const val MIN_QUERIES_FOR_INSIGHT = 100L

    fun build(period: List<Day>, previousPeriod: List<Day> = emptyList(), minQueries: Long = MIN_QUERIES_FOR_INSIGHT): Digest {
        val clean = period.filter { it.blocked >= 0 && it.allowed >= 0 }
        val blocked = clean.sumOf { it.blocked }
        val allowed = clean.sumOf { it.allowed }
        val total = blocked + allowed
        val ratio = if (total == 0L) 0.0 else blocked.toDouble() / total

        val activeDays = clean.filter { it.total > 0 }
        val busiest = activeDays.maxByOrNull { it.total }?.epochDay
        val quietest = activeDays.minByOrNull { it.total }?.epochDay

        val previousTotal = previousPeriod.sumOf { (it.blocked + it.allowed).coerceAtLeast(0) }
        val change = if (previousTotal >= minQueries && total > 0) {
            ((total - previousTotal).toDouble() / previousTotal) * 100.0
        } else {
            null
        }

        val insufficient = total < minQueries
        val headline = when {
            clean.isEmpty() -> "No DNS activity recorded yet."
            insufficient -> "Not enough activity yet to summarise ($total queries, need $minQueries)."
            else -> "AdShield answered ${format(total)} DNS queries and blocked ${percent(ratio)} of them."
        }

        val bullets = ArrayList<String>()
        if (!insufficient) {
            bullets += "${format(blocked)} blocked, ${format(allowed)} allowed across ${clean.size} day(s)."
            if (change != null) {
                val direction = if (change >= 0) "more" else "fewer"
                bullets += "Traffic is ${percent(kotlin.math.abs(change) / 100.0)} $direction than the previous period."
            } else if (previousPeriod.isNotEmpty()) {
                bullets += "Previous period had too few queries to compare."
            }
            if (ratio < 0.05) {
                bullets += "Block ratio under 5% - protection may be paused, or the lists may be too narrow."
            }
            if (ratio > 0.60) {
                bullets += "Block ratio above 60% - check for an app being broken by an overbroad rule."
            }
        }

        return Digest(
            days = clean.size,
            blocked = blocked,
            allowed = allowed,
            blockRatio = ratio,
            busiestEpochDay = busiest,
            quietestEpochDay = quietest,
            changeVsPreviousPercent = change,
            insufficientData = insufficient,
            headline = headline,
            bullets = bullets,
        )
    }

    private fun percent(value: Double): String = String.format(Locale.ROOT, "%.1f%%", value * 100.0)

    private fun format(value: Long): String = when {
        value >= 1_000_000 -> String.format(Locale.ROOT, "%.1fM", value / 1_000_000.0)
        value >= 1_000 -> String.format(Locale.ROOT, "%.1fk", value / 1_000.0)
        else -> value.toString()
    }

    /** Compact one-liner for a notification body. */
    fun notificationLine(digest: Digest): String {
        if (digest.insufficientData) return digest.headline
        return String.format(
            Locale.ROOT,
            "This week: %s blocked (%s). %s",
            format(digest.blocked),
            percent(digest.blockRatio),
            digest.changeVsPreviousPercent?.let { change ->
                val word = if (change >= 0) "up" else "down"
                "$word ${(kotlin.math.abs(change)).roundToInt()}% vs last week"
            } ?: "no comparison yet",
        )
    }
}
