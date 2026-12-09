package com.adshield.pro.core.service

/**
 * Maps Android foreground-service/VPN launch failures into actionable, non-sensitive text.
 * Kept platform-free so both the UI and boot receiver can be regression-tested on the JVM.
 */
object VpnStartFailure {
    fun describe(error: Throwable): String {
        val causeChain = generateSequence(error) { it.cause }.toList()
        if (causeChain.any { it is SecurityException }) {
            return "Android denied VPN access. Open VPN settings, approve AdShield Pro, and disable " +
                "Always-on VPN for any other app before trying again."
        }
        if (causeChain.any {
                it.javaClass.simpleName == "ForegroundServiceStartNotAllowedException" ||
                    it.message?.contains("not allowed to start service", ignoreCase = true) == true
            }) {
            return "Android blocked a background VPN start. Open AdShield Pro and turn on protection " +
                "from the app while it is visible."
        }
        if (causeChain.any { it.javaClass.simpleName == "ForegroundServiceDidNotStartInTimeException" }) {
            return "Android did not receive the VPN service start in time. Please try again."
        }
        return when (error) {
            is IllegalArgumentException -> "Android rejected the VPN service request. Reopen AdShield Pro and retry."
            is IllegalStateException -> "Android could not start the VPN service. Open AdShield Pro and retry."
            else -> "Could not start VPN protection (${error.javaClass.simpleName}). Please retry."
        }
    }
}
