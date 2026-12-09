package com.adshield.pro.core.eval

/**
 * Decides how much background work is affordable right now (R20-11, EV-024).
 *
 * AdShield's own workers (list sync, analytics flush, optimizer clean-up) run on a fixed schedule
 * regardless of device state, which is exactly the pattern that gets VPN apps killed by the
 * system's battery manager on cheap phones. This maps device readings to a conservative budget:
 * every interval is clamped, "suspend" is a real answer, and the reasoning is returned so the
 * Battery screen can explain itself instead of showing a mystery number.
 */
object BatteryBudgetPlanner {

    enum class Thermal { COLD, NORMAL, WARM, HOT, UNKNOWN }

    data class Reading(
        val batteryPercent: Int,
        val charging: Boolean,
        val powerSaveMode: Boolean = false,
        val thermal: Thermal = Thermal.UNKNOWN,
        val dozeActive: Boolean = false,
        val meteredNetwork: Boolean = false,
    )

    data class Budget(
        val syncIntervalMinutes: Int,
        val allowAnalyticsFlush: Boolean,
        val allowOptimizerScan: Boolean,
        val maxConcurrentWorkers: Int,
        val suspendAll: Boolean,
        val rationale: String,
    )

    /** Hard limits: no worker may be asked to run more often than this. */
    const val MIN_INTERVAL_MINUTES = 15
    const val MAX_INTERVAL_MINUTES = 12 * 60

    fun plan(reading: Reading): Budget {
        val battery = reading.batteryPercent.coerceIn(0, 100)

        if (reading.thermal == Thermal.HOT) {
            return Budget(
                syncIntervalMinutes = 4 * 60,
                allowAnalyticsFlush = false,
                allowOptimizerScan = false,
                maxConcurrentWorkers = 1,
                suspendAll = true,
                rationale = "Device is hot; all background work is suspended until it cools down.",
            )
        }

        if (reading.charging) {
            return clamped(
                interval = 30,
                analytics = true,
                optimizer = battery >= 15,
                workers = 2,
                rationale = "Charging: the cheapest possible time to refresh lists and flush analytics.",
            )
        }

        if (battery < 10 && !reading.charging) {
            return Budget(
                syncIntervalMinutes = MAX_INTERVAL_MINUTES,
                allowAnalyticsFlush = false,
                allowOptimizerScan = false,
                maxConcurrentWorkers = 1,
                suspendAll = true,
                rationale = "Battery below 10%; background work suspended so protection itself keeps the budget.",
            )
        }

        if (reading.powerSaveMode || battery < 20) {
            return clamped(
                interval = 6 * 60,
                analytics = false,
                optimizer = false,
                workers = 1,
                rationale = if (reading.powerSaveMode) {
                    "Battery saver is on: only the filter list is refreshed, infrequently."
                } else {
                    "Battery under 20%: minimum background activity."
                },
            )
        }

        if (reading.thermal == Thermal.WARM || battery < 50) {
            return clamped(
                interval = if (reading.meteredNetwork) 180 else 120,
                analytics = false,
                optimizer = false,
                workers = 1,
                rationale = if (reading.thermal == Thermal.WARM) {
                    "Device is warm: work is spread out to avoid adding heat."
                } else {
                    "Battery under 50%: balanced schedule."
                },
            )
        }

        return clamped(
            interval = if (reading.meteredNetwork) 90 else 60,
            analytics = true,
            optimizer = true,
            workers = 2,
            rationale = if (reading.dozeActive) {
                "Charged and idle: work is deferred to a maintenance window."
            } else if (reading.meteredNetwork) {
                "Metered network: downloads stay infrequent, local analysis is allowed."
            } else {
                "Healthy battery and thermal state: normal schedule."
            },
        )
    }

    private fun clamped(interval: Int, analytics: Boolean, optimizer: Boolean, workers: Int, rationale: String) =
        Budget(
            syncIntervalMinutes = interval.coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES),
            allowAnalyticsFlush = analytics,
            allowOptimizerScan = optimizer,
            maxConcurrentWorkers = workers.coerceIn(1, 3),
            suspendAll = false,
            rationale = rationale,
        )
}
