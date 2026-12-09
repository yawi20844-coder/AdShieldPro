package com.adshield.pro.core

import com.adshield.pro.core.presentation.AnnouncementPolicy
import com.adshield.pro.core.presentation.ContrastCalculator
import com.adshield.pro.core.presentation.FontScaleLayoutPolicy
import com.adshield.pro.core.presentation.ReducedMotionPolicy
import com.adshield.pro.core.presentation.ScreenReaderLabels
import com.adshield.pro.core.presentation.TouchTargetPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R10-01 … R10-06 - contrast, targets, layout, labels, motion and announcements. */
class AccessibilityPolicyTest {

    @Test
    fun contrastOfBlackOnWhiteIsTwentyOne() {
        assertEquals(21.0, ContrastCalculator.ratio(ContrastCalculator.BLACK, ContrastCalculator.WHITE), 0.01)
        assertEquals(1.0, ContrastCalculator.ratio(ContrastCalculator.WHITE, ContrastCalculator.WHITE), 0.001)
    }

    @Test
    fun amberOnWhiteIsCaughtAsUnreadable() {
        val amber = 0xFFFFB300.toInt()
        val ratio = ContrastCalculator.ratio(amber, ContrastCalculator.WHITE)
        assertTrue("amber on white measured $ratio", ratio < ContrastCalculator.AA_LARGE)
        // Amber cannot carry white text, but it is a fine background for black text: the policy
        // picks the foreground that passes instead of trusting the palette.
        val (foreground, passes) = ContrastCalculator.readableOn(amber)
        assertTrue(passes)
        assertEquals(ContrastCalculator.BLACK, foreground)
        assertTrue(ContrastCalculator.ratio(ContrastCalculator.WHITE, amber) < ContrastCalculator.AA_LARGE)
    }

    @Test
    fun ensuredRatioReachesTheTarget() {
        val amber = 0xFFFFB300.toInt()
        val adjusted = ContrastCalculator.ensureRatio(amber, ContrastCalculator.WHITE, ContrastCalculator.AA_NORMAL, towardWhite = false)
        assertTrue(ContrastCalculator.ratio(adjusted, ContrastCalculator.WHITE) >= ContrastCalculator.AA_NORMAL)
    }

    @Test
    fun readableOnDarkBackgroundChoosesWhite() {
        val (foreground, passes) = ContrastCalculator.readableOn(0xFF101418.toInt())
        assertEquals(ContrastCalculator.WHITE, foreground)
        assertTrue(passes)
    }

    @Test
    fun smallFontTargetsStayAtThePlatformMinimum() {
        assertEquals(48, TouchTargetPolicy.targetDp(1.0f))
        assertEquals(48, TouchTargetPolicy.targetDp(1.3f))
        assertTrue(TouchTargetPolicy.meetsMinimum(48))
        assertFalse(TouchTargetPolicy.meetsMinimum(32))
    }

    @Test
    fun targetsGrowWithLargeFontsAndStayBounded() {
        val large = TouchTargetPolicy.targetDp(1.6f)
        assertTrue(large > 48)
        assertTrue(large <= TouchTargetPolicy.MAX_DP)
        assertEquals(TouchTargetPolicy.MAX_DP, TouchTargetPolicy.targetDp(5.0f))
        assertEquals(16, TouchTargetPolicy.rowPaddingDp(1.6f))
        assertEquals(8, TouchTargetPolicy.rowPaddingDp(1.0f))
    }

    @Test
    fun countersStackAtLargeFontScales() {
        assertEquals(FontScaleLayoutPolicy.Arrangement.INLINE, FontScaleLayoutPolicy.forCounters(1.0f, 3))
        assertEquals(FontScaleLayoutPolicy.Arrangement.STACKED, FontScaleLayoutPolicy.forCounters(1.5f, 3))
        assertEquals(FontScaleLayoutPolicy.Arrangement.INLINE, FontScaleLayoutPolicy.forCounters(1.5f, 0))
        assertEquals(3, FontScaleLayoutPolicy.labelMaxLines(1.6f))
        assertEquals(2, FontScaleLayoutPolicy.labelMaxLines(1.0f))
    }

    @Test
    fun screenReaderLabelsReadLikeSentences() {
        assertEquals("1 ad blocked", ScreenReaderLabels.blockedCount(1))
        assertEquals("1284 ads blocked", ScreenReaderLabels.blockedCount(1284))
        assertEquals("No ads blocked yet", ScreenReaderLabels.blockedCountFriendly(0))
        assertEquals(
            "1284 ads blocked, up 12 percent from yesterday",
            ScreenReaderLabels.blockedCountWithChange(1284, 12),
        )
        assertEquals(
            "20 ads blocked, down 4 percent from yesterday",
            ScreenReaderLabels.blockedCountWithChange(20, -4),
        )
        assertEquals("1 tracking parameter stripped", ScreenReaderLabels.trackerCount(1))
    }

    @Test
    fun reducedMotionCollapsesDurations() {
        assertEquals(0, ReducedMotionPolicy.plan(0f).durationMs)
        assertFalse(ReducedMotionPolicy.plan(0f).animates)
        assertEquals(ReducedMotionPolicy.SHORT_MS, ReducedMotionPolicy.plan(0.5f).durationMs)
        assertEquals(ReducedMotionPolicy.SHORT_MS, ReducedMotionPolicy.plan(1.0f, powerSaveMode = true).durationMs)
        assertEquals(ReducedMotionPolicy.FULL_MS, ReducedMotionPolicy.plan(1.0f).durationMs)
    }

    @Test
    fun announcementsMatchSeverityAndSkipRepeats() {
        assertEquals(AnnouncementPolicy.Mode.ASSERTIVE, AnnouncementPolicy.modeFor(AnnouncementPolicy.Event.PROTECTION_STOPPED))
        assertEquals(AnnouncementPolicy.Mode.POLITE, AnnouncementPolicy.modeFor(AnnouncementPolicy.Event.COUNTER_CHANGED))
        assertEquals(
            AnnouncementPolicy.Mode.NONE,
            AnnouncementPolicy.modeForValueChange(AnnouncementPolicy.Event.COUNTER_CHANGED, "12", "12"),
        )
        assertEquals(
            AnnouncementPolicy.Mode.POLITE,
            AnnouncementPolicy.modeForValueChange(AnnouncementPolicy.Event.COUNTER_CHANGED, "11", "12"),
        )
        assertEquals("assertive", AnnouncementPolicy.liveRegion(AnnouncementPolicy.Mode.ASSERTIVE))
    }
}
