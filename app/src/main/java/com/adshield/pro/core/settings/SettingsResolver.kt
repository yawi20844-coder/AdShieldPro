package com.adshield.pro.core.settings

import com.adshield.pro.domain.model.DnsProtocol
import com.adshield.pro.domain.model.ProtectionMode

/**
 * Turns whatever is stored into one effective configuration, and says what it had to change (R13-F01).
 *
 * Today `UserPreferencesRepository.settingsFlow` resolves every enum with
 * `runCatching { Enum.valueOf(…) }.getOrDefault(…)`, and every numeric setter silently clamps. Three
 * consequences are real and none of them is visible to the user:
 *
 *  - A stored value that cannot be read becomes indistinguishable from a choice. The settings screen
 *    shows `STANDARD` and `DOH` whether the user picked them or the parser gave up.
 *  - A clamped request ("retention 500 days") is stored as something else with no trace.
 *  - Individually legal combinations that contradict each other are never mentioned: an update
 *    interval stored while auto-update is off, a 90-day window with detailed logging, boot-start with
 *    no active preference to restore.
 *
 * The resolver is deliberately a **describer, not a writer**: it never rewrites storage, so an inert
 * value survives until the user re-enables the setting that gives it meaning. Everything it changes
 * is emitted as an [Adjustment]; everything it notices is emitted as a [Conflict].
 *
 * Pure, total, and deterministic: arbitrary strings in, a value out — never an exception on the
 * startup path.
 */
object SettingsResolver {

    const val CURRENT_SETTINGS_VERSION = 1

    val RETENTION_DAYS_RANGE = 1..90
    const val DEFAULT_RETENTION_DAYS = 7

    val UPDATE_INTERVAL_HOURS_RANGE = 6..168
    const val DEFAULT_UPDATE_INTERVAL_HOURS = 24

    /** Above this window, detailed logging is worth warning about. */
    const val LONG_RETENTION_THRESHOLD_DAYS = 30

    const val DEFAULT_DETAILED_LOGGING = true
    const val DEFAULT_AUTO_UPDATE_FILTERS = true
    const val DEFAULT_ADAPTIVE_RULES = false
    const val DEFAULT_AUTO_START_ON_BOOT = true
    const val DEFAULT_VPN_SHOULD_REMAIN_ACTIVE = false

    /** Raw storage as read; `null` means the key is absent and the documented default applies. */
    data class Raw(
        val protectionMode: String? = null,
        val dnsProtocol: String? = null,
        val logRetentionDays: Int? = null,
        val updateIntervalHours: Int? = null,
        val detailedDnsLogging: Boolean? = null,
        val autoUpdateFilters: Boolean? = null,
        val adaptiveRules: Boolean? = null,
        val autoStartOnBoot: Boolean? = null,
        val vpnShouldRemainActive: Boolean? = null,
        val settingsVersion: Int? = null
    )

    data class Effective(
        val protectionMode: ProtectionMode,
        val dnsProtocol: DnsProtocol,
        val logRetentionDays: Int,
        val updateIntervalHours: Int,
        val detailedDnsLogging: Boolean,
        val autoUpdateFilters: Boolean,
        val adaptiveRules: Boolean,
        val autoStartOnBoot: Boolean,
        val vpnShouldRemainActive: Boolean,
        val settingsVersion: Int
    ) {
        /** Round-trips through [Raw] so idempotence can be asserted rather than assumed. */
        fun asRaw(): Raw = Raw(
            protectionMode = protectionMode.name,
            dnsProtocol = dnsProtocol.name,
            logRetentionDays = logRetentionDays,
            updateIntervalHours = updateIntervalHours,
            detailedDnsLogging = detailedDnsLogging,
            autoUpdateFilters = autoUpdateFilters,
            adaptiveRules = adaptiveRules,
            autoStartOnBoot = autoStartOnBoot,
            vpnShouldRemainActive = vpnShouldRemainActive,
            settingsVersion = settingsVersion
        )
    }

    enum class AdjustmentKind {
        /** The stored text is not a value this build understands. */
        UNKNOWN_VALUE,

        /** The stored number is outside the documented range. */
        OUT_OF_RANGE,

        /** Settings were written by a newer build than this one. */
        FUTURE_VERSION
    }

    data class Adjustment(
        val field: String,
        val kind: AdjustmentKind,
        val storedValue: String?,
        val effectiveValue: String,
        val note: String
    )

    enum class Severity { INFO, WARNING }

    data class Conflict(
        val id: String,
        val severity: Severity,
        val fields: List<String>,
        val explanation: String
    )

    data class Resolution(
        val effective: Effective,
        val adjustments: List<Adjustment>,
        val conflicts: List<Conflict>
    ) {
        /** True when nothing had to be changed and no combination needs attention. */
        val isClean: Boolean get() = adjustments.isEmpty() && conflicts.isEmpty()

        fun describeForUser(): String = when {
            isClean -> "Settings resolve cleanly."
            adjustments.isEmpty() ->
                "${conflicts.size} setting combination(s) need attention."
            conflicts.isEmpty() ->
                "${adjustments.size} stored value(s) could not be used as saved and were replaced by the documented default."
            else ->
                "${adjustments.size} stored value(s) were replaced and ${conflicts.size} setting combination(s) need attention."
        }
    }

    fun resolve(raw: Raw): Resolution {
        val adjustments = ArrayList<Adjustment>()

        val protectionMode = parseEnum(raw.protectionMode, ProtectionMode.entries, ProtectionMode.STANDARD, "protectionMode", adjustments)
        val dnsProtocol = parseEnum(raw.dnsProtocol, DnsProtocol.entries, DnsProtocol.DOH, "dnsProtocol", adjustments)

        val retention = clampInt(
            raw.logRetentionDays, RETENTION_DAYS_RANGE, DEFAULT_RETENTION_DAYS, "logRetentionDays", adjustments
        )
        val interval = clampInt(
            raw.updateIntervalHours, UPDATE_INTERVAL_HOURS_RANGE, DEFAULT_UPDATE_INTERVAL_HOURS, "updateIntervalHours", adjustments
        )

        val storedVersion = raw.settingsVersion
        if (storedVersion != null && storedVersion > CURRENT_SETTINGS_VERSION) {
            adjustments.add(
                Adjustment(
                    field = "settingsVersion",
                    kind = AdjustmentKind.FUTURE_VERSION,
                    storedValue = storedVersion.toString(),
                    effectiveValue = CURRENT_SETTINGS_VERSION.toString(),
                    note = "these settings were written by a newer build; every value is preserved and none is reset"
                )
            )
        }

        val effective = Effective(
            protectionMode = protectionMode,
            dnsProtocol = dnsProtocol,
            logRetentionDays = retention,
            updateIntervalHours = interval,
            detailedDnsLogging = raw.detailedDnsLogging ?: DEFAULT_DETAILED_LOGGING,
            autoUpdateFilters = raw.autoUpdateFilters ?: DEFAULT_AUTO_UPDATE_FILTERS,
            adaptiveRules = raw.adaptiveRules ?: DEFAULT_ADAPTIVE_RULES,
            autoStartOnBoot = raw.autoStartOnBoot ?: DEFAULT_AUTO_START_ON_BOOT,
            vpnShouldRemainActive = raw.vpnShouldRemainActive ?: DEFAULT_VPN_SHOULD_REMAIN_ACTIVE,
            settingsVersion = CURRENT_SETTINGS_VERSION
        )

        val conflicts = conflicts(effective, raw)

        return Resolution(
            effective = effective,
            adjustments = adjustments.sortedWith(compareBy({ it.field }, { it.kind.ordinal })),
            conflicts = conflicts
        )
    }

    private fun conflicts(effective: Effective, raw: Raw): List<Conflict> {
        val found = ArrayList<Conflict>()

        if (!effective.autoUpdateFilters && raw.updateIntervalHours != null) {
            found.add(
                Conflict(
                    id = "orphaned_update_interval",
                    severity = Severity.INFO,
                    fields = listOf("updateIntervalHours", "autoUpdateFilters"),
                    explanation = "the update interval (${effective.updateIntervalHours}h) has no effect while " +
                        "automatic updates are off; it is kept for when they are turned back on"
                )
            )
        }

        if (effective.detailedDnsLogging && effective.logRetentionDays >= LONG_RETENTION_THRESHOLD_DAYS) {
            found.add(
                Conflict(
                    id = "long_retention_with_detailed_logging",
                    severity = Severity.WARNING,
                    fields = listOf("logRetentionDays", "detailedDnsLogging"),
                    explanation = "detailed logging is on with a ${effective.logRetentionDays}-day window, so up to " +
                        "$LONG_RETENTION_THRESHOLD_DAYS days or more of query history is retained; consider a shorter window"
                )
            )
        }

        // Only when the user explicitly turned it on: warning about a documented default on a fresh
        // install would be noise, and noise is how real warnings get ignored.
        if (raw.autoStartOnBoot == true && !effective.vpnShouldRemainActive) {
            found.add(
                Conflict(
                    id = "boot_start_without_active_preference",
                    severity = Severity.WARNING,
                    fields = listOf("autoStartOnBoot", "vpnShouldRemainActive"),
                    explanation = "start-on-boot is on but the VPN has no active preference yet, so there is nothing " +
                        "to restore at boot until protection has been started once"
                )
            )
        }

        return found.sortedBy { it.id }
    }

    private fun <T> parseEnum(
        stored: String?,
        values: List<T>,
        default: T,
        field: String,
        adjustments: MutableList<Adjustment>
    ): T where T : Enum<T> {
        if (stored == null) return default
        val match = values.firstOrNull { it.name == stored }
        if (match != null) return match
        adjustments.add(
            Adjustment(
                field = field,
                kind = AdjustmentKind.UNKNOWN_VALUE,
                storedValue = stored,
                effectiveValue = default.name,
                note = "the saved value is not one this build understands; the documented default applies until it is set again"
            )
        )
        return default
    }

    private fun clampInt(
        stored: Int?,
        range: IntRange,
        default: Int,
        field: String,
        adjustments: MutableList<Adjustment>
    ): Int {
        if (stored == null) return default
        if (stored in range) return stored
        val effective = stored.coerceIn(range.first, range.last)
        adjustments.add(
            Adjustment(
                field = field,
                kind = AdjustmentKind.OUT_OF_RANGE,
                storedValue = stored.toString(),
                effectiveValue = effective.toString(),
                note = "the saved value is outside the accepted range ${range.first}..${range.last}; " +
                    "it is used as $effective here and is not rewritten in storage"
            )
        )
        return effective
    }
}
