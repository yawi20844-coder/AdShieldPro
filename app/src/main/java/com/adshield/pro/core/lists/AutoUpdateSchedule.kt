package com.adshield.pro.core.lists

import java.util.Locale

/**
 * Turns the user's "update every N hours" into a schedule the device can actually honour
 * (R5-06, Round 5).
 *
 * A fixed 6-hour poll on a metered connection at 15% battery is how background sync earns a
 * reputation for battery drain. The interval is clamped to WorkManager's minimum, stretched when
 * the device is constrained, and never allowed to become so long that a list goes stale.
 */
object AutoUpdateSchedule {

    const val MIN_HOURS = 6
    const val MAX_HOURS = 168

    data class Constraints(
        val metered: Boolean = false,
        val batteryPercent: Int = 100,
        val charging: Boolean = false,
        val powerSaveMode: Boolean = false,
    )

    data class Plan(
        val intervalHours: Int,
        val requiresCharging: Boolean,
        val requiresUnmetered: Boolean,
        val reason: String,
    )

    fun plan(requestedHours: Int, constraints: Constraints = Constraints()): Plan {
        val requested = requestedHours.coerceIn(MIN_HOURS, MAX_HOURS)
        if (constraints.powerSaveMode || constraints.batteryPercent < 15) {
            return Plan(
                intervalHours = (requested * 2).coerceAtMost(MAX_HOURS),
                requiresCharging = true,
                requiresUnmetered = false,
                reason = String.format(
                    Locale.ROOT,
                    "Battery at %d%%%s: sync waits for charging and runs at half the requested rate.",
                    constraints.batteryPercent.coerceIn(0, 100),
                    if (constraints.powerSaveMode) " with battery saver on" else "",
                ),
            )
        }
        if (constraints.metered && !constraints.charging) {
            return Plan(
                intervalHours = (requested.coerceAtLeast(24)),
                requiresCharging = false,
                requiresUnmetered = false,
                reason = "On mobile data: list downloads are spaced out to at least once a day.",
            )
        }
        return Plan(
            intervalHours = requested,
            requiresCharging = false,
            requiresUnmetered = false,
            reason = "Requested schedule is affordable right now.",
        )
    }

    fun describe(plan: Plan): String = String.format(
        Locale.ROOT,
        "Every %d hours%s%s. %s",
        plan.intervalHours,
        if (plan.requiresCharging) ", only while charging" else "",
        if (plan.requiresUnmetered) ", only on Wi-Fi" else "",
        plan.reason,
    )
}
