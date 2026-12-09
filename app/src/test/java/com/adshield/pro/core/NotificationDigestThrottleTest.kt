package com.adshield.pro.core

import com.adshield.pro.core.events.NotificationDigestThrottle
import com.adshield.pro.core.events.NotificationDigestThrottle.Event
import com.adshield.pro.core.events.NotificationDigestThrottle.Priority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-14 / EV-027 - one useful notification, not twenty; critical alerts still get through. */
class NotificationDigestThrottleTest {

    private fun event(
        category: String = "sync",
        priority: Priority = Priority.NORMAL,
        at: Long = 0,
        day: Long = 1,
    ) = Event(category, priority, at, day)

    @Test
    fun firstEventIsSent() {
        val throttle = NotificationDigestThrottle()
        val outcome = throttle.offer(event())
        assertEquals(NotificationDigestThrottle.Decision.SEND, outcome.decision)
        assertEquals(1, throttle.sentTodayCount())
    }

    @Test
    fun rapidRepeatCoalescesIntoADigest() {
        val throttle = NotificationDigestThrottle()
        throttle.offer(event(at = 0))
        val second = throttle.offer(event(at = 60_000))
        assertEquals(NotificationDigestThrottle.Decision.COALESCE, second.decision)
        assertEquals(1, second.coalescedWith)
        assertEquals(mapOf("sync" to 1), throttle.pendingDigest())
        assertEquals(1, throttle.sentTodayCount())
    }

    @Test
    fun differentCategoriesAreIndependent() {
        val throttle = NotificationDigestThrottle()
        throttle.offer(event(category = "sync", at = 0))
        val other = throttle.offer(event(category = "threat", at = 1_000))
        assertEquals(NotificationDigestThrottle.Decision.SEND, other.decision)
    }

    @Test
    fun eventAfterTheIntervalIsSent() {
        val throttle = NotificationDigestThrottle(minIntervalMsPerCategory = 1_000)
        throttle.offer(event(at = 0))
        val later = throttle.offer(event(at = 1_500))
        assertEquals(NotificationDigestThrottle.Decision.SEND, later.decision)
    }

    @Test
    fun dailyCapStopsNormalNotifications() {
        val throttle = NotificationDigestThrottle(minIntervalMsPerCategory = 0, dailyCap = 2)
        throttle.offer(event(category = "a"))
        throttle.offer(event(category = "b"))
        val third = throttle.offer(event(category = "c"))
        assertEquals(NotificationDigestThrottle.Decision.DROP, third.decision)
        assertTrue(third.reason.contains("limit of 2"))
        assertEquals(2, throttle.sentTodayCount())
        assertEquals(1, throttle.pendingDigest()["c"])
    }

    @Test
    fun criticalAlertsBypassTheCategoryInterval() {
        val throttle = NotificationDigestThrottle()
        throttle.offer(event(category = "sync", at = 0))
        val critical = throttle.offer(event(category = "sync", priority = Priority.CRITICAL, at = 1_000))
        assertEquals(NotificationDigestThrottle.Decision.SEND, critical.decision)
        assertTrue(critical.reason.contains("Critical"))
    }

    @Test
    fun criticalAlertsAreStillCapped() {
        val throttle = NotificationDigestThrottle(criticalDailyCap = 1)
        throttle.offer(event(category = "x", priority = Priority.CRITICAL, at = 0))
        val second = throttle.offer(event(category = "y", priority = Priority.CRITICAL, at = 10))
        // The daily normal cap is still open, but the critical allowance is spent.
        assertEquals(NotificationDigestThrottle.Decision.DROP, second.decision)
        assertTrue(second.reason.contains("Critical alert limit"))
    }

    @Test
    fun dayRollResetsTheCapButNotTheCategoryInterval() {
        val throttle = NotificationDigestThrottle(minIntervalMsPerCategory = 6L * 60 * 60 * 1000)
        throttle.offer(event(at = 0, day = 1))
        val nextDay = throttle.offer(event(at = 10 * 60 * 1000, day = 2))
        assertEquals(NotificationDigestThrottle.Decision.COALESCE, nextDay.decision)
        assertEquals(0, throttle.sentTodayCount())
    }

    @Test
    fun pendingEventsCanBeDrained() {
        val throttle = NotificationDigestThrottle()
        throttle.offer(event(at = 0))
        throttle.offer(event(at = 1))
        throttle.offer(event(at = 2))
        val drained = throttle.clearPending()
        assertEquals(2, drained.size)
        assertTrue(throttle.pendingDigest().isEmpty())
    }

    @Test
    fun blankCategoryFallsBackToGeneral() {
        val throttle = NotificationDigestThrottle()
        throttle.offer(event(category = "   ", at = 0))
        val second = throttle.offer(event(category = "general", at = 1))
        assertEquals(NotificationDigestThrottle.Decision.COALESCE, second.decision)
    }

    @Test
    fun resetForgetsEverything() {
        val throttle = NotificationDigestThrottle(minIntervalMsPerCategory = 1_000)
        throttle.offer(event(at = 0))
        throttle.reset()
        assertEquals(0, throttle.sentTodayCount())
        assertEquals(NotificationDigestThrottle.Decision.SEND, throttle.offer(event(at = 10)).decision)
    }
}
