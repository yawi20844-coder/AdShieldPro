package com.adshield.pro.core.power

/**
 * Decides whether a background task should run *now*, run in a reduced form, wait, or wait for a
 * charger (R08-F04).
 *
 * The app currently schedules work with coarse WorkManager constraints only. That cannot express the
 * decisions that actually save battery: a database compaction does not need to run on a phone at 12%
 * in the user's pocket, but a security-list refresh should not wait a week either. Worse, no code in
 * the repository reads battery-saver or thermal state at all (`isPowerSaveMode` and
 * `isThermalStatus` appear zero times), so the app ignores the two signals Android offers precisely
 * for this purpose.
 *
 * Three rules shape this policy:
 *
 *  1. **Filtering is never negotiable.** [TaskClass.DNS_CRITICAL] always returns
 *     [Action.RUN]. A blocker that reduces protection to save battery is broken by design, and the
 *     test suite asserts that no input can defer it — including a hot, unplugged phone at 1%.
 *  2. **Deferral must expire.** Every deferrable task declares [TaskClass.maxDeferralMs]. Retention
 *     pruning is a privacy control and list freshness is a security control; "wait for the charger"
 *     must not become "never". When the window expires the task runs anyway and says why.
 *  3. **Reduction before cancellation.** Analysis and refresh work degrade to a cheaper form before
 *     being deferred, because a stale-but-present result is usually better than none.
 *
 * Pure by design: the Android signals (battery level, saver, thermal, metering) are *input*, so the
 * whole matrix is testable on a JVM without a device or an emulator.
 */
object PowerBudgetPolicy {

    enum class TaskClass(val maxDeferralMs: Long) {
        /** DNS answer path: never deferred, never reduced. */
        DNS_CRITICAL(0L),

        /** Retention pruning, DB maintenance, evidence compaction. */
        MAINTENANCE(7L * 24 * 60 * 60 * 1000),

        /** Blocklist synchronisation. */
        LIST_SYNC(72L * 60 * 60 * 1000),

        /** Checking for a newer signed release. */
        UPDATE_CHECK(48L * 60 * 60 * 1000),

        /** Threat analysis beyond what the query path requires. */
        ANALYSIS(24L * 60 * 60 * 1000),

        /** User-initiated export. */
        EXPORT(Long.MAX_VALUE),

        /** In-app browser work (non-DNS). */
        BROWSER(0L)
    }

    enum class Thermal { NONE, LIGHT, MODERATE, SEVERE }

    data class Device(
        val charging: Boolean,
        /** 0..100, or -1 when the platform did not report a battery level. */
        val batteryPercent: Int,
        val powerSaveMode: Boolean = false,
        val thermal: Thermal = Thermal.NONE,
        /** True when the current network is unmetered (Wi-Fi, Ethernet). */
        val unmetered: Boolean = true,
        val screenOn: Boolean = true,
        /** True inside a Doze maintenance window or when the device is idle-restricted. */
        val doze: Boolean = false
    )

    enum class Action {
        /** Run as normal. */
        RUN,

        /** Run with reduced depth/volume, and say so. */
        RUN_REDUCED,

        /** Do not run now; re-evaluate when the device state changes. */
        DEFER,

        /** Do not run on battery; wait for charging (subject to the deferral window). */
        DEFER_UNTIL_CHARGING,

        /** Do not run at all in this state. */
        SKIP
    }

    data class Decision(
        val action: Action,
        val reasons: List<String>,
        /** What would change the answer, for the UI/diagnostics. Never a promise. */
        val retryWhen: String? = null
    ) {
        val runsNow: Boolean get() = action == Action.RUN || action == Action.RUN_REDUCED
    }

    /** Battery level below which optional work stops entirely. */
    const val CRITICAL_BATTERY_PERCENT = 5

    /** Battery level below which only reduced work is permitted. */
    const val LOW_BATTERY_PERCENT = 20

    /** Battery level below which large downloads wait for a charger. */
    const val METERED_SYNC_MIN_PERCENT = 30

    fun decide(task: TaskClass, device: Device, deferralExpired: Boolean = false): Decision {
        // Rule 1: filtering is exempt from every power consideration.
        if (task == TaskClass.DNS_CRITICAL) {
            return Decision(Action.RUN, listOf("DNS filtering is never gated by power state"))
        }

        // Rule 2: an expired deferral always runs, because the task enforces a guarantee.
        if (deferralExpired && task.maxDeferralMs > 0L) {
            return Decision(
                Action.RUN,
                listOf("maximum deferral for ${task.name} expired; running to keep its guarantee"),
                retryWhen = null
            )
        }

        val battery = if (device.batteryPercent < 0) null else device.batteryPercent
        val reasons = ArrayList<String>()

        if (!device.charging && battery != null) {
            if (battery <= CRITICAL_BATTERY_PERCENT) {
                return Decision(
                    Action.SKIP,
                    listOf("battery at $battery% and not charging; only DNS filtering is kept"),
                    retryWhen = "charging or battery above $CRITICAL_BATTERY_PERCENT%"
                )
            }
        }

        if (device.thermal == Thermal.SEVERE) {
            if (task == TaskClass.EXPORT) {
                return Decision(
                    Action.SKIP,
                    listOf("device is thermally throttled; export would add load"),
                    retryWhen = "device has cooled down"
                )
            }
            if (task != TaskClass.BROWSER) {
                return Decision(
                    Action.DEFER,
                    listOf("device is thermally throttled; deferring ${task.name.lowercase()}"),
                    retryWhen = "thermal status below SEVERE"
                )
            }
        }

        return when (task) {
            // Handled above; kept so the when stays exhaustive.
            TaskClass.DNS_CRITICAL -> Decision(Action.RUN, listOf("DNS filtering is never gated by power state"))

            TaskClass.MAINTENANCE -> {
                if (device.doze) {
                    return Decision(
                        Action.DEFER,
                        listOf("inside a Doze window; maintenance waits for an active maintenance window"),
                        retryWhen = "maintenance window or device wake"
                    )
                }
                if (!device.charging) {
                    return Decision(
                        Action.DEFER_UNTIL_CHARGING,
                        listOf("maintenance is I/O heavy and the device is on battery"),
                        retryWhen = "charging"
                    )
                }
                if (device.thermal != Thermal.NONE) {
                    reasons.add("device is warm; maintenance runs but is not urgent")
                }
                return Decision(Action.RUN, reasons.ifEmpty { listOf("charging and cool; maintenance may run") })
            }

            TaskClass.LIST_SYNC -> {
                if (device.powerSaveMode) {
                    return Decision(
                        Action.DEFER,
                        listOf("battery saver is on; list sync waits"),
                        retryWhen = "battery saver off or charging"
                    )
                }
                if (!device.unmetered && battery != null && battery < METERED_SYNC_MIN_PERCENT) {
                    return Decision(
                        Action.DEFER,
                        listOf("metered network at $battery%; a full list download can wait"),
                        retryWhen = "unmetered network or battery above $METERED_SYNC_MIN_PERCENT%"
                    )
                }
                return Decision(Action.RUN, listOf("sync permitted (metered=${!device.unmetered}, saver=${device.powerSaveMode})"))
            }

            TaskClass.UPDATE_CHECK -> {
                if (device.powerSaveMode) {
                    return Decision(
                        Action.DEFER,
                        listOf("battery saver is on; the update check waits"),
                        retryWhen = "battery saver off"
                    )
                }
                if (!device.unmetered && battery != null && battery < LOW_BATTERY_PERCENT) {
                    return Decision(
                        Action.DEFER,
                        listOf("metered network at $battery%; the update check waits"),
                        retryWhen = "unmetered network or higher battery"
                    )
                }
                return Decision(Action.RUN, listOf("update check permitted"), retryWhen = null)
            }

            TaskClass.ANALYSIS -> {
                if (device.thermal == Thermal.MODERATE || device.powerSaveMode) {
                    return Decision(
                        Action.RUN_REDUCED,
                        listOf("analysis runs in reduced depth (thermal=${device.thermal}, saver=${device.powerSaveMode})"),
                        retryWhen = "cooler device or battery saver off for full depth"
                    )
                }
                if (!device.charging && battery != null && battery < LOW_BATTERY_PERCENT) {
                    return Decision(
                        Action.RUN_REDUCED,
                        listOf("battery at $battery%; analysis runs in reduced depth"),
                        retryWhen = "charging or battery above $LOW_BATTERY_PERCENT%"
                    )
                }
                return Decision(Action.RUN, listOf("analysis permitted at full depth"))
            }

            TaskClass.EXPORT -> {
                return Decision(
                    Action.RUN,
                    listOf("export is user-initiated and bounded"),
                    retryWhen = null
                )
            }

            TaskClass.BROWSER -> {
                if (!device.screenOn) {
                    return Decision(
                        Action.DEFER,
                        listOf("screen is off; browser work pauses"),
                        retryWhen = "screen on"
                    )
                }
                return Decision(Action.RUN, listOf("browser active on screen"))
            }
        }
    }

    /** Short human-readable summary of the whole policy, for the settings screen (R08-F25). */
    fun describeForUsers(): List<String> = listOf(
        "Ad blocking (DNS): always on, regardless of battery or charging state.",
        "List refresh: at most daily; waits for Wi-Fi when the battery is low.",
        "Update check: at most daily; waits when battery saver is on.",
        "Maintenance and cleanup: prefers charging; never postponed beyond a week.",
        "Threat analysis: reduced depth on low battery, battery saver or a warm device.",
        "At 5% battery or below: only DNS filtering continues."
    )
}
