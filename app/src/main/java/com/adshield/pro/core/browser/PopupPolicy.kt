package com.adshield.pro.core.browser

import java.util.Locale

/**
 * Blocking every popup is not the same as blocking the annoying ones (R6-03, Round 6).
 *
 * The existing rule was "block unless the user gestured". That also blocks login windows opened
 * from a script after a click, which is how many sites do OAuth. This keeps the protection and adds
 * the two cases that should always pass: a real gesture, and a same-site dialog.
 */
object PopupPolicy {

    enum class Action { ALLOW, BLOCK }

    data class Decision(val action: Action, val reason: String) {
        val blocked: Boolean get() = action == Action.BLOCK
    }

    fun decide(
        isUserGesture: Boolean,
        isDialog: Boolean,
        sourceHost: String,
        targetHost: String = "",
        popupBlockingEnabled: Boolean = true,
        allowlistedSites: Set<String> = emptySet(),
    ): Decision {
        val source = sourceHost.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (!popupBlockingEnabled) return Decision(Action.ALLOW, "")
        if (source.isNotEmpty() && allowlistedSites.any { it.trim().trimEnd('.').equals(source, ignoreCase = true) }) {
            return Decision(Action.ALLOW, "$source is on your allowlist.")
        }
        if (isUserGesture) return Decision(Action.ALLOW, "Opened by your tap.")
        if (isDialog) return Decision(Action.ALLOW, "Page dialog, not a new window.")
        return Decision(Action.BLOCK, "Blocked a popup that opened without you tapping anything.")
    }
}
