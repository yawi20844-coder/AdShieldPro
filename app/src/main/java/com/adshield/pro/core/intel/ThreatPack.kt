package com.adshield.pro.core.intel

/**
 * EV-011 — Philippine threat pack (structure + brand watchlist + loader).
 *
 * Two honest parts ship now:
 *  1. A generic, boundary-safe pack loader: a pack is a dated set of registrable
 *     ad/tracker domains, tagged with its source for evidence transparency. Matching is
 *     label-boundary only ("evilgcash.com" is never "gcash.com").
 *  2. The PH brand watchlist — derived from the repository's existing, already-curated
 *     [UrlInspector.SENSITIVE_BRANDS] PH subset. Lookalikes of these brands are the
 *     dominant local phishing shape.
 *
 * The ad-network DOMAIN entries deliberately start empty and ship through EV-007 signed
 * deltas: fabricating domain entries here would risk overblocking real businesses, and
 * the curation must come from a reviewed source with a licence. The as-of stamp makes
 * staleness visible instead of silent.
 */
data class ThreatPack(
    val id: String,
    val asOfMs: Long,
    val domains: Set<String>,
    val watchedBrands: Set<String>
) {
    /** True when the host's registrable domain is in the pack (label-boundary match). */
    fun containsHost(host: String): Boolean {
        val h = host.trim().trimEnd('.').lowercase()
        if (h.isBlank()) return false
        return domains.any { d -> h == d || h.endsWith(".$d") }
    }
}

object ThreatPackLoader {
    /**
     * Pack file format (text):
     *   # comment
     *   PACK:<id>
     *   ASOF:<epochMs>
     *   D:<registrable domain>
     *   B:<brand token>
     */
    fun parse(text: String): ThreatPack? {
        var id: String? = null
        var asOfMs = -1L
        val domains = sortedSetOf<String>()
        val brands = sortedSetOf<String>()
        for (raw in text.split('\n')) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            when {
                line.startsWith("PACK:") -> id = line.removePrefix("PACK:").trim().takeIf { it.isNotBlank() }
                line.startsWith("ASOF:") -> {
                    asOfMs = line.removePrefix("ASOF:").toLongOrNull() ?: return null
                    if (asOfMs < 0) return null
                }
                line.startsWith("D:") -> {
                    val d = line.removePrefix("D:").trim().trimEnd('.').lowercase()
                    if (d.isBlank() || d.contains(' ')) return null
                    domains.add(d)
                }
                line.startsWith("B:") -> {
                    val b = line.removePrefix("B:").trim().lowercase()
                    if (b.isBlank()) return null
                    brands.add(b)
                }
                else -> return null
            }
        }
        val packId = id ?: return null
        if (asOfMs < 0) return null
        return ThreatPack(packId, asOfMs, domains, brands)
    }
}

object PhilippineThreatPack {
    /**
     * The PH brand watchlist: the Philippine subset of UrlInspector.SENSITIVE_BRANDS,
     * kept as the authoritative source so the two never drift apart.
     */
    val WATCHED_BRANDS: Set<String> = UrlInspector.SENSITIVE_BRANDS.filter {
        it in setOf(
            "bpi", "bdo", "metrobank", "landbank", "gcash", "paymaya", "maya",
            "unionbank", "securitybank", "chinabank", "rcbc"
        )
    }.toSet()

    /** The live pack object. Domains ship via EV-007 deltas; brands are curated above. */
    val PACK: ThreatPack = ThreatPack(
        id = "ph-v1",
        asOfMs = 0L,
        domains = emptySet(),
        watchedBrands = WATCHED_BRANDS
    )

    /**
     * The golden rule, testable: a lookalike of a watched brand is a lead, the brand's
     * own real domain is never one. Uses the same skeleton/typosquat machinery as the
     * URL engine so the pack and the inspector cannot disagree.
     */
    fun lookalikeLead(host: String): Boolean {
        val h = host.trim().trimEnd('.').lowercase()
        if (h.isBlank()) return false
        val reg = DomainUtils.registrableDomain(h)
        if (reg in WATCHED_BRANDS) return false // the brand itself is never a lead
        return TyposquatEngine.analyze(h).any { it.brand.name in WATCHED_BRANDS }
    }
}
