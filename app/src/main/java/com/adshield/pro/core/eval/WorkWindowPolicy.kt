package com.adshield.pro.core.eval

import java.util.Locale

/**
 * One answer to "may background work run right now?" (R8-01, Round 8).
 *
 * Each worker used to make its own judgement, or none. Two different answers to the same question
 * is how a phone ends up syncing at 4% battery in one place and deferring in another. This is the
 * single rule both workers consult, with the reason kept so the user can be told.
 */
object WorkWindowPolicy {

    enum class Verdict { ALLOW, DEFER_FOR_CHARGING, DEFER_FOR_BATTERY, DEFER_FOR_THERMAL, DEFER_FOR_POWER_SAVE }

    data class Reading(
        val batteryPercent: Int = 100,
        val charging: Boolean = false,
        val powerSaveMode: Boolean = false,
        val thermalStatus: Int = 0, // android.os.PowerManager.THERMAL_STATUS_* scale: 0 none … 6 shutdown
        val networkAvailable: Boolean = true,
    )

    data class Decision(val verdict: Verdict, val reason: String) {
        val mayRun: Boolean get() = verdict == Verdict.ALLOW
    }

    /** Below this, only charging work is worth waking the device for. */
    const val MIN_BATTERY_PERCENT = 15
    /** At or above this thermal status, heavy maintenance waits. */
    const val THERMAL_STATUS_SEVERE = 3

    fun decide(reading: Reading, workIsHeavy: Boolean = false): Decision {
        if (!reading.networkAvailable && workIsHeavy) {
            return Decision(Verdict.DEFER_FOR_BATTERY, "No usable network right now.")
        }
        if (reading.thermalStatus >= THERMAL_STATUS_SEVERE) {
            return Decision(
                Verdict.DEFER_FOR_THERMAL,
                "The device is warm (thermal status ${reading.thermalStatus}); maintenance waits until it cools.",
            )
        }
        if (reading.batteryPercent < MIN_BATTERY_PERCENT && !reading.charging) {
            return Decision(
                Verdict.DEFER_FOR_CHARGING,
                String.format(
                    Locale.ROOT,
                    "Battery is at %d%%; this waits until you plug in.",
                    reading.batteryPercent.coerceIn(0, 100),
                ),
            )
        }
        if (reading.powerSaveMode && workIsHeavy) {
            return Decision(
                Verdict.DEFER_FOR_POWER_SAVE,
                "Battery saver is on, so heavy maintenance is paused to protect your day.",
            )
        }
        return Decision(Verdict.ALLOW, "")
    }
}
