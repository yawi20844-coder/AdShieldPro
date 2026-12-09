package com.adshield.pro.core

import com.adshield.pro.core.eval.IdleMaintenancePlan
import com.adshield.pro.core.eval.WorkDiagnostics
import com.adshield.pro.core.eval.WorkRetryPolicy
import com.adshield.pro.core.eval.WorkSchedulingAdvice
import com.adshield.pro.core.eval.WorkWindowPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R8-01 … R8-05 - one window rule, one constraint mapping, one retry rule, one plan, one record. */
class BackgroundWorkPolicyTest {

    private fun reading(
        battery: Int = 100,
        charging: Boolean = false,
        powerSave: Boolean = false,
        thermal: Int = 0,
        network: Boolean = true,
    ) = WorkWindowPolicy.Reading(
        batteryPercent = battery,
        charging = charging,
        powerSaveMode = powerSave,
        thermalStatus = thermal,
        networkAvailable = network,
    )

    @Test
    fun healthyDeviceMayRunWork() {
        val decision = WorkWindowPolicy.decide(reading())
        assertTrue(decision.mayRun)
        assertEquals(WorkWindowPolicy.Verdict.ALLOW, decision.verdict)
    }

    @Test
    fun lowBatteryDefersUntilCharging() {
        val deferred = WorkWindowPolicy.decide(reading(battery = 9))
        assertFalse(deferred.mayRun)
        assertEquals(WorkWindowPolicy.Verdict.DEFER_FOR_CHARGING, deferred.verdict)
        assertTrue(deferred.reason.contains("plug in"))

        val plugged = WorkWindowPolicy.decide(reading(battery = 9, charging = true))
        assertTrue(plugged.mayRun)
    }

    @Test
    fun heatBeatsEveryOtherReason() {
        val decision = WorkWindowPolicy.decide(reading(battery = 90, thermal = 4))
        assertEquals(WorkWindowPolicy.Verdict.DEFER_FOR_THERMAL, decision.verdict)
        assertTrue(decision.reason.contains("warm"))
    }

    @Test
    fun batterySaverOnlyStopsHeavyWork() {
        assertEquals(
            WorkWindowPolicy.Verdict.DEFER_FOR_POWER_SAVE,
            WorkWindowPolicy.decide(reading(powerSave = true), workIsHeavy = true).verdict,
        )
        assertTrue(WorkWindowPolicy.decide(reading(powerSave = true), workIsHeavy = false).mayRun)
    }

    @Test
    fun heavyWorkNeedsANetwork() {
        val decision = WorkWindowPolicy.decide(reading(network = false), workIsHeavy = true)
        assertFalse(decision.mayRun)
    }

    @Test
    fun constraintsFollowTheDecision() {
        val allowed = WorkWindowPolicy.decide(reading())
        val sync = WorkSchedulingAdvice.constraintsFor(WorkSchedulingAdvice.WorkKind.FILTER_SYNC, reading(), allowed)
        assertFalse(sync.requiresUnmeteredNetwork)
        assertTrue(sync.requiresBatteryNotLow)
        assertFalse(sync.requiresCharging)

        val deferred = WorkWindowPolicy.decide(reading(battery = 5))
        val maintenance = WorkSchedulingAdvice.constraintsFor(
            WorkSchedulingAdvice.WorkKind.MAINTENANCE,
            reading(battery = 5),
            deferred,
        )
        assertTrue(maintenance.requiresCharging)
        assertTrue(WorkSchedulingAdvice.describe(maintenance).contains("charging"))
    }

    @Test
    fun permanentFailuresAreNotRetried() {
        assertEquals(WorkRetryPolicy.Action.ABANDON, WorkRetryPolicy.decide("HTTP 404", 0, httpCode = 404).action)
        assertEquals(WorkRetryPolicy.Action.ABANDON, WorkRetryPolicy.decide("the update collapsed to 3 entries", 0).action)
        assertEquals(WorkRetryPolicy.Action.ABANDON, WorkRetryPolicy.decide("Insecure non-HTTPS URL rejected", 0).action)
    }

    @Test
    fun transientFailuresRetryUntilTheAttemptCap() {
        val first = WorkRetryPolicy.decide("timeout", 0)
        assertEquals(WorkRetryPolicy.Action.RETRY, first.action)
        assertTrue(first.reason.contains("attempt 1 of"))

        val capped = WorkRetryPolicy.decide("timeout", WorkRetryPolicy.MAX_ATTEMPTS)
        assertEquals(WorkRetryPolicy.Action.ABANDON, capped.action)

        assertEquals(WorkRetryPolicy.Action.RETRY, WorkRetryPolicy.decide("HTTP 503", 1, httpCode = 503).action)
        assertEquals(WorkRetryPolicy.Action.RETRY, WorkRetryPolicy.decide("HTTP 429", 1, httpCode = 429).action)
    }

    @Test
    fun maintenancePlanFitsItsBudget() {
        val tight = IdleMaintenancePlan.plan(budgetSeconds = 5)
        assertEquals(5, tight.budgetSeconds)
        assertTrue(tight.stepsToRun.contains(IdleMaintenancePlan.Step.TRIM_DNS_CACHE))
        assertTrue(tight.stepsToRun.contains(IdleMaintenancePlan.Step.RETENTION_SWEEP))
        assertFalse(tight.stepsToRun.contains(IdleMaintenancePlan.Step.FILTER_SYNC))
        assertTrue(tight.deferred.contains(IdleMaintenancePlan.Step.FILTER_SYNC))
        assertTrue(tight.explanation.contains("deferred"))

        val roomy = IdleMaintenancePlan.plan(budgetSeconds = 120)
        assertEquals(IdleMaintenancePlan.Step.entries.size, roomy.stepsToRun.size)
        assertTrue(roomy.explanation.contains("fit in 120s"))
    }

    @Test
    fun diagnosticsKeepABoundedRecord() {
        val diagnostics = WorkDiagnostics(capacity = 2)
        assertEquals("Background work has not run yet.", diagnostics.summary())

        diagnostics.record("filter-sync", WorkDiagnostics.Outcome.SUCCESS, "3 sources updated", atEpochMs = 1L)
        diagnostics.record("maintenance", WorkDiagnostics.Outcome.RETRIED, "timeout", atEpochMs = 2L)
        diagnostics.record("maintenance", WorkDiagnostics.Outcome.SUCCESS, "", atEpochMs = 3L)

        assertEquals(2, diagnostics.recent(10).size)
        assertEquals(3L, diagnostics.latest()?.atEpochMs)
        assertTrue(diagnostics.summary().contains("2 run(s) recorded"))
        diagnostics.clear()
        assertEquals("Background work has not run yet.", diagnostics.summary())
    }
}
