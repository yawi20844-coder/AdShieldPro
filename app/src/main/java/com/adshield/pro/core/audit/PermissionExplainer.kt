package com.adshield.pro.core.audit

/**
 * Plain-language explanations for what AdShield asks Android for (R20-20, EV-033).
 *
 * A VPN app requesting "QUERY_ALL_PACKAGES" or "FOREGROUND_SERVICE_SPECIAL_USE" is alarming unless
 * the user is told why. This maps each declared permission to a purpose, a risk tier, and where it
 * is used - and flags anything declared but unexplained, so a future permission cannot slip into
 * the manifest without a sentence justifying it.
 */
object PermissionExplainer {

    enum class Risk { LOW, MEDIUM, HIGH }

    data class Entry(
        val permission: String,
        val purpose: String,
        val usedBy: String,
        val risk: Risk,
    )

    data class Report(
        val explained: List<Entry>,
        val unexplained: List<String>,
        val highestRisk: Risk,
    ) {
        val summary: String
            get() = if (unexplained.isEmpty()) {
                "${explained.size} permission(s), all explained; highest risk ${highestRisk.name.lowercase()}."
            } else {
                "${explained.size} explained, ${unexplained.size} without an explanation: ${unexplained.joinToString(", ")}."
            }
    }

    private val TABLE: Map<String, Entry> = listOf(
        Entry(
            "android.permission.INTERNET",
            "Fetch filter lists, check for updates and resolve DNS queries.",
            "DNS engine, update checker",
            Risk.LOW,
        ),
        Entry(
            "android.permission.FOREGROUND_SERVICE",
            "Keep filtering running while the screen is off.",
            "VPN service",
            Risk.LOW,
        ),
        Entry(
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
            "Android 14+ requires a declared type for a VPN foreground service.",
            "VPN service",
            Risk.LOW,
        ),
        Entry(
            "android.permission.POST_NOTIFICATIONS",
            "Show the ongoing protection notification and alert you when protection stops.",
            "VPN service",
            Risk.LOW,
        ),
        Entry(
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "Restart protection after a reboot when the user enabled that preference.",
            "Boot receiver",
            Risk.MEDIUM,
        ),
        Entry(
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "Open Android's installer for a signed update the user chose to download.",
            "Update flow",
            Risk.HIGH,
        ),
        Entry(
            "android.permission.QUERY_ALL_PACKAGES",
            "Show app names for DNS attribution and per-app statistics.",
            "Activity and stats screens",
            Risk.MEDIUM,
        ),
        Entry(
            "android.permission.ACCESS_NETWORK_STATE",
            "Pause downloads on metered networks and report connectivity honestly.",
            "Workers, update flow",
            Risk.LOW,
        ),
        Entry(
            "android.permission.WAKE_LOCK",
            "Finish a filter sync that is already running before the device sleeps.",
            "Sync worker",
            Risk.LOW,
        ),
        Entry(
            "android.permission.USE_BIOMETRIC",
            "Optional lock for exported settings.",
            "Export flow",
            Risk.MEDIUM,
        ),
        Entry(
            "com.android.vending.BILLING",
            "Legacy purchase check; AdShield is free and this should be removed.",
            "Billing (deprecated)",
            Risk.HIGH,
        ),
    ).associateBy { it.permission }

    private val BILLING_PERMISSION = "com.android.vending.BILLING"

    fun explain(permission: String): Entry = TABLE[permission] ?: Entry(
        permission = permission,
        purpose = "No explanation recorded. Do not ship this permission until one is written.",
        usedBy = "Unreviewed",
        risk = Risk.HIGH,
    )

    fun isKnown(permission: String): Boolean = permission in TABLE

    /** @param declared every `<uses-permission>` in the manifest */
    fun audit(declared: List<String>): Report {
        val unique = declared.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        val explained = unique.mapNotNull { TABLE[it] }
        val unexplained = unique.filter { it !in TABLE }
        val highest = explained.maxByOrNull { it.risk.ordinal }?.risk ?: Risk.LOW
        return Report(explained, unexplained, highest)
    }

    /** Permissions that should not exist in a free, local-only build. */
    fun deprecatedInFreeBuild(declared: List<String>): List<String> =
        declared.filter { it == BILLING_PERMISSION }
}
