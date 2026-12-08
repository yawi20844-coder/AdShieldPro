package com.adshield.pro.core.stats

import com.adshield.pro.core.intel.AetherPlaybook
import com.adshield.pro.core.intel.DomainUtils

/**
 * EV-008 — Per-app privacy dashboard (aggregation core).
 *
 * Turns the raw query→uid attribution the VPN already records into the story users
 * actually want: which app talked to which ad/tracker endpoints, when, and what the
 * vendor breakdown looks like. Everything is local; [summarize] prunes to the retention
 * window on every call, so old traffic ages out by construction (default 7 days).
 *
 * The export path (a shareable card) is UI-side; this module deliberately produces no
 * strings that leak uid↔domain pairs beyond what the caller already holds.
 */
data class AppTrafficRecord(
    val uid: Int,
    val appName: String,
    val host: String,
    val blocked: Boolean,
    val atMs: Long
)

data class DomainFacts(
    val host: String,
    val hits: Int,
    val blockedHits: Int,
    val firstSeenMs: Long,
    val lastSeenMs: Long
)

data class AppSummary(
    val uid: Int,
    val appName: String,
    val totalQueries: Int,
    val blockedQueries: Int,
    val domains: List<DomainFacts>,
    val vendorBreakdown: Map<String, Int>
)

object AppPrivacySummary {
    const val DEFAULT_RETENTION_MS = 7L * 24 * 60 * 60 * 1000

    fun summarize(
        records: List<AppTrafficRecord>,
        nowMs: Long,
        retentionMs: Long = DEFAULT_RETENTION_MS
    ): List<AppSummary> {
        val cutoff = nowMs - retentionMs
        val fresh = records.filter { it.atMs in cutoff..nowMs }
        return fresh.groupBy { it.uid to it.appName }.map { (key, rows) ->
            val (uid, appName) = key
            val byDomain = rows.groupBy { normalize(it.host) }
                .map { (host, hits) ->
                    DomainFacts(
                        host = host,
                        hits = hits.size,
                        blockedHits = hits.count { it.blocked },
                        firstSeenMs = hits.minOf { it.atMs },
                        lastSeenMs = hits.maxOf { it.atMs }
                    )
                }
                .sortedWith(compareByDescending<DomainFacts> { it.hits }.thenBy { it.host })
            val vendors = HashMap<String, Int>()
            for (row in rows) {
                val rule = AetherPlaybook.classify(normalize(row.host))
                val vendor = rule?.vendor ?: "Unclassified"
                vendors[vendor] = (vendors[vendor] ?: 0) + 1
            }
            AppSummary(
                uid = uid,
                appName = appName,
                totalQueries = rows.size,
                blockedQueries = rows.count { it.blocked },
                domains = byDomain,
                vendorBreakdown = vendors.entries.sortedByDescending { it.value }
                    .associate { it.key to it.value }
            )
        }.sortedWith(compareByDescending<AppSummary> { it.totalQueries }.thenBy { it.appName })
    }

    /** Registrable label of a host ("a.b.cdn.example" → "example") for compact grouping. */
    fun registrableOf(host: String): String = DomainUtils.registrableDomain(normalize(host))

    private fun normalize(host: String) = host.trim().trimEnd('.').lowercase()
}
