package com.adshield.pro.core.dns

import java.util.Locale

/**
 * One redacted diagnostics block for the DNS engine (R4-06, Round 4).
 *
 * Support needs counters, not a browsing history. This combines the outcome ledger, the cache size
 * and the health of each upstream into text that is safe to paste into a public issue: no domains,
 * no app names, no device identifiers, no IPs beyond the resolver the user themselves chose.
 */
object DnsDiagnosticsSnapshot {

    data class UpstreamHealth(
        val label: String,
        val consecutiveFailures: Int,
        val averageLatencyMs: Double?,
        val coolingDown: Boolean,
    )

    data class Input(
        val ledger: DnsOutcomeLedger.Snapshot,
        val cacheEntries: Int,
        val cacheCapacity: Int,
        val upstreams: List<UpstreamHealth>,
    )

    fun text(input: Input): String = buildString {
        appendLine("DNS engine")
        appendLine("- ${input.ledger.summary}")
        appendLine(
            String.format(
                Locale.ROOT,
                "- cache: %d of %d entries used",
                input.cacheEntries.coerceAtLeast(0),
                input.cacheCapacity.coerceAtLeast(0),
            ),
        )
        if (input.upstreams.isEmpty()) {
            append("- upstream: no health recorded yet")
        } else {
            appendLine("- upstream:")
            input.upstreams.forEach { upstream ->
                val latency = upstream.averageLatencyMs?.let { String.format(Locale.ROOT, "%.0f ms", it) } ?: "no samples"
                appendLine(
                    String.format(
                        Locale.ROOT,
                        "  • %s: %d failure(s), %s%s",
                        upstream.label,
                        upstream.consecutiveFailures,
                        latency,
                        if (upstream.coolingDown) ", cooling down" else "",
                    ),
                )
            }
        }
    }.trimEnd()

    /** Defence in depth: the block must never gain a real domain by accident. */
    fun containsDomainLikeToken(text: String): Boolean =
        text.split(' ', '\n', ',', '(', ')', ':').any { token ->
            val cleaned = token.trim().trimEnd('.')
            cleaned.length > 6 && cleaned.count { it == '.' } >= 1 && cleaned.none { it.isWhitespace() } &&
                cleaned.split('.').all { label -> label.isNotEmpty() && label.all { it.isLetterOrDigit() || it == '-' } } &&
                cleaned.substringAfterLast('.').all { it.isLetter() }
        }
}
