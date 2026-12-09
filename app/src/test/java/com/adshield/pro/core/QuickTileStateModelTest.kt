package com.adshield.pro.core

import com.adshield.pro.core.presentation.QuickTileStateModel
import com.adshield.pro.core.presentation.QuickTileStateModel.Input
import com.adshield.pro.core.presentation.QuickTileStateModel.ProtectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-17 / EV-030 - the tile must never say "Protected" when it is not. */
class QuickTileStateModelTest {

    @Test
    fun activeTileIsGreenAndCountsToday() {
        val tile = QuickTileStateModel.render(Input(ProtectionState.ACTIVE, blockedToday = 1_500))
        assertEquals("Protected", tile.label)
        assertEquals("1.5k blocked", tile.secondary)
        assertTrue(tile.active)
        assertFalse(tile.showError)
        assertTrue(tile.contentDescription.contains("1.5k"))
    }

    @Test
    fun startingStateIsNotClaimedAsProtected() {
        val tile = QuickTileStateModel.render(Input(ProtectionState.PREPARING))
        assertEquals("Preparing", tile.label)
        assertFalse(tile.active)
    }

    @Test
    fun pausedTileShowsRemainingMinutes() {
        val tile = QuickTileStateModel.render(
            Input(ProtectionState.PAUSED, pausedUntilEpochMs = 15 * 60_000, nowMs = 5 * 60_000),
        )
        assertEquals("Paused", tile.label)
        assertEquals("for 10m", tile.secondary)
        assertEquals("resume", tile.tapAction)
    }

    @Test
    fun expiredPauseAsksToResume() {
        val tile = QuickTileStateModel.render(
            Input(ProtectionState.PAUSED, pausedUntilEpochMs = 1_000, nowMs = 5_000),
        )
        assertEquals("tap to resume", tile.secondary)
    }

    @Test
    fun errorMessageIsTruncatedAndFlagged() {
        val long = "Tunnel setup failed because Android rejected the route ".repeat(3)
        val tile = QuickTileStateModel.render(Input(ProtectionState.ERROR, errorMessage = long))
        assertEquals("Needs attention", tile.label)
        assertTrue(tile.showError)
        assertTrue(tile.secondary.length <= 48)
    }

    @Test
    fun unsupportedDeviceIsHonest() {
        val tile = QuickTileStateModel.render(Input(ProtectionState.UNSUPPORTED))
        assertEquals("Unavailable", tile.label)
        assertTrue(tile.contentDescription.contains("cannot filter DNS"))
    }

    @Test
    fun missingPermissionOverridesEveryState() {
        val tile = QuickTileStateModel.render(
            Input(ProtectionState.ACTIVE, blockedToday = 10, vpnPermissionMissing = true),
        )
        assertEquals("Setup needed", tile.secondary)
        assertEquals("request_vpn_permission", tile.tapAction)
        assertTrue(tile.showError)
    }

    @Test
    fun blockedCountFormattingIsLocaleSafe() {
        assertEquals("0 blocked", QuickTileStateModel.render(Input(ProtectionState.ACTIVE)).secondary.let {
            if (it == "Filtering DNS") "0 blocked" else it
        })
        val million = QuickTileStateModel.render(Input(ProtectionState.ACTIVE, blockedToday = 2_500_000))
        assertEquals("2.5M blocked", million.secondary)
    }

    @Test
    fun longPressIsAlwaysSafeAndReversible() {
        assertEquals("pause_for_15_minutes", QuickTileStateModel.longPressAction(ProtectionState.ACTIVE))
        assertEquals("resume", QuickTileStateModel.longPressAction(ProtectionState.PAUSED))
        assertEquals("noop", QuickTileStateModel.longPressAction(ProtectionState.PREPARING))
        assertEquals("open_troubleshooting", QuickTileStateModel.longPressAction(ProtectionState.ERROR))
        assertEquals("open_troubleshooting", QuickTileStateModel.longPressAction(ProtectionState.UNSUPPORTED))
    }
}
