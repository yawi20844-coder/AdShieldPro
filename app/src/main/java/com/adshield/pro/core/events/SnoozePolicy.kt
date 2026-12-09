package com.adshield.pro.core.events

import java.util.Locale

/**
 * Snoozing that ends (R9-04, Round 9).
 *
 * A snooze button that can be pressed forever is a mute button with better manners. Three snoozes
 * are allowed; after that the alert comes back with a different wording instead of quietly
 * disappearing, and a critical alert can only be snoozed once.
 */
object SnoozePolicy {

    val PRESETS_MINUTES = listOf(15, 60, 240)

    data class Verdict(
        val allowed: Boolean,
        val untilEpochMs: Long,
        val escalation: String,
    )

    const val MAX_SNOOZES = 3
    const val MAX_SNOOZES_CRITICAL = 1

    fun snooze(
        kind: AlertSeverityMap.Kind,
        nowEpochMs: Long,
        minutes: Int,
        previousSnoozes: Int,
    ): Verdict {
        val limit = if (AlertSeverityMap.severityOf(kind) == AlertSeverityMap.Severity.CRITICAL) {
            MAX_SNOOZES_CRITICAL
        } else {
            MAX_SNOOZES
        }
        val used = previousSnoozes.coerceAtLeast(0)
        if (used >= limit) {
            return Verdict(
                allowed = false,
                untilEpochMs = nowEpochMs,
                escalation = String.format(
                    Locale.ROOT,
                    "This alert has been snoozed %d time(s); it will keep showing until it is resolved.",
                    used,
                ),
            )
        }
        val clamped = minutes.coerceIn(PRESETS_MINUTES.first(), PRESETS_MINUTES.last())
        return Verdict(
            allowed = true,
            untilEpochMs = nowEpochMs + clamped * 60_000L,
            escalation = String.format(
                Locale.ROOT,
                "Snoozed for %d minutes (%d of %d).",
                clamped,
                used + 1,
                limit,
            ),
        )
    }
}
