package com.adshield.pro.core.presentation

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure state mapping for the Quick Settings tile and home-screen widget (R20-17, EV-030).
 *
 * Both surfaces are written repeatedly by the system with no composition context, so the logic
 * must be a pure function of state: same inputs, same label, same accessibility text. It also
 * keeps the tile honest - "Preparing" while the tunnel is being established, never a green
 * "Protected" that the user cannot trust.
 */
object QuickTileStateModel {

    enum class ProtectionState { ACTIVE, PREPARING, PAUSED, OFF, ERROR, UNSUPPORTED }

    data class Input(
        val state: ProtectionState,
        val blockedToday: Long = 0,
        val pausedUntilEpochMs: Long? = null,
        val nowMs: Long = 0,
        val errorMessage: String? = null,
        val vpnPermissionMissing: Boolean = false,
    )

    data class Tile(
        val label: String,
        val secondary: String,
        val contentDescription: String,
        val active: Boolean,
        val showError: Boolean,
        val tapAction: String,
    )

    fun render(input: Input): Tile {
        if (input.vpnPermissionMissing) {
            return Tile(
                label = "AdShield",
                secondary = "Setup needed",
                contentDescription = "AdShield needs VPN permission. Double tap to finish setup.",
                active = false,
                showError = true,
                tapAction = "request_vpn_permission",
            )
        }

        return when (input.state) {
            ProtectionState.ACTIVE -> {
                val blocked = formatCount(input.blockedToday)
                Tile(
                    label = "Protected",
                    secondary = if (input.blockedToday > 0) "$blocked blocked" else "Filtering DNS",
                    contentDescription = "AdShield protection is active. $blocked requests blocked today. Double tap to open the app.",
                    active = true,
                    showError = false,
                    tapAction = "open_app",
                )
            }
            ProtectionState.PREPARING -> Tile(
                label = "Preparing",
                secondary = "Starting tunnel",
                contentDescription = "AdShield is starting protection. Double tap to open the app.",
                active = false,
                showError = false,
                tapAction = "open_app",
            )
            ProtectionState.OFF -> Tile(
                label = "Off",
                secondary = "tap to turn on",
                contentDescription = "AdShield protection is off. Double tap to turn it on.",
                active = false,
                showError = false,
                tapAction = "turn_on",
            )
            ProtectionState.PAUSED -> {
                val remaining = remainingMinutes(input.pausedUntilEpochMs, input.nowMs)
                Tile(
                    label = "Paused",
                    secondary = if (remaining > 0) "for ${remaining}m" else "tap to resume",
                    contentDescription = "AdShield protection is paused" +
                        (if (remaining > 0) " for about $remaining more minutes" else "") +
                        ". Double tap to resume.",
                    active = false,
                    showError = false,
                    tapAction = "resume",
                )
            }
            ProtectionState.ERROR -> Tile(
                label = "Needs attention",
                secondary = (input.errorMessage ?: "Protection stopped").take(48),
                contentDescription = "AdShield needs attention: ${input.errorMessage ?: "protection stopped"}. Double tap to open the app.",
                active = false,
                showError = true,
                tapAction = "open_app",
            )
            ProtectionState.UNSUPPORTED -> Tile(
                label = "Unavailable",
                secondary = "VPN not supported",
                contentDescription = "This device does not support Android's VPN service, so AdShield cannot filter DNS here.",
                active = false,
                showError = false,
                tapAction = "open_app",
            )
        }
    }

    /** Long-press action, mirroring what the tile offers: never destructive, always reversible. */
    fun longPressAction(state: ProtectionState): String = when (state) {
        ProtectionState.ACTIVE -> "pause_for_15_minutes"
        ProtectionState.PAUSED -> "resume"
        ProtectionState.OFF -> "turn_on"
        ProtectionState.PREPARING -> "noop"
        ProtectionState.ERROR, ProtectionState.UNSUPPORTED -> "open_troubleshooting"
    }

    private fun remainingMinutes(until: Long?, now: Long): Int {
        if (until == null) return 0
        val delta = until - now
        if (delta <= 0) return 0
        return (delta / 60_000.0).roundToInt()
    }

    private fun formatCount(value: Long): String = when {
        value >= 1_000_000 -> String.format(Locale.ROOT, "%.1fM", value / 1_000_000.0)
        value >= 1_000 -> String.format(Locale.ROOT, "%.1fk", value / 1_000.0)
        else -> value.toString()
    }
}
