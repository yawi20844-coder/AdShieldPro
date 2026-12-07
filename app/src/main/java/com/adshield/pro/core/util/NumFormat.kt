package com.adshield.pro.core.util

import java.util.Locale

/**
 * Locale-independent number formatting.
 *
 * Why this is a security-adjacent module rather than a utility: every user-visible number in this
 * platform is a *claim about risk*. `com.adshield.pro.core.util.NumFormat.fixed(x, 1)` uses the default locale, so on a device
 * configured for German, French or Portuguese the same confidence renders as "87,5%" and on
 * Turkish/Farsi contexts can render differently again. Strings like these are also embedded in
 * canonical JSON evidence records, where a comma decimal separator silently produces invalid JSON.
 *
 * Everything here formats through [Locale.ROOT]. There is no dynamic-locale variant on purpose:
 * callers that need localisation must render localised text in the UI layer, not in evidence.
 */
object NumFormat {

    fun fixed(value: Double, decimals: Int): String =
        String.format(Locale.ROOT, "%.${decimals.coerceIn(0, 6)}f", value)

    /** Percentage with one decimal, e.g. "87.5%". */
    fun percent(fraction: Double, decimals: Int = 1): String = fixed(fraction * 100.0, decimals) + "%"

    /** Clock time HH:MM:SS, always 24-hour and always the same digits regardless of locale. */
    fun clock(ms: Long): String {
        val seconds = (ms / 1000) % 86_400
        return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60)
    }

    /** Compact byte size: "1.4 MB". */
    fun bytes(size: Long): String {
        if (size < 1024) return "$size B"
        val units = listOf("KB", "MB", "GB", "TB")
        var value = size.toDouble() / 1024.0
        var unitIndex = 0
        while (value >= 1024.0 && unitIndex < units.lastIndex) {
            value /= 1024.0; unitIndex++
        }
        return fixed(value, 1) + " " + units[unitIndex]
    }
}
