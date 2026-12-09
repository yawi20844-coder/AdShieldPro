package com.adshield.pro.core

import com.adshield.pro.core.events.AlertDeliveryPolicy
import com.adshield.pro.core.events.AlertSeverityMap
import com.adshield.pro.core.events.FocusSessionPolicy
import com.adshield.pro.core.events.NotificationChannelPlan
import com.adshield.pro.core.events.NotificationPermissionAdvice
import com.adshield.pro.core.events.SnoozePolicy
import com.adshield.pro.core.rules.QuietHoursPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R9-01 … R9-05, R9-10 - severity, channels, quiet hours, focus and snooze. */
class AlertRoutingTest {

    private val night = QuietHoursPolicy.Window(startMinuteOfDay = 22 * 60, endMinuteOfDay = 7 * 60)

    private fun input(
        kind: AlertSeverityMap.Kind,
        minute: Int = 23 * 60,
        quietEnabled: Boolean = true,
        focus: Boolean = false,
    ) = AlertDeliveryPolicy.Input(
        kind = kind,
        minuteOfDay = minute,
        quietHoursEnabled = quietEnabled,
        quietWindow = night,
        focusSessionActive = focus,
    )

    @Test
    fun criticalProtectionAlertsAlwaysArrive() {
        val decision = AlertDeliveryPolicy.decide(input(AlertSeverityMap.Kind.PROTECTION_DEGRADED))
        assertTrue(decision.delivered)
        assertTrue(AlertSeverityMap.mayBypassQuietHours(AlertSeverityMap.Kind.RESOLVER_PROBE_FAILED))
    }

    @Test
    fun infoAlertsWaitForQuietHoursToEnd() {
        val decision = AlertDeliveryPolicy.decide(input(AlertSeverityMap.Kind.MAINTENANCE_DONE, minute = 23 * 60))
        assertFalse(decision.delivered)
        assertEquals(AlertDeliveryPolicy.Action.HOLD, decision.action)
        assertEquals(7 * 60, decision.deliverAtMinuteOfDay)
        assertTrue(decision.reason.contains("quiet hours", ignoreCase = true))
    }

    @Test
    fun quietHoursDoNotApplyOutsideTheWindow() {
        val decision = AlertDeliveryPolicy.decide(input(AlertSeverityMap.Kind.LIST_STALE, minute = 12 * 60))
        assertTrue(decision.delivered)
    }

    @Test
    fun focusSessionHoldsEverythingButCritical() {
        val held = AlertDeliveryPolicy.decide(input(AlertSeverityMap.Kind.LOW_STORAGE, focus = true))
        assertEquals(AlertDeliveryPolicy.Action.HOLD, held.action)
        assertTrue(held.reason.contains("focus session"))

        val critical = AlertDeliveryPolicy.decide(input(AlertSeverityMap.Kind.VPN_STOPPED_UNEXPECTEDLY, focus = true))
        assertTrue(critical.delivered)
    }

    @Test
    fun channelsCoverEverySeverity() {
        assertEquals(NotificationChannelPlan.channels.size, NotificationChannelPlan.ids().distinct().size)
        assertEquals(
            NotificationChannelPlan.SECURITY_ALERTS,
            AlertSeverityMap.channelFor(AlertSeverityMap.Kind.PROTECTION_DEGRADED),
        )
        assertEquals(
            NotificationChannelPlan.MAINTENANCE,
            AlertSeverityMap.channelFor(AlertSeverityMap.Kind.FILTER_SYNC_OK),
        )
        assertEquals(
            NotificationChannelPlan.IMPORTANCE_LOW,
            NotificationChannelPlan.channel(NotificationChannelPlan.VPN_STATUS)?.importance,
        )
        assertTrue(NotificationChannelPlan.channelsFor(AlertSeverityMap.Severity.CRITICAL)
            .contains(NotificationChannelPlan.SECURITY_ALERTS))
    }

    @Test
    fun focusSessionCountsDownAndEnds() {
        val session = FocusSessionPolicy.start(50, startedAtEpochMs = 1_000L)
        val running = FocusSessionPolicy.state(session, nowEpochMs = 1_000L + 20 * 60_000L)
        assertTrue(running.active)
        assertEquals(30, running.remainingMinutes)
        assertTrue(running.summary.contains("30 of 50"))

        val finished = FocusSessionPolicy.state(session, nowEpochMs = session.endsAtEpochMs + 1)
        assertFalse(finished.active)
        assertTrue(finished.summary.contains("finished"))

        assertEquals(FocusSessionPolicy.MAX_MINUTES, FocusSessionPolicy.start(10_000, 0L).plannedMinutes)
        assertFalse(FocusSessionPolicy.state(null, 0L).active)
        assertTrue(FocusSessionPolicy.mayInterrupt(AlertSeverityMap.Kind.PROTECTION_DEGRADED))
        assertFalse(FocusSessionPolicy.mayInterrupt(AlertSeverityMap.Kind.FILTER_SYNC_FAILED))
    }

    @Test
    fun snoozeIsLimitedAndEscalates() {
        val first = SnoozePolicy.snooze(AlertSeverityMap.Kind.LIST_STALE, nowEpochMs = 0L, minutes = 15, previousSnoozes = 0)
        assertTrue(first.allowed)
        assertEquals(15 * 60_000L, first.untilEpochMs)
        assertTrue(first.escalation.contains("1 of 3"))

        val exhausted = SnoozePolicy.snooze(AlertSeverityMap.Kind.LIST_STALE, 0L, 15, SnoozePolicy.MAX_SNOOZES)
        assertFalse(exhausted.allowed)
        assertTrue(exhausted.escalation.contains("until it is resolved"))

        val critical = SnoozePolicy.snooze(AlertSeverityMap.Kind.PROTECTION_DEGRADED, 0L, 15, 1)
        assertFalse(critical.allowed)

        val clamped = SnoozePolicy.snooze(AlertSeverityMap.Kind.LIST_STALE, 0L, 9_999, 0)
        assertEquals(240 * 60_000L, clamped.untilEpochMs)
    }

    @Test
    fun missingNotificationPermissionIsExplained() {
        val denied = NotificationPermissionAdvice.advice(sdkInt = 34, permissionGranted = false)
        assertTrue(denied.permissionRequired)
        assertFalse(denied.shouldPost)
        assertTrue(denied.note.contains("Notifications are off"))

        assertTrue(NotificationPermissionAdvice.advice(34, true).shouldPost)
        assertTrue(NotificationPermissionAdvice.advice(29, false).shouldPost)
    }
}
