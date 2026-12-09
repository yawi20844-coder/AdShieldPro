package com.adshield.pro.core.events

/**
 * One list of notification channels for the whole app (R9-05, Round 9).
 *
 * Channels were created wherever a notification was posted, with importance chosen ad hoc. Two
 * places creating "the same" channel with different importance is a bug the user sees as a
 * notification that is sometimes silent. This is the single definition.
 */
object NotificationChannelPlan {

    const val VPN_STATUS = "adshield_vpn_status"
    const val SECURITY_ALERTS = "adshield_security_alerts"
    const val MAINTENANCE = "adshield_maintenance"
    const val UPDATES = "adshield_updates"

    // Mirrors NotificationManager.IMPORTANCE_* without importing Android into core/.
    const val IMPORTANCE_LOW = 2
    const val IMPORTANCE_DEFAULT = 3
    const val IMPORTANCE_HIGH = 4

    data class Channel(
        val id: String,
        val title: String,
        val description: String,
        val importance: Int,
        val showsBadge: Boolean = false,
    )

    val channels: List<Channel> = listOf(
        Channel(
            id = VPN_STATUS,
            title = "Protection status",
            description = "Ongoing notification that shows whether AdShield is protecting this device.",
            importance = IMPORTANCE_LOW,
        ),
        Channel(
            id = SECURITY_ALERTS,
            title = "Security alerts",
            description = "Protection stopped, resolver unreachable, or a list could not be verified.",
            importance = IMPORTANCE_HIGH,
            showsBadge = true,
        ),
        Channel(
            id = MAINTENANCE,
            title = "Maintenance and lists",
            description = "List updates, cleaning suggestions and background housekeeping.",
            importance = IMPORTANCE_LOW,
        ),
        Channel(
            id = UPDATES,
            title = "App updates",
            description = "A new AdShield Pro version is available.",
            importance = IMPORTANCE_DEFAULT,
        ),
    )

    fun channel(id: String): Channel? = channels.firstOrNull { it.id == id }

    fun ids(): List<String> = channels.map { it.id }

    /** Other channel ids that must not carry [severity] alerts. */
    fun channelsFor(severity: AlertSeverityMap.Severity): List<String> = when (severity) {
        AlertSeverityMap.Severity.CRITICAL, AlertSeverityMap.Severity.WARNING -> listOf(SECURITY_ALERTS)
        AlertSeverityMap.Severity.INFO -> listOf(MAINTENANCE, UPDATES, VPN_STATUS)
    }
}
