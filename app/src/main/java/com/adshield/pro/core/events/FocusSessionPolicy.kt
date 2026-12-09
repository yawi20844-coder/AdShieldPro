package com.adshield.pro.core.events

import java.util.Locale

/**
 * A focus session that actually ends (R9-03, Round 9).
 *
 * Focus modes that never expire are how a phone ends up silently not protecting its owner. This has
 * fixed durations, a hard cap, and an explicit end time so the session cannot outlive the intent.
 */
object FocusSessionPolicy {

    val PRESETS_MINUTES = listOf(25, 50, 90)
    const val MIN_MINUTES = 5
    const val MAX_MINUTES = 240

    data class Session(
        val startedAtEpochMs: Long,
        val plannedMinutes: Int,
    ) {
        val endsAtEpochMs: Long get() = startedAtEpochMs + plannedMinutes * 60_000L
    }

    data class State(
        val active: Boolean,
        val plannedMinutes: Int,
        val remainingMinutes: Int,
        val summary: String,
    )

    fun start(plannedMinutes: Int, startedAtEpochMs: Long): Session =
        Session(startedAtEpochMs, plannedMinutes.coerceIn(MIN_MINUTES, MAX_MINUTES))

    fun state(session: Session?, nowEpochMs: Long): State {
        if (session == null) return State(false, 0, 0, "No focus session.")
        val remainingMs = session.endsAtEpochMs - nowEpochMs
        if (remainingMs <= 0L) return State(false, session.plannedMinutes, 0, "Focus session finished.")
        val remainingMinutes = ((remainingMs + 59_999L) / 60_000L).toInt()
        return State(
            active = true,
            plannedMinutes = session.plannedMinutes,
            remainingMinutes = remainingMinutes,
            summary = String.format(
                Locale.ROOT,
                "Focus: %d of %d minutes left.",
                remainingMinutes,
                session.plannedMinutes,
            ),
        )
    }

    /** Critical alerts may still break through; everything else waits. */
    fun mayInterrupt(kind: AlertSeverityMap.Kind): Boolean =
        AlertSeverityMap.severityOf(kind) == AlertSeverityMap.Severity.CRITICAL
}
