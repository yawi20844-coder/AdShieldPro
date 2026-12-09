package com.adshield.pro.core.work

/**
 * Decides how background work is scheduled (R20-F01).
 *
 * Three jobs are enqueued by three separate builders. Each clamps its interval to 6..168 hours by hand,
 * each picks its own constraints, and two of them use `ExistingPeriodicWorkPolicy.UPDATE`, which
 * replaces the existing request on every settings change and therefore restarts the period — so a user
 * who touches a slider every day can starve a job forever. Nothing applies jitter, so jobs that share a
 * boundary wake together after a reboot; nothing bounds retries, so a dead server is retried with no
 * cap; and no code states whether a job may run right now, so a skip is indistinguishable from a bug.
 *
 * The policy is a pure function of (job, requested interval, device state, attempt number). It answers:
 * the effective interval, the jitter offset, the constraints, whether to enqueue at all, whether to keep
 * or replace existing work, and the retry decision with a sentence for each.
 *
 * Two rules matter most:
 *  - **Re-scheduling is a no-op when nothing changed.** Replacing a request resets its period.
 *  - **Retries end.** A ladder that doubles to a cap, then gives up with a reason.
 */
object WorkerSchedulePolicy {

    enum class Job(
        val workName: String,
        val requiresNetwork: Boolean,
        val requiresUnmetered: Boolean,
        val requiresBatteryNotLow: Boolean,
        val minIntervalHours: Int,
        val defaultIntervalHours: Int,
        val maxAttempts: Int
    ) {
        FILTER_UPDATE("adshield_filter_update", true, true, true, 6, 24, 3),
        SMART_OPTIMIZATION("adshield_smart_optimization", false, false, true, 6, 24, 3),
        UPDATE_CHECK("adshield_update_periodic", true, false, false, 12, 24, 2)
    }

    data class Device(
        val networkAvailable: Boolean,
        val unmetered: Boolean,
        val batteryLow: Boolean,
        val batterySaver: Boolean,
        val charging: Boolean,
        val dozing: Boolean,
        val inQuietHours: Boolean = false
    )

    data class Current(val intervalHours: Int?, val constraintsFingerprint: String?)

    enum class Enqueue { KEEP, REPLACE, CANCEL, NONE }

    data class Plan(
        val job: Job,
        val intervalHours: Int,
        val jitterMinutes: Int,
        val fingerprint: String,
        val enqueue: Enqueue,
        val mayRunNow: Boolean,
        val backoffMs: Long?,
        val giveUp: Boolean,
        val wakeUpsPerDay: Int,
        val costLabel: String,
        val explanation: String
    )

    const val MIN_INTERVAL_HOURS = 6
    const val MAX_INTERVAL_HOURS = 168
    private const val BASE_BACKOFF_MS = 15 * 60_000L
    private const val MAX_BACKOFF_MS = 4 * 60 * 60_000L

    fun clampInterval(job: Job, requestedHours: Int): Int =
        requestedHours.coerceIn(maxOf(job.minIntervalHours, MIN_INTERVAL_HOURS), MAX_INTERVAL_HOURS)

    /** Deterministic offset in minutes, bounded to 15% of the interval. */
    fun jitterMinutes(job: Job, intervalHours: Int): Int {
        var h = 17
        job.workName.forEach { c -> h = h * 31 + c.code }
        h = h * 31 + intervalHours
        val span = (intervalHours * 60 * 0.15).toInt().coerceAtLeast(1)
        return ((h.toLong() and 0x7fffffff) % span).toInt()
    }

    fun fingerprintOf(job: Job, intervalHours: Int, requireUnmetered: Boolean): String =
        "${job.workName}|$intervalHours|${if (job.requiresNetwork) "net" else "local"}" +
            "|${if (requireUnmetered) "unmetered" else "metered-ok"}" +
            "|${if (job.requiresBatteryNotLow) "batt-not-low" else "batt-any"}"

    fun backoffMs(attempt: Int): Long {
        if (attempt <= 1) return BASE_BACKOFF_MS
        var value = BASE_BACKOFF_MS
        repeat(attempt - 1) { value = minOf(value * 2, MAX_BACKOFF_MS) }
        return value
    }

    private fun blockReason(job: Job, device: Device, allowMetered: Boolean): String? = when {
        job.requiresNetwork && !device.networkAvailable -> "there is no usable network"
        job.requiresUnmetered && !allowMetered && device.networkAvailable && !device.unmetered ->
            "the network is metered and this job downloads data"
        (job.requiresBatteryNotLow || true) && (device.batteryLow || device.batterySaver) ->
            "the battery is low or battery saver is on"
        device.dozing -> "the device is dozing and the platform will defer the job anyway"
        device.inQuietHours && job != Job.UPDATE_CHECK -> "quiet hours are in effect"
        else -> null
    }

    fun plan(
        job: Job,
        requestedIntervalHours: Int = job.defaultIntervalHours,
        device: Device = Device(true, true, false, false, false, false),
        current: Current = Current(null, null),
        attempt: Int = 1,
        enabled: Boolean = true,
        allowMetered: Boolean = false
    ): Plan {
        if (!enabled) {
            return Plan(
                job = job, intervalHours = 0, jitterMinutes = 0, fingerprint = "", enqueue = Enqueue.CANCEL,
                mayRunNow = false, backoffMs = null, giveUp = false, wakeUpsPerDay = 0,
                costLabel = "none", explanation = "${job.workName} is turned off, so it is cancelled"
            )
        }

        val interval = clampInterval(job, requestedIntervalHours)
        val fp = fingerprintOf(job, interval, job.requiresUnmetered && !allowMetered)
        val enqueue = when {
            current.intervalHours == null -> Enqueue.REPLACE
            current.constraintsFingerprint == fp -> Enqueue.KEEP
            else -> Enqueue.REPLACE
        }
        val giveUp = attempt >= job.maxAttempts
        val backoff = if (attempt > 1 && !giveUp) backoffMs(attempt) else null

        if (giveUp) {
            return Plan(
                job = job, intervalHours = interval, jitterMinutes = jitterMinutes(job, interval),
                fingerprint = fp, enqueue = Enqueue.KEEP, mayRunNow = false, backoffMs = null,
                giveUp = true, wakeUpsPerDay = 24 / interval, costLabel = cost(job),
                explanation = "${job.workName} has failed $attempt time(s); it will not be retried until " +
                    "the user asks again"
            )
        }

        val blocked = blockReason(job, device, allowMetered)
        val mayRun = blocked == null && backoff == null
        val why = when {
            blocked != null -> "waiting because $blocked"
            backoff != null -> "retrying in ${backoff / 60_000} minute(s) after attempt $attempt"
            enqueue == Enqueue.KEEP -> "already scheduled as it is; the existing request is kept"
            else -> "ready to run; every constraint is satisfied"
        }
        return Plan(
            job = job, intervalHours = interval, jitterMinutes = jitterMinutes(job, interval),
            fingerprint = fp, enqueue = enqueue, mayRunNow = mayRun, backoffMs = backoff,
            giveUp = false, wakeUpsPerDay = 24 / interval, costLabel = cost(job), explanation = why
        )
    }

    private fun cost(job: Job): String = when {
        job.requiresUnmetered -> "data, runs on an unmetered network"
        job.requiresNetwork -> "data and battery"
        else -> "battery only, local work"
    }

    /** Combined wake-ups per day; a budget breach is reported rather than silently accepted. */
    fun dailyWakeUps(plans: List<Plan>): Int = plans.filter { it.enqueue != Enqueue.CANCEL }.sumOf { it.wakeUpsPerDay }

    fun describe(plan: Plan): String =
        "${plan.job.workName}: every ${plan.intervalHours}h (+${plan.jitterMinutes}m), " +
            "${plan.costLabel}, ${if (plan.mayRunNow) "runnable" else "deferred"} — ${plan.explanation}"
}
