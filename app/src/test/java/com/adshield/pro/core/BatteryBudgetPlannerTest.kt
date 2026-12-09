package com.adshield.pro.core

import com.adshield.pro.core.eval.BatteryBudgetPlanner
import com.adshield.pro.core.eval.BatteryBudgetPlanner.Reading
import com.adshield.pro.core.eval.BatteryBudgetPlanner.Thermal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-11 / EV-024 - background work must follow the device, not a fixed timer. */
class BatteryBudgetPlannerTest {

    @Test
    fun chargingIsTheCheapestTimeToWork() {
        val budget = BatteryBudgetPlanner.plan(Reading(80, charging = true))
        assertEquals(30, budget.syncIntervalMinutes)
        assertTrue(budget.allowAnalyticsFlush)
        assertFalse(budget.suspendAll)
    }

    @Test
    fun hotDeviceSuspendsEverything() {
        val budget = BatteryBudgetPlanner.plan(Reading(90, charging = true, thermal = Thermal.HOT))
        assertTrue(budget.suspendAll)
        assertFalse(budget.allowAnalyticsFlush)
        assertFalse(budget.allowOptimizerScan)
        assertEquals(1, budget.maxConcurrentWorkers)
        assertTrue(budget.rationale.contains("hot"))
    }

    @Test
    fun criticalBatterySuspendsBackgroundWork() {
        val budget = BatteryBudgetPlanner.plan(Reading(5, charging = false))
        assertTrue(budget.suspendAll)
        assertEquals(BatteryBudgetPlanner.MAX_INTERVAL_MINUTES, budget.syncIntervalMinutes)
    }

    @Test
    fun batterySaverSlowsSyncAndStopsAnalytics() {
        val budget = BatteryBudgetPlanner.plan(Reading(80, charging = false, powerSaveMode = true))
        assertEquals(360, budget.syncIntervalMinutes)
        assertFalse(budget.allowAnalyticsFlush)
        assertFalse(budget.suspendAll)
        assertTrue(budget.rationale.contains("Battery saver"))
    }

    @Test
    fun midBatteryIsBalanced() {
        val budget = BatteryBudgetPlanner.plan(Reading(30, charging = false))
        assertEquals(120, budget.syncIntervalMinutes)
        assertFalse(budget.allowAnalyticsFlush)
    }

    @Test
    fun meteredNetworkIsSlowerThanUnmetered() {
        val wifi = BatteryBudgetPlanner.plan(Reading(30, charging = false, meteredNetwork = false))
        val mobile = BatteryBudgetPlanner.plan(Reading(30, charging = false, meteredNetwork = true))
        assertTrue(mobile.syncIntervalMinutes > wifi.syncIntervalMinutes)
    }

    @Test
    fun warmDeviceSpreadsWorkOut() {
        val budget = BatteryBudgetPlanner.plan(Reading(80, charging = false, thermal = Thermal.WARM))
        assertEquals(120, budget.syncIntervalMinutes)
        assertTrue(budget.rationale.contains("warm"))
    }

    @Test
    fun everyIntervalStaysInsideHardLimits() {
        val readings = listOf(
            Reading(0, false), Reading(1, false), Reading(19, false, powerSaveMode = true),
            Reading(49, false, meteredNetwork = true), Reading(50, false), Reading(100, true),
            Reading(100, false, thermal = Thermal.COLD), Reading(100, false, dozeActive = true),
        )
        for (reading in readings) {
            val budget = BatteryBudgetPlanner.plan(reading)
            assertTrue(
                "interval ${budget.syncIntervalMinutes} out of range for $reading",
                budget.syncIntervalMinutes in
                    BatteryBudgetPlanner.MIN_INTERVAL_MINUTES..BatteryBudgetPlanner.MAX_INTERVAL_MINUTES,
            )
            assertTrue(budget.maxConcurrentWorkers in 1..3)
        }
    }

    @Test
    fun batteryPercentageIsCoerced() {
        val budget = BatteryBudgetPlanner.plan(Reading(500, charging = false))
        assertFalse(budget.suspendAll)
        assertEquals(60, budget.syncIntervalMinutes)
    }
}
