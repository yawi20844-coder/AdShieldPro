package com.adshield.pro.core.optimizer

import java.util.Locale

/**
 * Talks about memory pressure without pretending to free memory Android owns (R7-05, Round 7).
 *
 * This app cannot reclaim other apps' RAM and will not claim to. What it can do is say how tight
 * the device is, what it already trimmed, and which of the user's own habits would help most.
 */
object RamPressureAdvice {

    enum class Level { HEALTHY, TIGHT, CRITICAL }

    data class Advice(
        val level: Level,
        val usagePercent: Float,
        val headline: String,
        val suggestions: List<String>,
    )

    const val TIGHT_PERCENT = 70f
    const val CRITICAL_PERCENT = 88f

    fun assess(availableBytes: Long, totalBytes: Long, isLowMemory: Boolean): Advice {
        if (totalBytes <= 0L) {
            return Advice(Level.HEALTHY, 0f, "Memory state unavailable.", emptyList())
        }
        val available = availableBytes.coerceIn(0L, totalBytes)
        val usage = ((totalBytes - available).toFloat() / totalBytes.toFloat()) * 100f
        val level = when {
            isLowMemory || usage >= CRITICAL_PERCENT -> Level.CRITICAL
            usage >= TIGHT_PERCENT -> Level.TIGHT
            else -> Level.HEALTHY
        }
        val suggestions = when (level) {
            Level.HEALTHY -> listOf(
                "Nothing to do: ${String.format(Locale.ROOT, "%.0f%%", usage)} of RAM is in use.",
            )
            Level.TIGHT -> listOf(
                "Close apps you are finished with from Recents; Android will keep your place in the rest.",
                "AdShield trims its own DNS cache and log retention on every boost.",
            )
            Level.CRITICAL -> listOf(
                "Memory is tight (${String.format(Locale.ROOT, "%.0f%%", usage)} used). Close a heavy game or editor before switching apps.",
                "AdShield will not kill other apps: that only makes Android reload them and costs more battery.",
                "If this repeats, restart the phone - background services recover their memory cleanly.",
            )
        }
        val headline = when (level) {
            Level.HEALTHY -> "Memory is healthy."
            Level.TIGHT -> "Memory is getting tight."
            Level.CRITICAL -> "Memory is critically low."
        }
        return Advice(level, usage, headline, suggestions)
    }
}
