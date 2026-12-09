package com.adshield.pro.core.eval

/**
 * Turns a work window decision into WorkManager constraints (R8-02, Round 8).
 *
 * Constraints are the part of background work users actually feel: a request that says "any
 * network, no battery requirement" runs at the worst possible time. This keeps the mapping in one
 * place so both workers ask for the same, defensible conditions.
 */
object WorkSchedulingAdvice {

    enum class WorkKind { FILTER_SYNC, MAINTENANCE }

    data class Constraints(
        val requiresUnmeteredNetwork: Boolean,
        val requiresBatteryNotLow: Boolean,
        val requiresCharging: Boolean,
    )

    fun constraintsFor(
        kind: WorkKind,
        reading: WorkWindowPolicy.Reading,
        decision: WorkWindowPolicy.Decision,
    ): Constraints = when (kind) {
        WorkKind.FILTER_SYNC -> Constraints(
            // List downloads are small; a metered connection is acceptable, but never at low battery.
            requiresUnmeteredNetwork = false,
            requiresBatteryNotLow = true,
            requiresCharging = decision.verdict == WorkWindowPolicy.Verdict.DEFER_FOR_CHARGING,
        )
        WorkKind.MAINTENANCE -> Constraints(
            requiresUnmeteredNetwork = false,
            requiresBatteryNotLow = true,
            requiresCharging = decision.verdict == WorkWindowPolicy.Verdict.DEFER_FOR_CHARGING ||
                reading.powerSaveMode,
        )
    }

    fun describe(constraints: Constraints): String = buildString {
        append("runs when the network is available")
        if (constraints.requiresBatteryNotLow) append(", the battery is not low")
        if (constraints.requiresCharging) append(", and the device is charging")
    }
}
