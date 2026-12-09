package com.adshield.pro.core.presentation

/**
 * Honours "remove animations" and battery saver (R10-05, Round 10).
 *
 * Animations that ignore the system setting are a vestibular-trigger and a battery cost at the same
 * time. Durations collapse to zero when motion is off, stay short when the device is saving power,
 * and only use the full duration otherwise.
 */
object ReducedMotionPolicy {

    const val FULL_MS = 300
    const val SHORT_MS = 120
    const val NONE_MS = 0

    data class Plan(val durationMs: Int, val reason: String) {
        val animates: Boolean get() = durationMs > 0
    }

    fun plan(animatorDurationScale: Float, powerSaveMode: Boolean = false): Plan = when {
        animatorDurationScale <= 0.01f -> Plan(NONE_MS, "Animations are turned off in system settings.")
        animatorDurationScale < 0.75f -> Plan(SHORT_MS, "System animation scale is reduced.")
        powerSaveMode -> Plan(SHORT_MS, "Battery saver is on, so transitions are shortened.")
        else -> Plan(FULL_MS, "")
    }
}
