package com.adshield.pro.core

import com.adshield.pro.core.setup.SetupPlan
import com.adshield.pro.core.setup.SetupPlan.Device
import com.adshield.pro.core.setup.SetupPlan.Status
import com.adshield.pro.core.setup.SetupPlan.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R17-F01. The defect being prevented: an app that claims readiness it has not
 * verified, and a first run that never states what is actually required.
 */
class SetupPlanTest {

    private fun ready(
        sdkInt: Int = SetupPlan.SDK_TIRAMISU,
        consent: Boolean = true,
        running: Boolean = true,
        verified: Boolean = true,
        network: Boolean = true,
        notifications: Boolean = false,
        alwaysOnSupported: Boolean = false,
        alwaysOnEnabled: Boolean = false
    ) = Device(
        sdkInt = sdkInt,
        vpnConsentGranted = consent,
        protectionRunning = running,
        resolutionVerified = verified,
        networkAvailable = network,
        notificationsGranted = notifications,
        alwaysOnSupported = alwaysOnSupported,
        alwaysOnEnabled = alwaysOnEnabled
    )

    @Test
    fun aFreshInstallIsNotReadyAndNotComplete() {
        val plan = SetupPlan.plan(Device())
        assertFalse(plan.readyToProtect)
        assertFalse(plan.setupComplete)
        assertEquals(Status.PENDING, plan.statusOf(Step.VPN_CONSENT))
        assertTrue(
            plan.steps.first { it.step == Step.VPN_CONSENT }.reason.contains("consent dialog")
        )
        assertTrue(plan.describeForUser().contains("cannot start yet"))
    }

    @Test
    fun startingProtectionIsBlockedWithoutConsentAndNamesThePrerequisite() {
        val plan = SetupPlan.plan(Device())
        val start = plan.steps.first { it.step == Step.START_PROTECTION }
        assertEquals(Status.BLOCKED, start.status)
        assertTrue(start.reason.contains("VPN consent"))
    }

    @Test
    fun consentAloneMakesTheAppReadyButNotComplete() {
        val plan = SetupPlan.plan(ready(running = false, verified = false))
        assertTrue(plan.readyToProtect)
        assertFalse(plan.setupComplete)
        assertEquals(Status.PENDING, plan.statusOf(Step.START_PROTECTION))
        assertTrue(plan.describeForUser().contains("required step(s) remain"))
    }

    @Test
    fun aFullyConfiguredDeviceIsComplete() {
        val plan = SetupPlan.plan(ready())
        assertTrue(plan.readyToProtect)
        assertTrue(plan.setupComplete)
        assertTrue(plan.pendingRequired().isEmpty())
        assertTrue(plan.describeForUser().contains("complete"))
    }

    @Test
    fun optionalStepsNeverBlockCompletion() {
        val plan = SetupPlan.plan(ready(notifications = false, alwaysOnSupported = true, alwaysOnEnabled = false))
        assertTrue(plan.setupComplete)
        assertEquals(Status.PENDING, plan.statusOf(Step.NOTIFICATIONS))
        assertEquals(Status.PENDING, plan.statusOf(Step.ALWAYS_ON))
        assertTrue(plan.notes.any { it.contains("optional") })
    }

    @Test
    fun notificationsAreNotApplicableBelowApi33() {
        val plan = SetupPlan.plan(ready(sdkInt = 32, notifications = false))
        assertEquals(Status.NOT_APPLICABLE, plan.statusOf(Step.NOTIFICATIONS))
        assertTrue(plan.setupComplete)
    }

    @Test
    fun notificationsArePendingAtApi33WhenDenied() {
        val plan = SetupPlan.plan(ready(sdkInt = 33, notifications = false))
        assertEquals(Status.PENDING, plan.statusOf(Step.NOTIFICATIONS))
    }

    @Test
    fun alwaysOnIsNotApplicableWhenUnsupported() {
        val plan = SetupPlan.plan(ready(alwaysOnSupported = false))
        assertEquals(Status.NOT_APPLICABLE, plan.statusOf(Step.ALWAYS_ON))
    }

    @Test
    fun verificationIsBlockedWithoutANetworkAndCompletionIsFalse() {
        val plan = SetupPlan.plan(ready(network = false, verified = false))
        assertEquals(Status.BLOCKED, plan.statusOf(Step.VERIFY_RESOLUTION))
        assertFalse(plan.setupComplete)
        assertTrue(plan.notes.any { it.contains("cannot be called complete") })
    }

    @Test
    fun aDeviceThatCannotRunAVpnIsBlockedAtTheFirstStep() {
        val plan = SetupPlan.plan(Device(vpnCapable = false, networkAvailable = true))
        assertEquals(Status.BLOCKED, plan.statusOf(Step.VPN_CONSENT))
        assertEquals(Status.BLOCKED, plan.statusOf(Step.START_PROTECTION))
        assertFalse(plan.readyToProtect)
        assertTrue(plan.steps.first { it.step == Step.VPN_CONSENT }.reason.contains("does not allow"))
    }

    @Test
    fun revokingConsentReopensSetupRatherThanLeavingAStoredDone() {
        val complete = SetupPlan.plan(ready())
        assertTrue(complete.setupComplete)

        val revoked = SetupPlan.plan(ready(consent = false, running = false))
        assertFalse(revoked.readyToProtect)
        assertFalse(revoked.setupComplete)
        assertEquals(Status.BLOCKED, revoked.statusOf(Step.START_PROTECTION))
    }

    @Test
    fun stepsAreOrderedDeterministically() {
        val plan = SetupPlan.plan(ready())
        assertEquals(
            listOf(
                Step.VPN_CONSENT,
                Step.START_PROTECTION,
                Step.NOTIFICATIONS,
                Step.BATTERY_EXEMPTION,
                Step.ALWAYS_ON,
                Step.VERIFY_RESOLUTION
            ),
            plan.steps.map { it.step }
        )
    }

    @Test
    fun progressCountsOnlyRequiredSteps() {
        val plan = SetupPlan.plan(ready(running = true, verified = false))
        assertEquals(3, plan.requiredTotal())
        assertEquals(2, plan.requiredProgress())
        assertEquals(listOf(Step.VERIFY_RESOLUTION), plan.pendingRequired())
    }

    @Test
    fun everyStepExplainsItself() {
        listOf(Device(), ready(), Device(vpnCapable = false), ready(network = false)).forEach { device ->
            SetupPlan.plan(device).steps.forEach { step ->
                assertTrue("${step.step} has no reason", step.reason.isNotBlank())
            }
        }
    }

    @Test
    fun thePlanIsAPureFunctionOfTheDeviceState() {
        val device = ready(sdkInt = 32, notifications = true, alwaysOnSupported = true)
        assertEquals(SetupPlan.plan(device), SetupPlan.plan(device))
    }

    @Test
    fun aBatteryExemptionIsReportedWhenGranted() {
        val plan = SetupPlan.plan(ready().copy(batteryOptimizationIgnored = true))
        assertEquals(Status.DONE, plan.statusOf(Step.BATTERY_EXEMPTION))
        val without = SetupPlan.plan(ready())
        assertEquals(Status.PENDING, without.statusOf(Step.BATTERY_EXEMPTION))
        assertTrue(without.setupComplete)
    }

    @Test
    fun noOptionalStepIsEverRequired() {
        val optional = SetupPlan.Step.entries.filter { !it.required }
        assertEquals(setOf(Step.NOTIFICATIONS, Step.BATTERY_EXEMPTION, Step.ALWAYS_ON), optional.toSet())
    }

    @Test
    fun aBlockedPlanSaysTheNextAction() {
        val plan = SetupPlan.plan(Device())
        assertTrue(plan.notes.any { it.contains("next action") })
    }
}
