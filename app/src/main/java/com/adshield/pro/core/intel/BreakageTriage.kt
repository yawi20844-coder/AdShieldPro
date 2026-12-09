package com.adshield.pro.core.intel

import java.util.Locale
import kotlin.math.max

/**
 * Turns observed resolution failures into ranked, conservative allowlist suggestions
 * (R20-05, EV-018).
 *
 * When a user reports "app X won't load", the raw material is already on the device: failed
 * lookups with their hosts and (when Android provides it) the requesting app. This groups those
 * failures by registrable domain, ranks them, and explains why - so the user can allowlist the
 * smallest domain that fixes the breakage instead of switching protection off entirely.
 *
 * It never writes a rule. Suggestions are advisory, and the recommended domain is the *narrowest*
 * one that explains the failures.
 */
object BreakageTriage {

    data class Failure(
        val host: String,
        val appLabel: String,
        val rcode: Int,
        val epochMs: Long,
    )

    data class Suggestion(
        val allowDomain: String,
        val observedHosts: List<String>,
        val apps: List<String>,
        val failures: Int,
        val confidence: String,
        val score: Int,
        val rationale: String,
    )

    /** RCODEs that can indicate the filter (or upstream) refusing a name the app needs. */
    private val RELEVANT_RCODES = mapOf(2 to 3, 3 to 1, 5 to 2) // SERVFAIL, NXDOMAIN, REFUSED

    /** Multi-label public suffixes common enough to matter for this user base. */
    private val MULTI_LABEL_SUFFIXES = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk",
        "com.ph", "net.ph", "org.ph", "gov.ph",
        "com.au", "net.au", "org.au",
        "co.jp", "co.kr", "co.in", "com.sg", "com.my", "com.hk", "com.tw",
        "com.br", "com.mx", "com.ar", "com.tr", "com.cn", "com.vn", "co.id", "co.th",
    )

    private class Group {
        val hosts: MutableSet<String> = LinkedHashSet()
        val apps: MutableSet<String> = LinkedHashSet()
        val rcodes: MutableSet<Int> = LinkedHashSet()
        var weight: Int = 0
        var failures: Int = 0
        var newest: Long = 0L
    }

    fun analyse(failures: List<Failure>, nowMs: Long, windowMs: Long = 24L * 60 * 60 * 1000): List<Suggestion> {
        val inWindow = failures.filter {
            it.host.isNotBlank() && nowMs - it.epochMs in 0..windowMs && it.rcode in RELEVANT_RCODES
        }
        if (inWindow.isEmpty()) return emptyList()

        val groups = LinkedHashMap<String, Group>()
        for (failure in inWindow) {
            val host = failure.host.trim().trimEnd('.').lowercase(Locale.ROOT)
            if (!looksLikeHost(host)) continue
            val key = registrableDomain(host)
            val group = groups.getOrPut(key) { Group() }
            group.hosts += host
            group.apps += failure.appLabel.ifBlank { "Unknown app" }
            group.weight += RELEVANT_RCODES.getValue(failure.rcode)
            group.failures += 1
            group.newest = max(group.newest, failure.epochMs)
            group.rcodes += failure.rcode
        }

        val suggestions = groups.map { (domain, group) ->
            val ageMs = (nowMs - group.newest).coerceAtLeast(0)
            val recency = when {
                ageMs <= 15 * 60 * 1000 -> 4
                ageMs <= 60 * 60 * 1000 -> 2
                else -> 0
            }
            val appBonus = (group.apps.size - 1) * 4
            val score = group.weight * 2 + group.failures + appBonus + recency
            val confidence = when {
                group.failures >= 3 && group.apps.size >= 2 -> "high"
                group.failures >= 2 -> "medium"
                else -> "low"
            }
            val recommended = domain
            val reason = buildString {
                append("${group.failures} failed lookup(s) for ${group.hosts.size} host(s)")
                append(if (group.apps.size == 1) " in ${group.apps.first()}" else " across ${group.apps.size} apps")
                append("; response ")
                append(group.rcodes.sorted().joinToString("/") { rcodeName(it) })
                if (ageMs <= 15 * 60 * 1000) append("; still happening")
            }
            Suggestion(
                allowDomain = recommended,
                observedHosts = group.hosts.sorted(),
                apps = group.apps.sorted(),
                failures = group.failures,
                confidence = confidence,
                score = score,
                rationale = reason,
            )
        }

        return suggestions.sortedWith(
            compareByDescending<Suggestion> { it.score }.thenBy { it.allowDomain },
        )
    }

    fun rcodeName(rcode: Int): String = when (rcode) {
        0 -> "NOERROR"
        2 -> "SERVFAIL"
        3 -> "NXDOMAIN"
        5 -> "REFUSED"
        else -> "RCODE$rcode"
    }

    /**
     * Registrable domain using a small multi-label suffix table plus the standard last-two-labels
     * rule. Deliberately simple: the Public Suffix List is huge, and this only needs to avoid
     * recommending `co.uk` for `shop.co.uk`.
     */
    fun registrableDomain(host: String): String {
        val labels = host.trim().trimEnd('.').lowercase(Locale.ROOT).split('.').filter { it.isNotEmpty() }
        if (labels.size <= 2) return labels.joinToString(".")
        val lastTwo = "${labels[labels.size - 2]}.${labels.last()}"
        val take = if (lastTwo in MULTI_LABEL_SUFFIXES) 3 else 2
        return labels.takeLast(take).joinToString(".")
    }

    private fun looksLikeHost(host: String): Boolean {
        if (host.length < 4 || host.length > 253 || !host.contains('.')) return false
        if (host.contains(' ') || host.contains('/') || host.contains(':')) return false
        return host.split('.').all { it.isNotEmpty() && it.length <= 63 }
    }
}
