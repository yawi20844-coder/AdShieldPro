package com.adshield.pro.core

import com.adshield.pro.core.presentation.ProtectionBannerModel
import com.adshield.pro.core.presentation.ProtectionBannerModel.Action
import com.adshield.pro.core.presentation.ProtectionBannerModel.Input
import com.adshield.pro.core.presentation.ProtectionBannerModel.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R3-01 - the Home banner must say what happened and what to do, never a bare "off". */
class ProtectionBannerModelTest {

    @Test
    fun healthyProtectionShowsNoBanner() {
        val banner = ProtectionBannerModel.banner(Input(protectionRunning = true))
        assertFalse(banner.visible)
        assertEquals(ProtectionBannerModel.Banner.HIDDEN, banner)
    }

    @Test
    fun strictPrivateDnsIsExplainedEvenWhileRunning() {
        val banner = ProtectionBannerModel.banner(Input(protectionRunning = true, strictPrivateDns = true))
        assertTrue(banner.visible)
        assertEquals(Tone.INFO, banner.tone)
        assertTrue(banner.detail.contains("Private DNS"))
    }

    @Test
    fun pausedIsDifferentFromBroken() {
        val banner = ProtectionBannerModel.banner(Input(protectionRunning = false, paused = true))
        assertEquals(Tone.INFO, banner.tone)
        assertEquals(Action.RESUME, banner.action)
        assertEquals("Resume", banner.actionLabel)
    }

    @Test
    fun errorIsCriticalAndActionable() {
        val banner = ProtectionBannerModel.banner(
            Input(protectionRunning = false, lastError = "Android rejected the VPN route"),
        )
        assertEquals(Tone.CRITICAL, banner.tone)
        assertEquals(Action.TURN_ON, banner.action)
        assertTrue(banner.detail.contains("rejected"))
    }

    @Test
    fun portalSuspicionSuggestsAllowlistingProbes() {
        val banner = ProtectionBannerModel.banner(
            Input(protectionRunning = false, captivePortalSuspected = true),
        )
        assertEquals(Tone.WARN, banner.tone)
        assertEquals(Action.ALLOW_PROBES, banner.action)
    }

    @Test
    fun otherVpnPointsAtAndroidSettings() {
        val banner = ProtectionBannerModel.banner(
            Input(protectionRunning = false, otherVpnActive = true),
        )
        assertEquals(Tone.CRITICAL, banner.tone)
        assertEquals(Action.OPEN_VPN_SETTINGS, banner.action)
        assertTrue(banner.title.contains("Another VPN"))
    }

    @Test
    fun lockdownIsCritical() {
        val banner = ProtectionBannerModel.banner(
            Input(protectionRunning = false, alwaysOnLockdown = true),
        )
        assertEquals(Tone.CRITICAL, banner.tone)
        assertEquals(Action.OPEN_VPN_SETTINGS, banner.action)
    }

    @Test
    fun plainOffIsInformational() {
        val banner = ProtectionBannerModel.banner(
            Input(protectionRunning = false, batteryOptimizationExempt = true),
        )
        assertEquals(Tone.INFO, banner.tone)
        assertEquals(Action.TURN_ON, banner.action)
        assertEquals("Turn on", banner.actionLabel)
    }

    @Test
    fun batteryStopIsAWarning() {
        val banner = ProtectionBannerModel.banner(
            Input(protectionRunning = false, batteryOptimizationExempt = false),
        )
        assertEquals(Tone.WARN, banner.tone)
    }

    @Test
    fun everyVisibleBannerHasTitleAndDetail() {
        val cases = listOf(
            Input(false, paused = true),
            Input(false, lastError = "boom"),
            Input(false, captivePortalSuspected = true),
            Input(false, otherVpnActive = true),
            Input(false),
            Input(true, strictPrivateDns = true),
        )
        for (case in cases) {
            val banner = ProtectionBannerModel.banner(case)
            assertTrue(banner.visible)
            assertTrue(banner.title.isNotBlank())
            assertTrue(banner.detail.isNotBlank())
        }
    }
}
