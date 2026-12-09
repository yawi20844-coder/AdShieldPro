package com.adshield.pro.core.intel

import java.net.IDN

/**
 * Public Suffix List algorithm (including the PRIVATE section) for registrable-domain and
 * same-site decisions. The bundled snapshot is generated from the official publicsuffix/list
 * repository; unknown/future suffixes retain the standard '*' fallback rather than guessing.
 */
internal object PublicSuffixList {
    private data class Match(val suffix: String, val labels: Int, val exception: Boolean)

    private val normalRules: Set<String>
    private val wildcardRules: Set<String>
    private val exceptionRules: Set<String>

    init {
        val normal = HashSet<String>(8192)
        val wildcards = HashSet<String>(512)
        val exceptions = HashSet<String>(16)
        for (rawRule in PublicSuffixData.rules) {
            val rule = rawRule.trim()
            when {
                rule.isEmpty() || rule.startsWith("//") -> Unit
                rule.startsWith("!") -> exceptions += toAscii(rule.substring(1))
                rule.startsWith("*.") -> wildcards += toAscii(rule.substring(2))
                else -> normal += toAscii(rule)
            }
        }
        normalRules = normal
        wildcardRules = wildcards
        exceptionRules = exceptions
    }

    fun publicSuffix(host: String): String {
        val normalized = toAscii(host)
        if (normalized.isEmpty() || DomainUtils.isIpLiteral(normalized)) return ""
        val labels = normalized.split('.')
        if (labels.any { it.isEmpty() }) return ""

        var best: Match? = null
        for (index in labels.indices) {
            val candidate = labels.subList(index, labels.size).joinToString(".")
            val labelCount = labels.size - index
            val exception = candidate in exceptionRules
            val normal = candidate in normalRules
            val wildcard = labelCount >= 2 &&
                labels.subList(index + 1, labels.size).joinToString(".") in wildcardRules
            if (!exception && !normal && !wildcard) continue
            val current = best
            if (current == null || labelCount > current.labels ||
                (labelCount == current.labels && exception && !current.exception)
            ) {
                best = Match(candidate, labelCount, exception)
            }
        }

        // The implicit '*' rule makes the final label a suffix when no listed rule matches.
        val prevailing = best
        return when {
            prevailing == null -> labels.last()
            prevailing.exception -> prevailing.suffix.substringAfter('.', "")
            else -> prevailing.suffix
        }
    }

    fun registrableDomain(host: String): String {
        val normalized = toAscii(host)
        if (normalized.isEmpty() || DomainUtils.isIpLiteral(normalized)) return normalized
        val labels = normalized.split('.')
        if (labels.any { it.isEmpty() }) return normalized
        val suffix = publicSuffix(normalized)
        val suffixLabels = suffix.count { it == '.' } + 1
        val registrableLabels = suffixLabels + 1
        if (suffix.isEmpty() || registrableLabels > labels.size) return normalized
        return labels.takeLast(registrableLabels).joinToString(".")
    }

    private fun toAscii(host: String): String = runCatching {
        IDN.toASCII(host.trim().trimEnd('.')).lowercase()
    }.getOrDefault(host.trim().trimEnd('.').lowercase())
}
