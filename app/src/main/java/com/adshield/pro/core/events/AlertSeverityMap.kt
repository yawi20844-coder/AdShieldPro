package com.adshield.pro.core.events

/**
 * Gives every alert a severity before anything decides to show it (R9-01, Round 9).
 *
 * Without this, "filter list updated" and "the VPN failed to start" went through the same path and
 * competed for the same attention. Severity decides channel, whether quiet hours apply, and how
 * loud the notification may be.
 */
object AlertSeverityMap {

    enum class Severity { INFO, WARNING, CRITICAL }

    enum class Kind(val severity: Severity, val bypassesQuietHours: Boolean) {
        FILTER_SYNC_OK(Severity.INFO, false),
        FILTER_SYNC_FAILED(Severity.WARNING, false),
        LIST_STALE(Severity.WARNING, false),
        MAINTENANCE_DONE(Severity.INFO, false),
        LOW_STORAGE(Severity.WARNING, false),
        PROTECTION_DEGRADED(Severity.CRITICAL, true),
        RESOLVER_PROBE_FAILED(Severity.CRITICAL, true),
        VPN_STOPPED_UNEXPECTEDLY(Severity.CRITICAL, true),
        UPDATE_AVAILABLE(Severity.INFO, false),
    }

    fun severityOf(kind: Kind): Severity = kind.severity

    fun mayBypassQuietHours(kind: Kind): Boolean = kind.bypassesQuietHours

    fun channelFor(kind: Kind): String = when (kind.severity) {
        Severity.CRITICAL -> NotificationChannelPlan.SECURITY_ALERTS
        Severity.WARNING -> NotificationChannelPlan.SECURITY_ALERTS
        Severity.INFO -> NotificationChannelPlan.MAINTENANCE
    }

    fun importanceFor(kind: Kind): Int = when (kind.severity) {
        Severity.CRITICAL -> NotificationChannelPlan.IMPORTANCE_HIGH
        Severity.WARNING -> NotificationChannelPlan.IMPORTANCE_DEFAULT
        Severity.INFO -> NotificationChannelPlan.IMPORTANCE_LOW
    }
}
