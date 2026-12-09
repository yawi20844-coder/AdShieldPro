package com.adshield.pro.core

import com.adshield.pro.core.power.PowerBudgetPolicy
import com.adshield.pro.core.power.PowerBudgetPolicy.Action
import com.adshield.pro.core.power.PowerBudgetPolicy.Device
import com.adshield.pro.core.power.PowerBudgetPolicy.TaskClass
import com.adshield.pro.core.power.PowerBudgetPolicy.Thermal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R08-F04. The invariant this file exists to defend: no combination of device
 * state can make the DNS filter wait, while every deferrable task must eventually run.
 */
class PowerBudgetPolicyTest {

    private fun device(
        charging: Boolean = false,
        battery: Int = 80,
        saver: Boolean = false,
        thermal: Thermal = Thermal.NONE,
        unmetered: Boolean = true,
        screenOn: Boolean = true,
        doze: Boolean = false
    ) = Device(charging, battery, saver, thermal, unmetered, screenOn, doze)

    private fun decide(task: TaskClass, device: Device, expired: Boolean = false) =
        PowerBudgetPolicy.decide(task, device, expired)

    @Test
    fun dnsFilteringIsNeverGatedByAnyPowerState() {
        val hostileStates = listOf(
            device(charging = false, battery = 1),
            device(charging = false, battery = 0, saver = true, thermal = Thermal.SEVERE, doze = true),
            device(charging = false, battery = -1, thermal = Thermal.SEVERE, unmetered = false)
        )
        for (state in hostileStates) {
            val decision = decide(TaskClass.DNS_CRITICAL, state)
            assertEquals("DNS must run in $state", Action.RUN, decision.action)
            assertTrue(decision.runsNow)
        }
    }

    @Test
    fun anExpiredDeferralRunsEvenWhenTheDeviceLooksUnsuitable() {
        val batteryOnly = device(charging = false, battery = 50, doze = false)
        assertEquals(Action.DEFER_UNTIL_CHARGING, decide(TaskClass.MAINTENANCE, batteryOnly).action)
        val forced = decide(TaskClass.MAINTENANCE, batteryOnly, expired = true)
        assertEquals(Action.RUN, forced.action)
        assertTrue("the reason must state the guarantee it protects", forced.reasons.any { it.contains("expired") })
    }

    @Test
    fun maintenancePrefersChargingAndAvoidsDozeWindows() {
        assertEquals(Action.DEFER_UNTIL_CHARGING, decide(TaskClass.MAINTENANCE, device(charging = false)).action)
        assertEquals(Action.DEFER, decide(TaskClass.MAINTENANCE, device(charging = true, doze = true)).action)
        assertEquals(Action.RUN, decide(TaskClass.MAINTENANCE, device(charging = true, doze = false)).action)
    }

    @Test
    fun batterySaverDefersListSyncAndUpdateChecks() {
        val saver = device(saver = true, battery = 90)
        assertEquals(Action.DEFER, decide(TaskClass.LIST_SYNC, saver).action)
        assertEquals(Action.DEFER, decide(TaskClass.UPDATE_CHECK, saver).action)
        assertNotNull(decide(TaskClass.LIST_SYNC, saver).retryWhen)
    }

    @Test
    fun lowBatteryOnMeteredDataDefersDownloadsButNotOnWifi() {
        val meteredLow = device(battery = 15, unmetered = false)
        assertEquals(Action.DEFER, decide(TaskClass.LIST_SYNC, meteredLow).action)
        val meteredHealthy = device(battery = 60, unmetered = false)
        assertEquals(Action.RUN, decide(TaskClass.LIST_SYNC, meteredHealthy).action)
        val wifiLow = device(battery = 15, unmetered = true)
        assertEquals(Action.RUN, decide(TaskClass.LIST_SYNC, wifiLow).action)
    }

    @Test
    fun criticalBatteryStopsEverythingExceptFiltering() {
        val critical = device(battery = 3, charging = false)
        assertEquals(Action.SKIP, decide(TaskClass.ANALYSIS, critical).action)
        assertEquals(Action.SKIP, decide(TaskClass.LIST_SYNC, critical).action)
        assertEquals(Action.SKIP, decide(TaskClass.MAINTENANCE, critical).action)
        assertEquals(Action.RUN, decide(TaskClass.DNS_CRITICAL, critical).action)
    }

    @Test
    fun chargingAtLowBatteryStillAllowsOptionalWork() {
        val chargingLow = device(battery = 3, charging = true)
        assertEquals(
            "charging means the battery is not the constraint",
            Action.RUN,
            decide(TaskClass.MAINTENANCE, chargingLow).action
        )
    }

    @Test
    fun analysisReducesDepthBeforeItStops() {
        assertEquals(Action.RUN_REDUCED, decide(TaskClass.ANALYSIS, device(battery = 12)).action)
        assertEquals(Action.RUN_REDUCED, decide(TaskClass.ANALYSIS, device(saver = true)).action)
        assertEquals(
            Action.RUN_REDUCED,
            decide(TaskClass.ANALYSIS, device(charging = true, thermal = Thermal.MODERATE)).action
        )
        assertEquals(Action.RUN, decide(TaskClass.ANALYSIS, device(charging = true, battery = 90)).action)
    }

    @Test
    fun severeThermalDefersWorkButNotTheBrowserOrFiltering() {
        val hot = device(charging = true, thermal = Thermal.SEVERE)
        assertEquals(Action.DEFER, decide(TaskClass.LIST_SYNC, hot).action)
        assertEquals(Action.DEFER, decide(TaskClass.MAINTENANCE, hot).action)
        assertEquals(Action.SKIP, decide(TaskClass.EXPORT, hot).action)
        assertEquals(Action.RUN, decide(TaskClass.DNS_CRITICAL, hot).action)
        assertEquals(
            "a user actively browsing is not blocked by the thermal policy",
            Action.RUN,
            decide(TaskClass.BROWSER, hot).action
        )
    }

    @Test
    fun browserWorkPausesWhenTheScreenIsOff() {
        assertEquals(Action.DEFER, decide(TaskClass.BROWSER, device(screenOn = false)).action)
        assertEquals(Action.RUN, decide(TaskClass.BROWSER, device(screenOn = true)).action)
    }

    @Test
    fun exportIsUserInitiatedAndRunsImmediately() {
        assertEquals(Action.RUN, decide(TaskClass.EXPORT, device(battery = 40, unmetered = false)).action)
    }

    @Test
    fun anUnknownBatteryLevelDoesNotBlockWork() {
        val unknown = device(battery = -1, unmetered = false)
        assertEquals(Action.RUN, decide(TaskClass.LIST_SYNC, unknown).action)
        assertEquals(Action.RUN, decide(TaskClass.ANALYSIS, unknown).action)
    }

    @Test
    fun everyScheduledTaskDeclaresABoundedDeferralWindow() {
        // User-driven tasks (export, browser) are not scheduled work: they happen because a person
        // asked, so they carry no deferral guarantee. Everything the app schedules for itself must.
        val scheduled = listOf(
            TaskClass.MAINTENANCE,
            TaskClass.LIST_SYNC,
            TaskClass.UPDATE_CHECK,
            TaskClass.ANALYSIS
        )
        for (task in scheduled) {
            assertTrue(
                "${task.name} must declare a maximum deferral so it cannot be postponed forever",
                task.maxDeferralMs > 0L
            )
        }
        assertEquals("filtering has no deferral at all", 0L, TaskClass.DNS_CRITICAL.maxDeferralMs)
        assertEquals("an export is immediate by definition", Long.MAX_VALUE, TaskClass.EXPORT.maxDeferralMs)
    }

    @Test
    fun everyDecisionExplainsItself() {
        for (task in TaskClass.entries) {
            for (state in listOf(device(), device(battery = 3), device(saver = true), device(thermal = Thermal.SEVERE))) {
                val decision = decide(task, state)
                assertTrue("$task/$state must carry a reason", decision.reasons.isNotEmpty())
                assertTrue(decision.reasons.all { it.isNotBlank() })
                if (decision.action == Action.DEFER || decision.action == Action.SKIP) {
                    assertNotNull("a deferral or skip must say what would change it", decision.retryWhen)
                }
                if (decision.action == Action.RUN || decision.action == Action.RUN_REDUCED) {
                    assertFalse(decision.runsNow.not())
                }
            }
        }
    }

    @Test
    fun userFacingDescriptionsCoverEveryTaskClassWithoutClaimingMoreThanThePolicyDoes() {
        val text = PowerBudgetPolicy.describeForUsers()
        assertTrue("the DNS exemption must be stated to users", text.any { it.contains("always on") })
        assertTrue("the critical-battery behaviour must be stated", text.any { it.contains("5%") })
        assertEquals(6, text.size)
    }
}
