package com.adshield.pro.core.trust

/**
 * Explains why protection is not running when another VPN is (R20-10, EV-023).
 *
 * Android allows exactly one VPN at a time. When a user connects a commercial VPN, AdShield is
 * silently torn down, and the home screen just shows "off". That is the single most common
 * "the app stopped working" report for DNS blockers, and the honest answer is a diagnosis, not a
 * retry loop: the app cannot and must not fight another VPN.
 *
 * Pure state mapping. The caller supplies the flags from the platform; this returns plain-language
 * status with the steps that actually exist on Android.
 */
object VpnCoexistenceAdvisor {

    enum class PrivateDns { OFF, OPPORTUNISTIC, STRICT_HOSTNAME, UNKNOWN }

    data class State(
        val ourServiceRunning: Boolean,
        val otherVpnActive: Boolean = false,
        val alwaysOnVpnIsOurs: Boolean = false,
        val lockdownEnabled: Boolean = false,
        val privateDns: PrivateDns = PrivateDns.UNKNOWN,
        val notificationsAllowed: Boolean = true,
        val batteryOptimizationExempt: Boolean = false,
    )

    data class Advice(
        val status: String,
        val severity: Int,
        val headline: String,
        val steps: List<String>,
    )

    fun advise(state: State): Advice {
        if (state.ourServiceRunning) {
            val notes = ArrayList<String>()
            if (state.privateDns == PrivateDns.STRICT_HOSTNAME) {
                notes += "Private DNS is set to a hostname, so Android encrypts DNS before AdShield sees it; " +
                    "filtering will have limited effect until Private DNS is set to Automatic."
            }
            if (state.otherVpnActive) {
                notes += "Another VPN is also reported active; if filtering stops, that VPN has taken the tunnel."
            }
            return Advice(
                status = "protected",
                severity = 0,
                headline = "Protection is running.",
                steps = notes,
            )
        }

        if (state.otherVpnActive) {
            return Advice(
                status = "blocked_by_other_vpn",
                severity = 3,
                headline = "Another VPN has the tunnel, so AdShield is paused.",
                steps = listOf(
                    "Android allows one VPN at a time; this is a platform limit, not an app bug.",
                    "Disconnect the other VPN, then turn AdShield protection back on.",
                    "If you need both, keep the other VPN for traffic and use AdShield's blocklists there if it supports DNS filtering.",
                ),
            )
        }

        if (state.alwaysOnVpnIsOurs && state.lockdownEnabled) {
            return Advice(
                status = "locked_down",
                severity = 3,
                headline = "AdShield is set as always-on with lockdown, but the service is not running.",
                steps = listOf(
                    "Lockdown blocks all traffic while the VPN is down, so nothing will load until the service starts.",
                    "Open AdShield and start protection, or turn off \"Block connections without VPN\" in Android VPN settings.",
                ),
            )
        }

        if (!state.notificationsAllowed) {
            return Advice(
                status = "notifications_blocked",
                severity = 1,
                headline = "Protection is off and the app cannot tell you why.",
                steps = listOf(
                    "Allow notifications for AdShield so a stopped service is visible.",
                    "Then turn protection back on from the home screen.",
                ),
            )
        }

        if (!state.batteryOptimizationExempt) {
            return Advice(
                status = "possible_battery_stop",
                severity = 2,
                headline = "Protection is off; Android may have stopped the service to save battery.",
                steps = listOf(
                    "Turn protection back on.",
                    "If it stops again, allow AdShield to run without battery optimization in Android settings.",
                ),
            )
        }

        return Advice(
            status = "off",
            severity = 1,
            headline = "Protection is off.",
            steps = listOf("Turn protection on from the home screen."),
        )
    }
}
