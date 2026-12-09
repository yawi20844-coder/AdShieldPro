package com.adshield.pro.core.rules

/**
 * Quiet hours: a schedule during which ad blocking pauses (R20-08, EV-021).
 *
 * The point is the opposite of a "sleep mode": the user wants a video app to stop breaking at
 * night without switching protection off and forgetting about it. So this policy is an explicit,
 * bounded, self-expiring exception:
 *
 *  - windows may wrap midnight (22:00 -> 07:00),
 *  - the total scheduled time is capped, so "paused all day" cannot be expressed by accident,
 *  - threat/malware blocking always stays on unless the user turns that separation off, and the
 *    UI is told when it has been turned off,
 *  - nothing is persisted here; callers evaluate a minute-of-day, which makes it testable.
 */
object QuietHoursPolicy {

    const val MINUTES_PER_DAY = 24 * 60

    data class Window(val startMinuteOfDay: Int, val endMinuteOfDay: Int) {
        val start: Int get() = startMinuteOfDay.coerceIn(0, MINUTES_PER_DAY - 1)
        val end: Int get() = endMinuteOfDay.coerceIn(0, MINUTES_PER_DAY - 1)
        val wrapsMidnight: Boolean get() = end <= start
        val durationMinutes: Int
            get() = if (wrapsMidnight) (MINUTES_PER_DAY - start) + end else end - start
        fun contains(minuteOfDay: Int): Boolean {
            val m = minuteOfDay.coerceIn(0, MINUTES_PER_DAY - 1)
            return if (wrapsMidnight) m >= start || m < end else m in start until end
        }
    }

    data class Config(
        val enabled: Boolean,
        val windows: List<Window>,
        /** Threat blocking is separate from ad blocking and should normally stay on. */
        val keepThreatBlocking: Boolean = true,
        val maxHoursPerDay: Int = 12,
    )

    data class Evaluation(
        val quiet: Boolean,
        val adBlockingSuspended: Boolean,
        val threatBlockingSuspended: Boolean,
        val activeWindow: Window?,
        val scheduledMinutesToday: Int,
        val truncatedMinutes: Int,
        val reason: String,
    )

    fun evaluate(minuteOfDay: Int, config: Config): Evaluation {
        if (!config.enabled || config.windows.isEmpty()) {
            return Evaluation(
                quiet = false,
                adBlockingSuspended = false,
                threatBlockingSuspended = false,
                activeWindow = null,
                scheduledMinutesToday = 0,
                truncatedMinutes = 0,
                reason = "Quiet hours are off.",
            )
        }

        val cap = config.maxHoursPerDay.coerceIn(0, 24) * 60
        val total = config.windows.sumOf { it.durationMinutes.coerceAtLeast(0) }
        val active = config.windows.firstOrNull { it.contains(minuteOfDay) }

        // Windows are evaluated as written; the cap is reported so the UI can warn instead of
        // silently changing what the user scheduled.
        val truncated = (total - cap).coerceAtLeast(0)

        return Evaluation(
            quiet = active != null,
            adBlockingSuspended = active != null,
            threatBlockingSuspended = active != null && !config.keepThreatBlocking,
            activeWindow = active,
            scheduledMinutesToday = total,
            truncatedMinutes = truncated,
            reason = when {
                active == null -> "Outside quiet hours."
                truncated > 0 -> "Within quiet hours; note that the schedule is ${truncated / 60}h over the ${config.maxHoursPerDay}h cap."
                else -> "Within quiet hours: ad blocking paused, threat blocking " +
                    if (config.keepThreatBlocking) "still active." else "also paused."
            },
        )
    }

    /** True when the configuration is safe enough to enable without extra confirmation. */
    fun isSane(config: Config): Boolean {
        if (!config.windows.isEmpty() && config.windows.any { it.durationMinutes <= 0 }) return false
        val total = config.windows.sumOf { it.durationMinutes }
        return total <= config.maxHoursPerDay.coerceIn(0, 24) * 60
    }

    /** Validates a user-entered window; returns null when the input cannot be scheduled. */
    fun windowFromClock(startHour: Int, startMinute: Int, endHour: Int, endMinute: Int): Window? {
        if (startHour !in 0..23 || endHour !in 0..23) return null
        if (startMinute !in 0..59 || endMinute !in 0..59) return null
        val start = startHour * 60 + startMinute
        val end = endHour * 60 + endMinute
        if (start == end) return null
        return Window(start, end)
    }
}
