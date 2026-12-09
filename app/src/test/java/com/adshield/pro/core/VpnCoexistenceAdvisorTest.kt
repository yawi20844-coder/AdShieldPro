package com.adshield.pro.core

import com.adshield.pro.core.trust.VpnCoexistenceAdvisor
import com.adshield.pro.core.trust.VpnCoexistenceAdvisor.PrivateDns
import com.adshield.pro.core.trust.VpnCoexistenceAdvisor.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-10 / EV-023 - "protection is off" must be a diagnosis, not a retry loop. */
class VpnCoexistenceAdvisorTest {

    @Test
    fun runningServiceIsProtected() {
        val advice = VpnCoexistenceAdvisor.advise(State(ourServiceRunning = true))
        assertEquals("protected", advice.status)
        assertEquals(0, advice.severity)
        assertTrue(advice.steps.isEmpty())
    }

    @Test
    fun strictPrivateDnsIsExplainedWhileRunning() {
        val advice = VpnCoexistenceAdvisor.advise(
            State(ourServiceRunning = true, privateDns = PrivateDns.STRICT_HOSTNAME),
        )
        assertEquals("protected", advice.status)
        assertTrue(advice.steps.single().contains("Private DNS"))
    }

    @Test
    fun otherVpnIsNamedAsTheCause() {
        val advice = VpnCoexistenceAdvisor.advise(
            State(ourServiceRunning = false, otherVpnActive = true),
        )
        assertEquals("blocked_by_other_vpn", advice.status)
        assertEquals(3, advice.severity)
        assertTrue(advice.steps.any { it.contains("one VPN at a time") })
    }

    @Test
    fun ourOwnLockdownIsCalledOut() {
        val advice = VpnCoexistenceAdvisor.advise(
            State(ourServiceRunning = false, otherVpnActive = false, alwaysOnVpnIsOurs = true, lockdownEnabled = true),
        )
        assertEquals("locked_down", advice.status)
    }

    @Test
    fun notificationsOffIsSurfaced() {
        val advice = VpnCoexistenceAdvisor.advise(
            State(ourServiceRunning = false, notificationsAllowed = false, batteryOptimizationExempt = true),
        )
        assertEquals("notifications_blocked", advice.status)
    }

    @Test
    fun batteryOptimizationIsSuggestedBeforeGivingUp() {
        val advice = VpnCoexistenceAdvisor.advise(
            State(ourServiceRunning = false, batteryOptimizationExempt = false),
        )
        assertEquals("possible_battery_stop", advice.status)
        assertTrue(advice.steps.any { it.contains("battery optimization") })
    }

    @Test
    fun plainOffIsTheQuietestCase() {
        val advice = VpnCoexistenceAdvisor.advise(State(ourServiceRunning = false, batteryOptimizationExempt = true))
        assertEquals("off", advice.status)
        assertEquals(1, advice.severity)
        assertEquals(1, advice.steps.size)
    }

    @Test
    fun severityOrderingIsMonotonic() {
        val severities = listOf(
            VpnCoexistenceAdvisor.advise(State(ourServiceRunning = true)).severity,
            VpnCoexistenceAdvisor.advise(State(false, batteryOptimizationExempt = true)).severity,
            VpnCoexistenceAdvisor.advise(State(false, otherVpnActive = true)).severity,
        )
        assertEquals(severities.sorted(), severities)
    }
}
