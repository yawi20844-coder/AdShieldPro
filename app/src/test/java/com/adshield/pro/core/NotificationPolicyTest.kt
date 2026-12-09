package com.adshield.pro.core

import com.adshield.pro.core.notify.NotificationPolicy
import com.adshield.pro.core.notify.NotificationPolicy.Channel
import com.adshield.pro.core.notify.NotificationPolicy.ChannelState
import com.adshield.pro.core.notify.NotificationPolicy.Event
import com.adshield.pro.core.notify.NotificationPolicy.Importance
import com.adshield.pro.core.notify.NotificationPolicy.Outcome
import com.adshield.pro.core.notify.NotificationPolicy.Policy
import com.adshield.pro.core.notify.NotificationPolicy.QuietHours
import com.adshield.pro.core.notify.NotificationPolicy.Shown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R14-F01. The defects being prevented: noisy notifications that train the user
 * to ignore the important ones, a muted channel being worked around, and critical state arriving
 * silently.
 */
class NotificationPolicyTest {

    private val enabledVpn = ChannelState(Channel.VPN_STATUS, Importance.LOW)
    private val enabledAlerts = ChannelState(Channel.ALERTS, Importance.HIGH)
    private val enabledUpdates = ChannelState(Channel.APP_UPDATES, Importance.DEFAULT)

    private val noon = 12 * 3_600_000L

    @Test
    fun anOrdinaryEventIsShown() {
        val decision = NotificationPolicy.decide(Event.UPDATE_AVAILABLE, enabledUpdates, emptyList(), noon)
        assertEquals(Outcome.SHOW, decision.outcome)
        assertTrue(decision.shouldShowNow)
        assertEquals("", decision.reason)
    }

    @Test
    fun aBlockedChannelIsNeverWorkedAround() {
        val blocked = ChannelState(Channel.ALERTS, Importance.NONE)
        val decision = NotificationPolicy.decide(Event.PROTECTION_DEGRADED, blocked, emptyList(), noon)
        assertEquals(Outcome.SUPPRESS_CHANNEL_DISABLED, decision.outcome)
        assertEquals("the user's refusal is final even for critical events", Channel.ALERTS, decision.channel)
        assertTrue(decision.reason.contains("turned off"))
    }

    @Test
    fun theSameEventInsideTheWindowIsSuppressed() {
        val history = listOf(Shown(Event.UPDATE_FAILED, NotificationPolicy.fingerprintOf(Event.UPDATE_FAILED), noon - 60_000L))
        val decision = NotificationPolicy.decide(Event.UPDATE_FAILED, enabledUpdates, history, noon)
        assertEquals(Outcome.SUPPRESS_DUPLICATE, decision.outcome)
        assertTrue(decision.reason.contains("already shown"))
    }

    @Test
    fun theDeduplicationWindowBoundaryIsExact() {
        val policy = Policy(dedupWindowMs = 60_000L)
        val history = listOf(Shown(Event.UPDATE_FAILED, NotificationPolicy.fingerprintOf(Event.UPDATE_FAILED), noon - 60_000L))
        assertEquals(
            Outcome.SHOW,
            NotificationPolicy.decide(Event.UPDATE_FAILED, enabledUpdates, history, noon, policy).outcome
        )
    }

    @Test
    fun differentEventsAreNotDeduplicatedAgainstEachOther() {
        val history = listOf(Shown(Event.UPDATE_INSTALLED, NotificationPolicy.fingerprintOf(Event.UPDATE_INSTALLED), noon - 1_000L))
        val decision = NotificationPolicy.decide(Event.UPDATE_AVAILABLE, enabledUpdates, history, noon)
        assertEquals(Outcome.SHOW, decision.outcome)
    }

    @Test
    fun aRecentDismissalIsRespected() {
        val history = listOf(
            Shown(Event.UPDATE_AVAILABLE, NotificationPolicy.fingerprintOf(Event.UPDATE_AVAILABLE), noon - 60_000L, dismissed = true)
        )
        val decision = NotificationPolicy.decide(Event.UPDATE_AVAILABLE, enabledUpdates, history, noon)
        assertEquals(Outcome.SUPPRESS_DISMISSED, decision.outcome)
    }

    @Test
    fun aCriticalEventIgnoresADismissal() {
        val history = listOf(
            Shown(Event.PROTECTION_DEGRADED, NotificationPolicy.fingerprintOf(Event.PROTECTION_DEGRADED), noon - 60_000L, dismissed = true)
        )
        // De-duplication is disabled here so the dismissal path is the one under test: a critical
        // event is never silenced by the user having swiped the previous copy away.
        val decision = NotificationPolicy.decide(
            Event.PROTECTION_DEGRADED,
            enabledAlerts,
            history,
            noon,
            Policy(dedupWindowMs = 0L)
        )
        assertEquals(Outcome.SHOW, decision.outcome)
    }

    @Test
    fun theHourlyRateLimitSuppressesAndSaysWhy() {
        val policy = Policy(maxPerHourPerChannel = 2)
        val history = listOf(
            Shown(Event.UPDATE_INSTALLED, "other-1", noon - 10_000L),
            Shown(Event.UPDATE_AVAILABLE, "other-2", noon - 20_000L)
        )
        val decision = NotificationPolicy.decide(Event.UPDATE_FAILED, enabledUpdates, history, noon, policy)
        assertEquals(Outcome.SUPPRESS_RATE_LIMITED, decision.outcome)
        assertTrue(decision.reason.contains("limit 2"))
    }

    @Test
    fun theRateLimitOnlyCountsTheRollingHour() {
        val policy = Policy(maxPerHourPerChannel = 1)
        val history = listOf(Shown(Event.UPDATE_INSTALLED, "old", noon - 2 * 3_600_000L))
        assertEquals(
            Outcome.SHOW,
            NotificationPolicy.decide(Event.UPDATE_FAILED, enabledUpdates, history, noon, policy).outcome
        )
    }

    @Test
    fun aCriticalEventBypassesTheRateLimit() {
        val policy = Policy(maxPerHourPerChannel = 1)
        val history = listOf(
            Shown(Event.OPTIMIZATION_FINISHED, "a", noon - 1_000L),
            Shown(Event.STORAGE_PRESSURE, "b", noon - 2_000L)
        )
        val decision = NotificationPolicy.decide(Event.PROTECTION_DEGRADED, enabledAlerts, history, noon, policy)
        assertEquals(Outcome.SHOW, decision.outcome)
    }

    @Test
    fun quietHoursDeferInsteadOfDropping() {
        val policy = Policy(quietHours = QuietHours(startMinute = 22 * 60, endMinute = 7 * 60))
        // 23:30 local within a synthetic day starting at midnight.
        val lateEvening = 23 * 3_600_000L + 30 * 60_000L
        val decision = NotificationPolicy.decide(Event.OPTIMIZATION_FINISHED, ChannelState(Channel.OPTIMIZER, Importance.LOW), emptyList(), lateEvening, policy)
        assertEquals(Outcome.DEFER_UNTIL_QUIET_ENDS, decision.outcome)
        val resume = decision.resumeAtMs
        assertNotNull(resume)
        // 07:00 the next day = 7 hours and 30 minutes after 23:30.
        assertEquals(lateEvening + 7 * 3_600_000L + 30 * 60_000L, resume)
    }

    @Test
    fun quietHoursWrapAcrossMidnight() {
        val window = QuietHours(22 * 60, 7 * 60)
        assertTrue(window.contains(23 * 60))
        assertTrue(window.contains(0))
        assertTrue(window.contains(6 * 60 + 59))
        assertFalse(window.contains(7 * 60))
        assertFalse(window.contains(12 * 60))
        assertFalse(window.contains(21 * 60 + 59))
    }

    @Test
    fun aCriticalEventIgnoresQuietHours() {
        val policy = Policy(quietHours = QuietHours(0, 1_440 - 1))
        val decision = NotificationPolicy.decide(Event.VPN_PERMISSION_REVOKED, enabledAlerts, emptyList(), noon, policy)
        assertEquals(Outcome.SHOW, decision.outcome)
    }

    @Test
    fun anEmptyQuietWindowIsNeverQuiet() {
        val window = QuietHours(600, 600)
        assertFalse(window.contains(600))
        assertFalse(NotificationPolicy.isQuietNow(noon, Policy(quietHours = window)))
    }

    @Test
    fun everyEventMapsToExactlyOneChannel() {
        val mapping = Event.entries.map { it to NotificationPolicy.channelOf(it) }
        assertEquals("no event may be unmapped", Event.entries.size, mapping.size)
        assertTrue(mapping.all { (event, channel) ->
            when (event) {
                Event.PROTECTION_DEGRADED, Event.VPN_PERMISSION_REVOKED, Event.HANDOVER_RETRIES_EXHAUSTED -> channel == Channel.ALERTS
                Event.UPDATE_AVAILABLE, Event.UPDATE_INSTALLED, Event.UPDATE_FAILED -> channel == Channel.APP_UPDATES
                Event.OPTIMIZATION_FINISHED, Event.STORAGE_PRESSURE -> channel == Channel.OPTIMIZER
                else -> channel == Channel.VPN_STATUS
            }
        })
    }

    @Test
    fun theCriticalSetIsClosedAndSmall() {
        val critical = Event.entries.filter { it.critical }
        assertEquals(
            setOf(Event.PROTECTION_DEGRADED, Event.VPN_PERMISSION_REVOKED),
            critical.toSet()
        )
    }

    @Test
    fun theFingerprintCannotCarryADomain() {
        Event.entries.forEach { event ->
            val fingerprint = NotificationPolicy.fingerprintOf(event)
            assertEquals(event.name, fingerprint)
            assertFalse(fingerprint.contains('.'))
        }
    }

    @Test
    fun aMismatchedChannelStateIsAProgrammingError() {
        var threw = false
        try {
            NotificationPolicy.decide(Event.UPDATE_AVAILABLE, enabledAlerts, emptyList(), noon)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun decisionsAreRepeatable() {
        val history = listOf(Shown(Event.UPDATE_INSTALLED, "x", noon - 1_000L))
        val first = NotificationPolicy.decide(Event.UPDATE_AVAILABLE, enabledUpdates, history, noon)
        val second = NotificationPolicy.decide(Event.UPDATE_AVAILABLE, enabledUpdates, history, noon)
        assertEquals(first, second)
    }

    @Test
    fun aSuppressionAlwaysExplainsItselfAndAShowDoesNot() {
        val suppressed = NotificationPolicy.decide(
            Event.UPDATE_FAILED,
            ChannelState(Channel.APP_UPDATES, Importance.NONE),
            emptyList(),
            noon
        )
        assertTrue(suppressed.reason.isNotBlank())
        val shown = NotificationPolicy.decide(Event.UPDATE_FAILED, enabledUpdates, emptyList(), noon)
        assertEquals("", shown.reason)
    }

    @Test
    fun invalidPoliciesAreRejected() {
        var threw = false
        try {
            Policy(maxPerHourPerChannel = -1)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
