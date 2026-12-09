package com.adshield.pro.core

import com.adshield.pro.core.rules.QuietHoursPolicy
import com.adshield.pro.core.rules.QuietHoursPolicy.Config
import com.adshield.pro.core.rules.QuietHoursPolicy.Window
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-08 / EV-021 - bounded, self-expiring quiet hours that never silently drop threat blocking. */
class QuietHoursPolicyTest {

    private fun at(hour: Int, minute: Int = 0) = hour * 60 + minute

    @Test
    fun overnightWindowWrapsMidnight() {
        val window = Window(at(22), at(7))
        assertTrue(window.contains(at(23)))
        assertTrue(window.contains(at(2)))
        assertTrue(window.contains(at(6, 59)))
        assertFalse(window.contains(at(7)))
        assertFalse(window.contains(at(12)))
        assertTrue(window.wrapsMidnight)
    }

    @Test
    fun daytimeWindowDoesNotWrap() {
        val window = Window(at(9), at(17))
        assertTrue(window.contains(at(9)))
        assertTrue(window.contains(at(16, 59)))
        assertFalse(window.contains(at(17)))
        assertFalse(window.wrapsMidnight)
        assertEquals(480, window.durationMinutes)
    }

    @Test
    fun overnightDurationIsComputedAcrossMidnight() {
        assertEquals(540, Window(at(22), at(7)).durationMinutes)
    }

    @Test
    fun disabledScheduleIsNeverQuiet() {
        val evaluation = QuietHoursPolicy.evaluate(
            at(23),
            Config(enabled = false, windows = listOf(Window(at(22), at(7)))),
        )
        assertFalse(evaluation.quiet)
        assertEquals("Quiet hours are off.", evaluation.reason)
    }

    @Test
    fun adBlockingPausesButThreatBlockingStaysOn() {
        val evaluation = QuietHoursPolicy.evaluate(
            at(23),
            Config(enabled = true, windows = listOf(Window(at(22), at(7)))),
        )
        assertTrue(evaluation.quiet)
        assertTrue(evaluation.adBlockingSuspended)
        assertFalse(evaluation.threatBlockingSuspended)
        assertTrue(evaluation.reason.contains("threat blocking still active"))
    }

    @Test
    fun turningOffThreatSeparationIsDisclosed() {
        val evaluation = QuietHoursPolicy.evaluate(
            at(23),
            Config(enabled = true, windows = listOf(Window(at(22), at(7))), keepThreatBlocking = false),
        )
        assertTrue(evaluation.threatBlockingSuspended)
        assertTrue(evaluation.reason.contains("also paused"))
    }

    @Test
    fun overCapScheduleIsReportedNotSilentlyChanged() {
        val evaluation = QuietHoursPolicy.evaluate(
            at(12),
            Config(
                enabled = true,
                windows = listOf(Window(at(0), at(23)), Window(at(23), at(23, 59))),
                maxHoursPerDay = 8,
            ),
        )
        assertTrue(evaluation.quiet)
        assertTrue(evaluation.scheduledMinutesToday > 8 * 60)
        assertTrue(evaluation.truncatedMinutes > 0)
        assertTrue(evaluation.reason.contains("over the 8h cap"))
    }

    @Test
    fun clockInputIsValidated() {
        assertNull(QuietHoursPolicy.windowFromClock(25, 0, 7, 0))
        assertNull(QuietHoursPolicy.windowFromClock(9, 61, 17, 0))
        assertNull(QuietHoursPolicy.windowFromClock(9, 0, 9, 0))
        assertEquals(Window(540, 1_020), QuietHoursPolicy.windowFromClock(9, 0, 17, 0))
    }

    @Test
    fun saneConfigurationsAreAccepted() {
        assertTrue(QuietHoursPolicy.isSane(Config(enabled = true, windows = listOf(Window(at(22), at(7))))))
        assertTrue(QuietHoursPolicy.isSane(Config(enabled = true, windows = emptyList())))
        assertFalse(
            QuietHoursPolicy.isSane(
                Config(enabled = true, windows = listOf(Window(at(0), at(20))), maxHoursPerDay = 8),
            ),
        )
    }

    @Test
    fun outsideWindowsIsNotQuiet() {
        val evaluation = QuietHoursPolicy.evaluate(
            at(12),
            Config(enabled = true, windows = listOf(Window(at(22), at(7)))),
        )
        assertFalse(evaluation.quiet)
        assertFalse(evaluation.adBlockingSuspended)
        assertNull(evaluation.activeWindow)
    }
}
