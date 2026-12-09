package com.adshield.pro.core

import com.adshield.pro.core.work.WorkerSchedulePolicy
import com.adshield.pro.core.work.WorkerSchedulePolicy.Device
import com.adshield.pro.core.work.WorkerSchedulePolicy.Enqueue
import com.adshield.pro.core.work.WorkerSchedulePolicy.Job
import com.adshield.pro.core.work.WorkerSchedulePolicy.Current
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R20-F01. The defect being prevented: three builders re-scheduling themselves with
 * `UPDATE` on every settings change (restarting the period), no jitter, and unbounded retries.
 */
class WorkerSchedulePolicyTest {

    private val idle = Device(
        networkAvailable = true, unmetered = true, batteryLow = false,
        batterySaver = false, charging = false, dozing = false
    )

    @Test
    fun intervalsAreClampedToTheDocumentedBounds() {
        assertEquals(6, WorkerSchedulePolicy.clampInterval(Job.FILTER_UPDATE, 1))
        assertEquals(168, WorkerSchedulePolicy.clampInterval(Job.FILTER_UPDATE, 10_000))
        assertEquals(24, WorkerSchedulePolicy.clampInterval(Job.FILTER_UPDATE, 24))
    }

    @Test
    fun theUpdateCheckHasADailyCadence() {
        val plan = WorkerSchedulePolicy.plan(Job.UPDATE_CHECK, device = idle)
        assertEquals(24, plan.intervalHours)
        assertEquals(1, plan.wakeUpsPerDay)
    }

    @Test
    fun jitterIsDeterministicAndBounded() {
        val a = WorkerSchedulePolicy.jitterMinutes(Job.FILTER_UPDATE, 24)
        val b = WorkerSchedulePolicy.jitterMinutes(Job.FILTER_UPDATE, 24)
        assertEquals(a, b)
        assertTrue("jitter must stay under 15% of 24h", a < 24 * 60 * 0.15)
        assertTrue(a >= 0)
    }

    @Test
    fun differentJobsGetDifferentOffsets() {
        val filter = WorkerSchedulePolicy.jitterMinutes(Job.FILTER_UPDATE, 24)
        val optimiser = WorkerSchedulePolicy.jitterMinutes(Job.SMART_OPTIMIZATION, 24)
        assertTrue("two jobs must not wake together", filter != optimiser)
    }

    @Test
    fun jitterNeverExceedsTheInterval() {
        listOf(6, 12, 24, 168).forEach { hours ->
            assertTrue(WorkerSchedulePolicy.jitterMinutes(Job.FILTER_UPDATE, hours) < hours * 60)
        }
    }

    @Test
    fun anUnchangedScheduleIsKeptRatherThanReplaced() {
        val first = WorkerSchedulePolicy.plan(Job.FILTER_UPDATE, 24, idle)
        val second = WorkerSchedulePolicy.plan(
            Job.FILTER_UPDATE, 24, idle,
            current = Current(first.intervalHours, first.fingerprint)
        )
        assertEquals(Enqueue.KEEP, second.enqueue)
        assertTrue(second.explanation.contains("kept"))
    }

    @Test
    fun aChangedIntervalReplacesTheRequest() {
        val decision = WorkerSchedulePolicy.plan(
            Job.FILTER_UPDATE, 12, idle, current = Current(24, "stale")
        )
        assertEquals(Enqueue.REPLACE, decision.enqueue)
    }

    @Test
    fun aMissingCurrentScheduleIsAReplaceNotAKeep() {
        assertEquals(Enqueue.REPLACE, WorkerSchedulePolicy.plan(Job.FILTER_UPDATE, 24, idle).enqueue)
    }

    @Test
    fun aDisabledJobIsCancelledAndNeverRuns() {
        val plan = WorkerSchedulePolicy.plan(Job.SMART_OPTIMIZATION, device = idle, enabled = false)
        assertEquals(Enqueue.CANCEL, plan.enqueue)
        assertFalse(plan.mayRunNow)
        assertTrue(plan.explanation.contains("turned off"))
        assertEquals(0, plan.wakeUpsPerDay)
    }

    @Test
    fun aJobThatNeedsNetworkWaitsWithoutIt() {
        val plan = WorkerSchedulePolicy.plan(Job.FILTER_UPDATE, 24, idle.copy(networkAvailable = false))
        assertFalse(plan.mayRunNow)
        assertTrue(plan.explanation.contains("no usable network"))
    }

    @Test
    fun theFilterDownloadDoesNotRunOnAMeteredNetworkByDefault() {
        val metered = idle.copy(unmetered = false)
        assertFalse(WorkerSchedulePolicy.plan(Job.FILTER_UPDATE, 24, metered).mayRunNow)
        assertTrue(
            WorkerSchedulePolicy.plan(Job.FILTER_UPDATE, 24, metered, allowMetered = true).mayRunNow
        )
    }

    @Test
    fun theOptimiserNeverRequiresNetwork() {
        val offline = idle.copy(networkAvailable = false, unmetered = false)
        assertTrue(WorkerSchedulePolicy.plan(Job.SMART_OPTIMIZATION, 24, offline).mayRunNow)
    }

    @Test
    fun lowBatteryOrSaverDefersHeavyWork() {
        assertFalse(WorkerSchedulePolicy.plan(Job.SMART_OPTIMIZATION, 24, idle.copy(batteryLow = true)).mayRunNow)
        assertFalse(WorkerSchedulePolicy.plan(Job.SMART_OPTIMIZATION, 24, idle.copy(batterySaver = true)).mayRunNow)
    }

    @Test
    fun dozeDefersAJobWithAStatedReason() {
        val plan = WorkerSchedulePolicy.plan(Job.SMART_OPTIMIZATION, 24, idle.copy(dozing = true))
        assertFalse(plan.mayRunNow)
        assertTrue(plan.explanation.contains("dozing"))
    }

    @Test
    fun quietHoursDeferChoresButNotTheUpdateCheck() {
        val quiet = idle.copy(inQuietHours = true)
        assertFalse(WorkerSchedulePolicy.plan(Job.SMART_OPTIMIZATION, 24, quiet).mayRunNow)
        assertTrue(WorkerSchedulePolicy.plan(Job.UPDATE_CHECK, 24, quiet).mayRunNow)
    }

    @Test
    fun theBackoffLadderDoublesToACap() {
        assertEquals(15 * 60_000L, WorkerSchedulePolicy.backoffMs(1))
        assertEquals(30 * 60_000L, WorkerSchedulePolicy.backoffMs(2))
        assertEquals(60 * 60_000L, WorkerSchedulePolicy.backoffMs(3))
        assertEquals(4 * 60 * 60_000L, WorkerSchedulePolicy.backoffMs(20))
        assertEquals(4 * 60 * 60_000L, WorkerSchedulePolicy.backoffMs(2_000))
    }

    @Test
    fun aRetryIsScheduledWithBackoffAndDoesNotRunImmediately() {
        val plan = WorkerSchedulePolicy.plan(Job.FILTER_UPDATE, 24, idle, attempt = 2)
        assertFalse(plan.mayRunNow)
        assertNotNull(plan.backoffMs)
        assertTrue(plan.explanation.contains("retrying in"))
    }

    @Test
    fun retriesEndAtTheJobsAttemptLimit() {
        val plan = WorkerSchedulePolicy.plan(Job.UPDATE_CHECK, 24, idle, attempt = 2)
        assertTrue(plan.giveUp)
        assertFalse(plan.mayRunNow)
        assertNull(plan.backoffMs)
        assertTrue(plan.explanation.contains("will not be retried"))
    }

    @Test
    fun aSimpleRetryStillRunsWhenConstraintsAreMet() {
        val plan = WorkerSchedulePolicy.plan(
            Job.SMART_OPTIMIZATION, 24, idle, current = Current(24, "same"), attempt = 1
        )
        assertTrue(plan.mayRunNow)
        assertNull(plan.backoffMs)
    }

    @Test
    fun wakeUpsAreCountedAndTheBudgetIsVisible() {
        val plans = Job.entries.map { WorkerSchedulePolicy.plan(it, 24, idle) }
        assertEquals(3, WorkerSchedulePolicy.dailyWakeUps(plans))
        assertTrue(WorkerSchedulePolicy.dailyWakeUps(plans) > 0)
    }

    @Test
    fun cancelledPlansDoNotCountTowardsTheBudget() {
        val plans = listOf(
            WorkerSchedulePolicy.plan(Job.FILTER_UPDATE, 24, idle),
            WorkerSchedulePolicy.plan(Job.SMART_OPTIMIZATION, device = idle, enabled = false)
        )
        assertEquals(1, WorkerSchedulePolicy.dailyWakeUps(plans))
    }

    @Test
    fun everyPlanExplainsItselfInOneLine() {
        Job.entries.forEach { job ->
            val line = WorkerSchedulePolicy.describe(WorkerSchedulePolicy.plan(job, 24, idle))
            assertTrue(line.contains(job.workName))
            assertTrue(line.contains("h"))
        }
    }

    @Test
    fun planningIsDeterministic() {
        assertEquals(
            WorkerSchedulePolicy.plan(Job.FILTER_UPDATE, 18, idle, attempt = 2),
            WorkerSchedulePolicy.plan(Job.FILTER_UPDATE, 18, idle, attempt = 2)
        )
    }
}
