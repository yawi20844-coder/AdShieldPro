package com.adshield.pro.domain.model

import kotlinx.serialization.Serializable

data class DnsActivityRecord(
    val id: Long = 0L,
    val timestampEpochMs: Long,
    val domain: String,
    val queryType: String,
    val isBlocked: Boolean,
    val category: RuleCategory?,
    val matchedRule: String?,
    val sourceList: String,
    val latencyMs: Int,
    val protocolUsed: String
)

data class DomainBlockCount(
    val domain: String,
    val category: String?,
    val count: Long
)

data class SourceEffectiveness(
    val sourceList: String,
    val blockedCount: Long
)

data class TimeBucketStat(
    val label: String,
    val startEpochMs: Long,
    val totalQueries: Long,
    val blockedQueries: Long,
    val allowedQueries: Long
)

data class AppExclusionInfo(
    val packageName: String,
    val appName: String,
    val isSystemApp: Boolean,
    val isExcludedFromVpn: Boolean,
    val usesFirstPartyMultiplexedAds: Boolean,
    val compatibilityNote: String?
)

/** Live per-application DNS counters; held in memory and reset when statistics are cleared. */
data class AppDnsActivity(
    val packageName: String?,
    val appName: String,
    val totalQueries: Long,
    val blockedQueries: Long
)

/**
 * EV-009 update-drift state for one app (serialized into preferences, the same pattern
 * as CleanHistoryRecord). `hosts` = endpoints seen from `appVersion`; when the version
 * changes, the old pair slides into `previous*` and a watch starts for the new version.
 */
@Serializable
data class UpdateDriftRecord(
    val packageName: String,
    val appName: String,
    val appVersion: Long,
    val hosts: List<String> = emptyList(),
    val previousVersion: Long? = null,
    val previousHosts: List<String> = emptyList(),
    val watchStartedAtMs: Long? = null,
    val updatedAtMs: Long = 0L
)

/** What a completed drift watch found — honest text, ready for a notification or panel. */
@Serializable
data class UpdateDriftNotice(
    val packageName: String,
    val appName: String,
    val summary: String,
    val newDomains: List<String> = emptyList(),
    val detectedAtMs: Long = 0L
)
