package com.adshield.pro.core.intel

import java.net.InetAddress

/**
 * Public-suffix-aware domain helpers.
 *
 * A correct domain engine must not treat "evil.co.uk" and "company.co.uk" as belonging to
 * the same site, and must not treat "notgoogle.com" as a registrable name under "le.com".
 * The engine ships a generated snapshot of the official Public Suffix List, including PRIVATE
 * rules, so hosted domains such as github.io are not incorrectly grouped as one site. Unknown
 * future suffixes follow the PSL's implicit '*' fallback.
 */
object DomainUtils {

    /** TLDs that behave like a single-registrant namespace (often abused). */
    val HIGH_ABUSE_TLDS: Set<String> = setOf(
        "tk", "ml", "ga", "cf", "gq", "top", "xyz", "cc", "buzz", "click",
        "work", "rest", "cam", "surf", "bar", "cyou", "sbs", "monster", "quest"
    )

    fun normalize(domain: String): String =
        domain.trim().trim('.').lowercase()

    fun isValidHostname(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        val labels = host.split('.')
        if (labels.size < 2) return false
        return labels.all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                label.first().isAsciiLetterOrDigit() &&
                label.last().isAsciiLetterOrDigit() &&
                label.all { it.isAsciiLetterOrDigit() || it == '-' }
        }
    }

    private fun Char.isAsciiLetterOrDigit(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

    fun isIpv4Literal(text: String): Boolean {
        val parts = text.split('.')
        if (parts.size != 4) return false
        return parts.all { p ->
            p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } &&
                (p.length == 1 || p.first() != '0') &&
                (p.toIntOrNull() ?: 256) in 0..255
        }
    }

    /**
     * Strict IP-literal recognition for resolver endpoints.
     *
     * A character whitelist alone is not validation: it accepts impossible IPv6 such as `1:2:3`
     * and `::::`. The platform parser is used only after the input is constrained to numeric IPv6
     * syntax, so it can never devolve into a hostname/DNS lookup.
     */
    fun isIpLiteral(text: String): Boolean {
        if (isIpv4Literal(text)) return true
        if (!text.contains(':')) return false
        val percent = text.indexOf('%')
        if (percent >= 0) {
            // A scope is meaningful only on an IPv6 literal and must be non-empty.
            if (percent == 0 || percent != text.lastIndexOf('%') || percent == text.lastIndex) return false
            if (text.substring(percent + 1).any { it.isWhitespace() || it == '%' }) return false
        }
        val addr = text.substringBefore('%')
        if (addr.isEmpty() || addr.length > 45 || addr.count { it == ':' } < 2) return false
        if (addr.any { it !in "0123456789abcdefABCDEF:." }) return false
        return runCatching { InetAddress.getByName(addr) }.isSuccess
    }

    /** DNS owner names may contain service-label underscores; public hostnames may not. */
    fun isValidDnsName(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        val labels = host.split('.')
        if (labels.size < 2) return false
        return labels.all { label ->
            if (label.isEmpty() || label.length > 63) return@all false
            val body = if (label.startsWith('_')) label.substring(1) else label
            body.isNotEmpty() && body.first().isAsciiLetterOrDigit() &&
                body.last().isAsciiLetterOrDigit() &&
                body.all { it.isAsciiLetterOrDigit() || it == '-' || it == '_' }
        }
    }

    /** True when [host] is itself a public suffix and has no registrable name. */
    fun isPublicSuffixOnly(host: String): Boolean {
        val h = normalize(host)
        if (h.isEmpty()) return false
        val suffix = publicSuffix(h)
        return suffix.isNotEmpty() && h == suffix
    }

    /** Returns the registrable domain ("site") using the bundled full Public Suffix List. */
    fun registrableDomain(host: String): String = PublicSuffixList.registrableDomain(host)

    /** The prevailing public suffix ("co.uk", or a PRIVATE rule such as "github.io"). */
    fun publicSuffix(host: String): String = PublicSuffixList.publicSuffix(host)

    fun subdomainLabels(host: String): List<String> {
        val h = normalize(host)
        val registrable = registrableDomain(h)
        if (h == registrable) return emptyList()
        val suffix = ".$registrable"
        return if (h.endsWith(suffix)) {
            h.removeSuffix(suffix).split('.').filter { it.isNotEmpty() }
        } else emptyList()
    }

    /**
     * Ordered suffixes from most specific to registrable domain — the lookup order used
     * by the block/allow rule engine.
     */
    fun suffixes(host: String): List<String> {
        val h = normalize(host)
        val out = ArrayList<String>(6)
        var current = h
        val registrable = registrableDomain(h)
        while (current.length >= registrable.length && current.contains('.')) {
            out.add(current)
            if (current == registrable) break
            current = current.substringAfter('.')
        }
        if (out.isEmpty()) out.add(h)
        return out
    }

    fun parentOf(host: String): String? {
        val h = normalize(host)
        if (!h.contains('.')) return null
        return h.substringAfter('.')
    }

    /** Shingles used for similarity comparison (label bigrams of the registrable name). */
    fun labelShingles(host: String): Set<String> {
        val reg = registrableDomain(host)
        val name = reg.substringBefore('.')
        val cleaned = name.filter { it.isLetterOrDigit() }
        if (cleaned.length < 2) return if (cleaned.isEmpty()) emptySet() else setOf(cleaned)
        val set = HashSet<String>()
        for (i in 0 until cleaned.length - 1) set.add(cleaned.substring(i, i + 2))
        return set
    }
}
