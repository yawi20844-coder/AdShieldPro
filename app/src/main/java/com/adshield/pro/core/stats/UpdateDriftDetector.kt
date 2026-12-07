package com.adshield.pro.core.stats

import com.adshield.pro.core.intel.DomainUtils

/**
 * EV-009 — App-update tracker drift detection (comparison core).
 *
 * An app update can silently add new tracker endpoints. After PACKAGE_REPLACED the
 * service layer snapshots the app's trailing domain set as a baseline; every domain the
 * app contacts that is NOT in the baseline is a **drift lead** — evidence only, never
 * policy (leads can feed EV-006 proposals with consent, or an opt-in notification).
 *
 * Two anti-noise rules, both mandatory for the signal to be usable:
 *  - an empty baseline produces no leads (the first observation window is not drift);
 *  - a new host whose REGISTRABLE domain already appears in the baseline is churn on a
 *    known parent (CDN subdomain rotation), not drift.
 */
data class DriftResult(
    val newDomains: Set<String>,
    val suppressedSharedParent: Set<String>
) {
    val hasDrift: Boolean get() = newDomains.isNotEmpty()
}

object UpdateDriftDetector {

    fun detect(baseline: Set<String>, observed: Set<String>): DriftResult {
        val base = baseline.map { normalize(it) }.filter { it.isNotBlank() }.toSet()
        val obs = observed.map { normalize(it) }.filter { it.isNotBlank() }.toSet()
        if (base.isEmpty()) return DriftResult(emptySet(), emptySet())
        val baseParents = base.map { registrable(it) }.toSet()
        val fresh = obs - base
        val leads = sortedSetOf<String>()
        val suppressed = sortedSetOf<String>()
        for (host in fresh) {
            if (registrable(host) in baseParents) suppressed.add(host) else leads.add(host)
        }
        return DriftResult(leads, suppressed)
    }

    /** One-line, honest lead summary for the notification / evidence record. */
    fun describe(appName: String, result: DriftResult): String =
        if (!result.hasDrift) "$appName: no new endpoints since the last version"
        else "$appName now contacts ${result.newDomains.size} endpoint(s) it did not before: " +
            result.newDomains.take(3).joinToString(", ") +
            if (result.newDomains.size > 3) ", …" else ""

    private fun normalize(host: String) = host.trim().trimEnd('.').lowercase()

    private fun registrable(host: String): String = DomainUtils.registrableDomain(host)
}
