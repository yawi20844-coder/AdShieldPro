package com.adshield.pro.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.adshield.pro.MainActivity
import com.adshield.pro.core.presentation.QuickTileStateModel
import com.adshield.pro.data.repository.AdShieldRepository
import com.adshield.pro.domain.model.VpnStatus
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Quick Settings tile (R3-06, Round 3).
 *
 * The tile is a view onto the same runtime state the Home screen uses - it deliberately does not
 * keep its own copy, so it can never disagree with the app. All wording and the "is it really
 * active?" decision come from [QuickTileStateModel]; this class only translates to the platform
 * tile API and sends the two intents that need no new consent (pause, resume).
 *
 * Turning protection *on* requires VPN consent, which cannot be requested from a tile, so that
 * case opens the app instead of failing silently.
 */
@AndroidEntryPoint
class AdShieldTileService : TileService() {

    @Inject
    lateinit var repository: AdShieldRepository

    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    override fun onClick() {
        super.onClick()
        when (repository.vpnRuntimeState.value.status) {
            VpnStatus.CONNECTED -> sendToService(AdShieldVpnService.ACTION_PAUSE_VPN)
            VpnStatus.PAUSED -> sendToService(AdShieldVpnService.ACTION_RESUME_VPN)
            else -> openApp()
        }
        render()
    }

    private fun sendToService(action: String) {
        val intent = Intent(this, AdShieldVpnService::class.java).setAction(action)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE),
            )
        } else {
            // Below API 34 the PendingIntent overload does not exist, so the Intent overload is
            // the only supported call there. Lint cannot see the version guard across the branch.
            @SuppressLint("StartActivityAndCollapseDeprecated")
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun render() {
        val tile = qsTile ?: return
        val state = repository.vpnRuntimeState.value
        val model = QuickTileStateModel.render(
            QuickTileStateModel.Input(
                state = when (state.status) {
                    VpnStatus.CONNECTED -> QuickTileStateModel.ProtectionState.ACTIVE
                    VpnStatus.PAUSED -> QuickTileStateModel.ProtectionState.PAUSED
                    VpnStatus.STARTING, VpnStatus.RECONNECTING -> QuickTileStateModel.ProtectionState.PREPARING
                    VpnStatus.ERROR -> QuickTileStateModel.ProtectionState.ERROR
                    VpnStatus.DISCONNECTED -> QuickTileStateModel.ProtectionState.OFF
                },
                blockedToday = state.sessionBlockedQueries,
                errorMessage = state.lastError,
            ),
        )
        tile.label = "AdShield"
        tile.state = if (model.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = model.secondary
        tile.contentDescription = model.contentDescription
        tile.updateTile()
    }
}
