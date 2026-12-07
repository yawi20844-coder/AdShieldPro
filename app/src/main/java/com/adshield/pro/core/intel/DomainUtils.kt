package com.adshield.pro.core.intel

/**
 * Public-suffix-aware domain helpers.
 *
 * A correct domain engine must not treat "evil.co.uk" and "company.co.uk" as belonging to
 * the same site, and must not treat "notgoogle.com" as a registrable name under "le.com".
 * The platform therefore needs a public suffix list. Downloading the full PSL is optional
 * and remote; the engine ships with a bundled *conservative* multi-label suffix table and
 * an explicit fallback rule, and reports which path was used so a heuristic never claims
 * more precision than it has.
 */
object DomainUtils {

    /**
     * Common multi-label public suffixes. This is deliberately a curated subset, not the
     * full ~9k-entry PSL; completeness is a data problem (updated by the future technology
     * feed), correctness for the most common ccTLD second levels is an engineering one.
     */
    private val MULTI_LABEL_SUFFIXES: Set<String> = setOf(
        // United Kingdom
        "co.uk", "org.uk", "me.uk", "ltd.uk", "plc.uk", "net.uk", "ac.uk", "gov.uk", "sch.uk",
        // Australia
        "com.au", "net.au", "org.au", "edu.au", "gov.au", "id.au", "asn.au",
        // New Zealand
        "co.nz", "net.nz", "org.nz", "govt.nz", "ac.nz", "geek.nz", "school.nz",
        // South Africa
        "co.za", "net.za", "org.za", "gov.za", "ac.za", "web.za",
        // Brazil
        "com.br", "net.br", "org.br", "gov.br", "edu.br", "art.br", "blog.br",
        // India
        "co.in", "net.in", "org.in", "firm.in", "gen.in", "ind.in", "ac.in", "gov.in",
        // Japan
        "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp", "gr.jp", "ad.jp",
        // South Korea
        "co.kr", "or.kr", "ne.kr", "re.kr", "go.kr", "ac.kr", "ms.kr",
        // China / Taiwan / Hong Kong
        "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn", "ac.cn",
        "com.tw", "net.tw", "org.tw", "gov.tw", "edu.tw",
        "com.hk", "net.hk", "org.hk", "gov.hk", "edu.hk", "idv.hk",
        // Singapore / Malaysia / Indonesia / Thailand / Vietnam / Philippines
        "com.sg", "net.sg", "org.sg", "gov.sg", "edu.sg", "per.sg",
        "com.my", "net.my", "org.my", "gov.my", "edu.my",
        "co.id", "net.id", "or.id", "web.id", "go.id", "ac.id", "sch.id",
        "co.th", "in.th", "or.th", "ac.th", "go.th", "net.th",
        "com.vn", "net.vn", "org.vn", "gov.vn", "edu.vn",
        "com.ph", "net.ph", "org.ph", "gov.ph", "edu.ph",
        // Middle East
        "co.il", "org.il", "net.il", "ac.il", "gov.il", "muni.il",
        "com.tr", "net.tr", "org.tr", "gov.tr", "edu.tr", "av.tr", "bel.tr",
        "com.sa", "net.sa", "org.sa", "gov.sa", "edu.sa", "med.sa",
        "com.eg", "net.eg", "org.eg", "gov.eg", "edu.eg",
        "com.ae", "net.ae", "org.ae", "gov.ae", "ac.ae", "sch.ae",
        // Europe
        "co.at", "or.at", "gv.at", "ac.at",
        "com.pl", "net.pl", "org.pl", "gov.pl", "edu.pl", "waw.pl", "info.pl",
        "co.hu", "org.hu", "info.hu", "com.hu", "net.hu", "edu.hu", "gov.hu",
        "com.gr", "net.gr", "org.gr", "gov.gr", "edu.gr",
        "com.pt", "org.pt", "gov.pt", "edu.pt", "net.pt",
        "com.es", "org.es", "nom.es", "gob.es", "edu.es",
        "com.ro", "org.ro", "net.ro", "gov.ro", "edu.ro",
        "com.ua", "net.ua", "org.ua", "gov.ua", "edu.ua", "in.ua", "kiev.ua",
        "com.ru", "net.ru", "org.ru", "msk.ru", "spb.ru", "gov.ru", "ac.ru",
        "co.bw", "co.ke", "co.tz", "co.ug", "co.mz", "co.zw", "co.ao", "co.mw",
        "com.ar", "net.ar", "org.ar", "gov.ar", "edu.ar",
        "com.mx", "net.mx", "org.mx", "gob.mx", "edu.mx",
        "com.co", "net.co", "org.co", "gov.co", "edu.co",
        "com.pe", "net.pe", "org.pe", "gob.pe", "edu.pe",
        "com.ve", "net.ve", "org.ve", "gob.ve", "edu.ve",
        "com.ec", "net.ec", "org.ec", "gob.ec", "edu.ec",
        "com.uy", "net.uy", "org.uy", "gub.uy", "edu.uy",
        "com.py", "net.py", "org.py", "gov.py", "edu.py",
        "com.bo", "net.bo", "org.bo", "gov.bo", "edu.bo",
        "com.do", "net.do", "org.do", "gob.do", "edu.do",
        "com.gt", "net.gt", "org.gt", "gob.gt", "edu.gt",
        "com.pk", "net.pk", "org.pk", "gov.pk", "edu.pk",
        "com.bd", "net.bd", "org.bd", "gov.bd", "edu.bd",
        "com.np", "net.np", "org.np", "gov.np", "edu.np",
        "com.lk", "net.lk", "org.lk", "gov.lk", "edu.lk",
        "com.kw", "net.kw", "org.kw", "gov.kw", "edu.kw",
        "com.qa", "net.qa", "org.qa", "gov.qa", "edu.qa",
        "com.om", "net.om", "org.om", "gov.om", "edu.om",
        "com.bh", "net.bh", "org.bh", "gov.bh", "edu.bh"
    )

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
            if (label.isEmpty() || label.length > 63) return@all false
            // Service labels ("_dmarc", "_sip._tcp") legitimately begin with an underscore
            // (RFC 8552 / 2782). They are not valid hostnames in the RFC 952 sense but they ARE
            // valid names that appear in DNS queries, and the platform must be able to reason
            // about them rather than silently declaring them invalid.
            val body = if (label.startsWith('_')) label.substring(1) else label
            if (body.isEmpty()) return@all false
            body.first().isLetterOrDigit() &&
                body.last().isLetterOrDigit() &&
                body.all { it.isLetterOrDigit() || it == '-' || it == '_' }
        }
    }

    fun isIpv4Literal(text: String): Boolean {
        val parts = text.split('.')
        if (parts.size != 4) return false
        return parts.all { p ->
            p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } &&
                (p.toIntOrNull() ?: 256) in 0..255
        }
    }

    /**
     * True for an IPv4 dotted quad or an IPv6 literal.
     *
     * An IPv6 literal consists only of hex digits, ':' and '.' (with an optional zone id). The
     * previous check accepted anything containing ':' plus an alphanumeric, so "example.com:443"
     * was classified as an IP literal and skipped every suffix-based decision.
     */
    fun isIpLiteral(text: String): Boolean {
        if (isIpv4Literal(text)) return true
        if (!text.contains(':')) return false
        // Zone id ("%eth0") is legal in a scoped address; validate the address part.
        val addr = text.substringBefore('%')
        if (addr.isEmpty() || addr.count { it == ':' } < 2) return false
        return addr.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
    }

    /**
     * Returns the registrable domain ("site") using the bundled suffix table.
     * Unknown suffixes fall back to the last two labels, which is the standard
     * conservative approximation. A one-label input returns itself.
     */
    fun registrableDomain(host: String): String {
        val h = normalize(host)
        if (h.isEmpty()) return h
        if (isIpLiteral(h)) return h
        val labels = h.split('.')
        if (labels.size <= 2) return h
        val lastTwo = labels.takeLast(2).joinToString(".")
        if (lastTwo in MULTI_LABEL_SUFFIXES && labels.size >= 3) {
            return labels.takeLast(3).joinToString(".")
        }
        return lastTwo
    }

    /**
     * True when [host] IS a public suffix and therefore has no registrable name of its own.
     *
     * "co.uk" is a namespace, not a site: treating it as the registrable domain of "evil.co.uk"
     * would make a rule for evil.co.uk indistinguishable from a rule for the whole of co.uk.
     */
    fun isPublicSuffixOnly(host: String): Boolean {
        val h = normalize(host)
        return h in MULTI_LABEL_SUFFIXES || (isSingleLabelTld(h))
    }

    private fun isSingleLabelTld(h: String): Boolean =
        h.isNotEmpty() && !h.contains('.') && h.all { it.isLetter() }

    /** The public suffix ("co.uk") for a host, per the same conservative table. */
    fun publicSuffix(host: String): String {
        val labels = normalize(host).split('.')
        if (labels.size < 2) return ""
        val lastTwo = labels.takeLast(2).joinToString(".")
        return if (lastTwo in MULTI_LABEL_SUFFIXES) lastTwo else labels.last()
    }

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
    /**
     * Suffixes from most specific down to the registrable domain, or the bare host when it has
     * no dot.
     *
     * The chain deliberately stops at the registrable domain: a rule written against a bare TLD
     * ("com") or a public suffix ("co.uk") would match every site in that namespace, so neither is
     * emitted as a rule candidate. Emitting "com" for "a.b.example.com" is the difference between
     * blocking one site and blocking the internet. For a one-label host the host itself is the only candidate -
     * previously the loop never ran and the list came back empty, which silently disabled matching
     * for names like "localhost".
     */
    fun suffixes(host: String): List<String> {
        val h = normalize(host)
        if (h.isEmpty()) return emptyList()
        if (isIpLiteral(h)) return listOf(h)
        val registrable = registrableDomain(h)
        val out = ArrayList<String>(6)
        var current = h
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
