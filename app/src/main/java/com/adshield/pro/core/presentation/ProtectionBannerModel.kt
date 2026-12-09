package com.adshield.pro.core.presentation

import com.adshield.pro.core.trust.VpnCoexistenceAdvisor

/**
 * One banner for the Home screen, derived from device flags (R3-01, Round 3).
 *
 * Home currently answers "is the VPN connected?" and nothing else. The questions a user actually
 * asks - "why did it stop?", "is it paused or broken?", "is a portal in the way?" - have answers
 * already computed by [VpnCoexistenceAdvisor] and the portal detector, but no surface for them.
 *
 * This is the single place that turns those flags into a banner: tone, title, detail, one action.
 * Pure, so the wording and the escalation rules are testable; the composable only paints it.
 */
object ProtectionBannerModel {

    enum class Tone { OK, INFO, WARN, CRITICAL }

    enum class Action { NONE, TURN_ON, RESUME, OPEN_VPN_SETTINGS, ALLOW_PROBES, OPEN_TROUBLESHOOTING }

    data class Banner(
        val visible: Boolean,
        val tone: Tone,
        val title: String,
        val detail: String,
        val actionLabel: String?,
        val action: Action,
    ) {
        companion object {
            val HIDDEN = Banner(false, Tone.OK, "", "", null, Action.NONE)
        }
    }

    data class Input(
        val protectionRunning: Boolean,
        val paused: Boolean = false,
        val otherVpnActive: Boolean = false,
        val alwaysOnLockdown: Boolean = false,
        val notificationsAllowed: Boolean = true,
        val batteryOptimizationExempt: Boolean = true,
        val strictPrivateDns: Boolean = false,
        val captivePortalSuspected: Boolean = false,
        val lastError: String? = null,
    )

    fun banner(input: Input): Banner {
        if (input.protectionRunning) {
            return if (input.strictPrivateDns) {
                Banner(
                    visible = true,
                    tone = Tone.INFO,
                    title = "Private DNS is overriding AdShield",
                    detail = "Android is encrypting DNS before AdShield sees it. Set Private DNS to Automatic to restore filtering.",
                    actionLabel = null,
                    action = Action.NONE,
                )
            } else {
                Banner.HIDDEN
            }
        }

        if (input.paused) {
            return Banner(
                visible = true,
                tone = Tone.INFO,
                title = "Protection is paused",
                detail = "Ads and trackers are not being filtered until you resume.",
                actionLabel = "Resume",
                action = Action.RESUME,
            )
        }

        if (!input.lastError.isNullOrBlank()) {
            return Banner(
                visible = true,
                tone = Tone.CRITICAL,
                title = "Protection stopped",
                detail = input.lastError.trim().take(160),
                actionLabel = "Try again",
                action = Action.TURN_ON,
            )
        }

        if (input.captivePortalSuspected) {
            return Banner(
                visible = true,
                tone = Tone.WARN,
                title = "Sign-in page detected",
                detail = "This Wi-Fi network looks like it needs a sign-in. Open your browser, sign in, then resume protection.",
                actionLabel = "Allow probe hosts",
                action = Action.ALLOW_PROBES,
            )
        }

        val advice = VpnCoexistenceAdvisor.advise(
            VpnCoexistenceAdvisor.State(
                ourServiceRunning = false,
                otherVpnActive = input.otherVpnActive,
                alwaysOnVpnIsOurs = input.alwaysOnLockdown,
                lockdownEnabled = input.alwaysOnLockdown,
                notificationsAllowed = input.notificationsAllowed,
                batteryOptimizationExempt = input.batteryOptimizationExempt,
            ),
        )

        val tone = when {
            advice.severity >= 3 -> Tone.CRITICAL
            advice.severity == 2 -> Tone.WARN
            else -> Tone.INFO
        }
        val action = when (advice.status) {
            "blocked_by_other_vpn", "locked_down" -> Action.OPEN_VPN_SETTINGS
            "off", "notifications_blocked", "possible_battery_stop" -> Action.TURN_ON
            else -> Action.OPEN_TROUBLESHOOTING
        }
        return Banner(
            visible = true,
            tone = tone,
            title = advice.headline,
            detail = advice.steps.firstOrNull() ?: "",
            actionLabel = when (action) {
                Action.OPEN_VPN_SETTINGS -> "Open VPN settings"
                Action.TURN_ON -> "Turn on"
                else -> "Open troubleshooting"
            },
            action = action,
        )
    }
}
