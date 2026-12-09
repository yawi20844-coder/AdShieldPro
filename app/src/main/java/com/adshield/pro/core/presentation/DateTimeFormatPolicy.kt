package com.adshield.pro.core.presentation

import java.util.Locale

/**
 * Chooses date and time shape from the region, not from habit (R11-05, Round 11).
 *
 * The app formatted every timestamp as "MMM dd, HH:mm". A user in Manila reads that as American
 * order, a user in Berlin wants 24-hour time and day-first dates, and a user in Tokyo wants neither.
 * The policy answers three questions - date order, hour cycle, first day of week - from the tag.
 */
object DateTimeFormatPolicy {

    enum class DateOrder { DAY_MONTH_YEAR, MONTH_DAY_YEAR, YEAR_MONTH_DAY }
    enum class HourCycle { H12, H24 }

    data class Policy(val order: DateOrder, val hourCycle: HourCycle, val weekStartsOnMonday: Boolean) {
        fun pattern(): String = when (order) {
            DateOrder.DAY_MONTH_YEAR -> "dd MMM"
            DateOrder.MONTH_DAY_YEAR -> "MMM dd"
            DateOrder.YEAR_MONTH_DAY -> "MMM dd"
        }
    }

    private val MONTH_FIRST = setOf("US", "PH", "CA", "AU", "NZ", "IN", "JP", "CN", "KR", "TW", "HK", "SG")
    private val TWELVE_HOUR = setOf("US", "PH", "CA", "AU", "NZ", "IN", "SA", "EG", "MY")

    fun forTag(languageTag: String): Policy {
        val parts = languageTag.replace('_', '-').split('-')
        val language = parts.firstOrNull()?.lowercase(Locale.ROOT) ?: "en"
        val region = parts.drop(1).firstOrNull { it.length == 2 && it.all { c -> c.isLetter() } }
            ?.uppercase(Locale.ROOT)
            ?: defaultRegion(language)

        val order = when {
            language == "ja" || language == "zh" || language == "ko" -> DateOrder.MONTH_DAY_YEAR
            region in MONTH_FIRST -> DateOrder.MONTH_DAY_YEAR
            else -> DateOrder.DAY_MONTH_YEAR
        }
        val cycle = if (region in TWELVE_HOUR) HourCycle.H12 else HourCycle.H24
        val mondayFirst = region !in MONTH_FIRST
        return Policy(order, cycle, mondayFirst)
    }

    fun timePattern(policy: Policy): String =
        if (policy.hourCycle == HourCycle.H12) "h:mm a" else "HH:mm"

    fun hourMinute(hour: Int, minute: Int, policy: Policy): String {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        return if (policy.hourCycle == HourCycle.H12) {
            val suffix = if (h < 12) "AM" else "PM"
            val display = when {
                h == 0 -> 12
                h > 12 -> h - 12
                else -> h
            }
            String.format(Locale.ROOT, "%d:%02d %s", display, m, suffix)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", h, m)
        }
    }

    private fun defaultRegion(language: String): String = when (language) {
        "en" -> "US"
        "fil" -> "PH"
        "de" -> "DE"
        "fr" -> "FR"
        "es" -> "ES"
        "ja" -> "JP"
        "zh" -> "CN"
        "ko" -> "KR"
        "ru" -> "RU"
        "ar" -> "SA"
        else -> "US"
    }
}
