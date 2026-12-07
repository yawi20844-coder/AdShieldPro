package com.adshield.pro.core.intel

import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource

/**
 * Structural URL analysis without any network access.
 *
 * This is the layer that catches credential-harvesting patterns the blocklist cannot know
 * yet: brand names in subdomains, punycode decoys, userinfo tricks, double extensions,
 * open-redirect parameters, embedded IP hosts, and suspicious TLD + brand combinations.
 * Everything here is explainable: each signal produces an EvidenceRecord with the exact
 * observed detail, never an opaque score.
 */
object UrlInspector {

    data class ParsedUrl(
        val raw: String,
        val isHttps: Boolean,
        val host: String,
        val hostIsIp: Boolean,
        val userInfo: String?,
        val port: Int?,
        val path: String,
        val queryParams: List<Pair<String, String>>,
        val fragment: String?,
        val punycodeLabels: List<String>,
        /** True when the value could not be parsed as an absolute URL. */
        val malformed: Boolean
    )

    fun parse(raw: String): ParsedUrl {
        val trimmed = raw.trim()
        val schemeSplit = trimmed.indexOf("://")
        val hasScheme = schemeSplit in 1..12
        val scheme = if (hasScheme) trimmed.substring(0, schemeSplit).lowercase() else "http"
        val rest0 = if (hasScheme) trimmed.substring(schemeSplit + 3) else trimmed

        val hashIdx = rest0.indexOf('#')
        val withoutFragment = if (hashIdx >= 0) rest0.substring(0, hashIdx) else rest0
        val fragment = if (hashIdx >= 0) rest0.substring(hashIdx + 1) else null

        val queryIdx = withoutFragment.indexOf('?')
        val authorityAndPath = if (queryIdx >= 0) withoutFragment.substring(0, queryIdx) else withoutFragment
        val query = if (queryIdx >= 0) withoutFragment.substring(queryIdx + 1) else ""

        val slashIdx = authorityAndPath.indexOf('/')
        val authority = if (slashIdx >= 0) authorityAndPath.substring(0, slashIdx) else authorityAndPath
        val path = if (slashIdx >= 0) authorityAndPath.substring(slashIdx) else "/"

        var userInfo: String? = null
        var hostPort = authority
        val atIdx = authority.lastIndexOf('@')
        if (atIdx >= 0) {
            userInfo = authority.substring(0, atIdx)
            hostPort = authority.substring(atIdx + 1)
        }

        var port: Int? = null
        var host = hostPort
        // Bracketed IPv6 literal: [::1]:8080
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close > 0) {
                host = hostPort.substring(1, close)
                val after = hostPort.substring(close + 1)
                if (after.startsWith(":")) port = after.drop(1).toIntOrNull()
            }
        } else {
            val colon = hostPort.lastIndexOf(':')
            if (colon > 0 && hostPort.substring(colon + 1).all { it.isDigit() }) {
                host = hostPort.substring(0, colon)
                port = hostPort.substring(colon + 1).toIntOrNull()
            }
        }

        val normalizedHost = DomainUtils.normalize(host)
        val hostIsIp = DomainUtils.isIpLiteral(normalizedHost)
        val punycode = if (normalizedHost.contains("xn--")) {
            normalizedHost.split('.').filter { it.startsWith("xn--") }
        } else emptyList()

        val params = if (query.isEmpty()) emptyList() else query.split('&')
            .filter { it.isNotEmpty() }
            .map {
                val eq = it.indexOf('=')
                if (eq >= 0) decodeLite(it.substring(0, eq)) to decodeLite(it.substring(eq + 1))
                else decodeLite(it) to ""
            }

        val malformed = normalizedHost.isEmpty() || (!hostIsIp && !DomainUtils.isValidHostname(normalizedHost))

        return ParsedUrl(
            raw = trimmed,
            isHttps = scheme == "https",
            host = normalizedHost,
            hostIsIp = hostIsIp,
            userInfo = userInfo,
            port = port,
            path = path,
            queryParams = params,
            fragment = fragment,
            punycodeLabels = punycode,
            malformed = malformed
        )
    }

    private fun decodeLite(input: String): String = runCatching {
        java.net.URLDecoder.decode(input, "UTF-8")
    }.getOrDefault(input)

    /** Brand tokens whose appearance in a *subdomain* (not own-site) is a strong lure signal. */
    val SENSITIVE_BRANDS: List<String> = listOf(
        "paypal", "apple", "icloud", "microsoft", "office365", "outlook", "google",
        "gmail", "facebook", "instagram", "whatsapp", "netflix", "amazon", "binance",
        "coinbase", "metamask", "trustwallet", "kraken", "kucoin", "okx", "bybit",
        "hsbc", "chase", "wellsfargo", "citibank", "bankofamerica", "santander",
        "barclays", "lloyds", "dbs", "bpi", "bdo", "metrobank", "landbank", "gcash",
        "paymaya", "maya", "unionbank", "securitybank", "chinabank", "rcbc",
        "payoneer", "wise", "revolut", "skrill", "westernunion", "moneygram",
        "steam", "roblox", "discord", "tiktok", "telegram", "linkedin", "yahoo",
        "protonmail", "dropbox", "docusign", "adobe", "dhl", "fedex", "ups", "usps"
    )

    /** Generic credential / payment lure words used in paths, subdomains and queries. */
    val LURE_TOKENS: List<String> = listOf(
        "login", "signin", "sign-in", "logon", "verify", "verification", "validate",
        "account", "update", "secure", "security", "auth", "authenticate", "unlock",
        "confirm", "password", "passwd", "credential", "wallet", "recover", "recovery",
        "kyc", "billing", "invoice", "payment", "refund", "support", "helpdesk",
        "unusual-activity", "suspended", "locked", "appeal", "claim", "giveaway",
        "airdrop", "bonus", "reward", "promo", "prize", "winner", "lottery"
    )

    /** Parameters commonly used for open redirects, which phishing kits abuse. */
    val REDIRECT_PARAMS: Set<String> = setOf(
        "url", "u", "redirect", "redirect_uri", "redirect_url", "return", "returnurl",
        "return_url", "next", "target", "dest", "destination", "continue", "goto",
        "out", "link", "to", "r", "redir", "checkout_url", "success_url", "callback"
    )

    /** Extensions commonly used as the visible decoy in a double-extension trap. */
    val BENIGN_EXTENSIONS: Set<String> = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv",
        "jpg", "jpeg", "png", "gif", "bmp", "svg", "webp",
        "html", "htm", "xml", "json", "zip", "rar", "7z", "mp3", "mp4"
    )

    /** File extensions that should never be fetched from a DNS/URL reputation standpoint. */
    val EXECUTABLE_EXTENSIONS: Set<String> = setOf(
        "apk", "exe", "msi", "bat", "cmd", "scr", "pif", "vbs", "js", "jse", "wsf",
        "hta", "jar", "dll", "ps1", "sh", "py", "deb", "dmg", "iso", "lnk", "reg"
    )

    /**
     * Runs all structural checks and returns supporting evidence records. The caller
     * combines them with domain/threat-intel evidence via [com.adshield.pro.core.evidence.EvidenceMath].
     */
    fun structuralEvidence(parsed: ParsedUrl, nowMs: Long): List<EvidenceRecord> {
        // A script/data scheme is not a malformed URL - it is a well-formed value that executes
        // content instead of navigating. Reporting it as "malformed" (which the old early return
        // did, because the pseudo-host never validates) both understated the hazard (0.2 neutral
        // vs 0.6 supporting) and hid the one detail the user needs: that this is not a link at
        // all. Checked before the malformed branch so the specific finding wins.
        val rawScheme = parsed.raw.substringBefore(':', missingDelimiterValue = "").trim().lowercase()
        if (rawScheme == "javascript" || rawScheme == "data" || rawScheme == "vbscript") {
            return listOf(
                EvidenceRecord(
                    kind = EvidenceKind.OBSERVED,
                    source = EvidenceSource.URL_STRUCTURE_HEURISTIC,
                    summary = "Script/data scheme",
                    detail = "The value uses the '$rawScheme:' scheme, which executes content in the " +
                        "page's origin rather than navigating. It is not a web address and must not " +
                        "be followed.",
                    polarity = EvidencePolarity.SUPPORTS,
                    weight = 0.6,
                    observedAtMs = nowMs,
                    subject = parsed.raw.take(200)
                )
            )
        }
        if (parsed.malformed) {
            return listOf(
                EvidenceRecord(
                    kind = EvidenceKind.OBSERVED,
                    source = EvidenceSource.URL_STRUCTURE_HEURISTIC,
                    summary = "Malformed URL",
                    detail = "The value could not be parsed as a valid absolute URL or hostname.",
                    polarity = EvidencePolarity.NEUTRAL,
                    weight = 0.2,
                    observedAtMs = nowMs,
                    subject = parsed.raw.take(200)
                )
            )
        }

        val out = ArrayList<EvidenceRecord>()
        val reg = DomainUtils.registrableDomain(parsed.host)
        val regName = reg.substringBefore('.')
        val subdomains = DomainUtils.subdomainLabels(parsed.host).joinToString(".")
        val pathLower = parsed.path.lowercase()

        fun add(summary: String, detail: String, weight: Double, kind: EvidenceKind = EvidenceKind.OBSERVED) {
            out.add(
                EvidenceRecord(
                    kind = kind,
                    source = EvidenceSource.URL_STRUCTURE_HEURISTIC,
                    summary = summary,
                    detail = detail,
                    polarity = EvidencePolarity.SUPPORTS,
                    weight = weight,
                    observedAtMs = nowMs,
                    subject = parsed.host
                )
            )
        }

        if (parsed.userInfo != null) {
            add(
                "Credentials-in-URL trick",
                "The URL carries user info before '@'. Browsers hide it, so 'https://brand.com@evil.tld/' reads as the brand but loads evil.tld.",
                0.75
            )
        }

        if (parsed.punycodeLabels.isNotEmpty()) {
            add(
                "Punycode (IDN homograph) host",
                "Internationalized labels present: ${parsed.punycodeLabels.joinToString()}. These can render as near-identical Latin characters.",
                0.6
            )
        }

        if (parsed.hostIsIp) {
            add("Raw IP address host", "Serving pages directly from an IP address is common in phishing kits and avoids domain takedowns.", 0.45)
        }

        // Brand in subdomain but not the registrable owner of the domain.
        val brandSub = SENSITIVE_BRANDS.firstOrNull { brand ->
            subdomains.split('.').any { it == brand || it.replace("-", "") == brand }
        }
        if (brandSub != null && subdomains.isNotBlank()) {
            add(
                "Brand name used as subdomain",
                "'$brandSub' appears in the subdomain/path of '$parsed.host', but the registrable domain is '$reg'.",
                0.7
            )
        }
        // The brand can also hide inside the registrable label itself ("thebpi.com" for
        // "bpi"). That case has nothing to do with subdomains and must not be silenced by
        // the blank-subdomain guard above: with an empty subdomain list the guard used to
        // swallow the finding even though the endWith match had fired.
        val brandInReg = SENSITIVE_BRANDS.firstOrNull { brand ->
            val flatReg = regName.replace("-", "")
            flatReg.endsWith(brand) && flatReg != brand
        }
        if (brandInReg != null) {
            add(
                "Brand name embedded in the registrable domain",
                "'$brandInReg' appears inside the registrable label '$regName' of '$parsed.host', which is not the brand's own domain.",
                0.7
            )
        }

        val lureHits = LURE_TOKENS.filter { token ->
            subdomains.contains(token) || pathLower.contains(token) ||
                parsed.queryParams.any { (k, v) ->
                    k.lowercase().contains(token) || v.lowercase().contains(token)
                }
        }
        if (lureHits.size >= 2) {
            add(
                "Multiple credential lure tokens",
                "Tokens found across host/path/query: ${lureHits.take(6).joinToString()}.",
                0.35 + 0.05 * lureHits.size.coerceAtMost(4)
            )
        } else if (lureHits.size == 1) {
            add("Credential lure token", "Token '${lureHits.first()}' appears in host/path/query.", 0.15)
        }

        // Suspicious TLD combined with a brand-like name is the classic financial lure.
        val tld = parsed.host.substringAfterLast('.')
        if (tld in DomainUtils.HIGH_ABUSE_TLDS) {
            add("High-abuse top-level domain", "'.${tld}' is a free/cheap namespace frequently rotated by abuse operators.", 0.4)
        }

        // Registrable name looks like a well-known brand + suffix noise ("paypal-secure",
        // "transferwise-login"). The brand must be a WHOLE separator-delimited token.
        //
        // The old clause also matched `regName.contains(brand)` whenever the name was at most
        // brand.length + 8 characters, which flagged ordinary unrelated words: "groups.com" and
        // "myups.com" were both reported as brand lookalikes because they contain "ups". A
        // substring is not a token, and an accusation the user can disprove in one glance
        // destroys trust in every other finding on the screen.
        val squatted = SENSITIVE_BRANDS.firstOrNull { brand ->
            if (regName == brand) return@firstOrNull false
            val tokens = regName.split('-', '_', '.')
            tokens.size >= 2 && tokens.any { it == brand }
        }
        if (squatted != null && regName != squatted) {
            add(
                "Lookalike registrable name",
                "Registrable name '$regName' embeds the brand '$squatted' but is not '$squatted'.",
                0.65
            )
        }

        // Double extensions / misleading filenames.
        val segments = pathLower.split('/').filter { it.isNotBlank() }
        val lastSegment = segments.lastOrNull() ?: ""
        if (lastSegment.contains(".")) {
            val ext = lastSegment.substringAfterLast('.')
            if (ext in EXECUTABLE_EXTENSIONS) {
                add(
                    "Executable download in URL",
                    "The path names a '.$ext' file. Android will refuse most, but it signals a lure or drive-by attempt.",
                    0.45
                )
            }
            // The classic trick is a BENIGN extension followed by an executable one:
            // "invoice.pdf.exe" shows as a PDF in a file manager that only renders the first
            // extension, while the OS runs the .exe. The old check looked for the executable
            // FIRST (".exe." / ".exe-"), which is the harmless ordering "invoice.exe.pdf" - the
            // one shape that cannot execute - and missed the one that does. Ordering matters.
            val parts = lastSegment.split('.')
            if (parts.size >= 3) {
                val beforeLast = parts[parts.size - 2]
                if (beforeLast in BENIGN_EXTENSIONS && ext in EXECUTABLE_EXTENSIONS) {
                    add(
                        "Double extension trick",
                        "Filename '$lastSegment' hides the executable extension '.$ext' behind a " +
                            "benign '.$beforeLast' extension.",
                        0.5
                    )
                }
            }
        }

        // Redirect parameters pointing off-site.
        //
        // The containment test must run the RIGHT WAY ROUND: the redirect target is off-site when
        // the current registrable domain is not the target's registrable domain. The old test asked
        // whether the redirect VALUE contains the host, so
        // "example.com/?url=https://evil.tk/steal" (value does not contain example.com) fired, but
        // "evil.tk/?url=https://evil.tk/x&ref=example.com" was silent for the url parameter because
        // the value happened to mention the host elsewhere. Comparing registrable domains also
        // stops a same-site redirect ("example.com/a?next=https://app.example.com") being reported.
        val redirect = parsed.queryParams.firstOrNull { (k, v) ->
            if (k.lowercase() !in REDIRECT_PARAMS || !v.contains("://")) return@firstOrNull false
            val targetHost = runCatching { parse(v).host }.getOrDefault("")
            if (targetHost.isEmpty()) return@firstOrNull false
            val targetReg = DomainUtils.registrableDomain(targetHost)
            val hereReg = DomainUtils.registrableDomain(parsed.host)
            targetReg.isNotEmpty() && targetReg != hereReg
        }
        if (redirect != null) {
            add(
                "Off-site redirect parameter",
                "Query parameter '${redirect.first}' carries another origin ('${redirect.second.take(80)}'), a common trust-laundering pattern.",
                0.3
            )
        }

        if (parsed.port != null && parsed.port !in setOf(80, 443)) {
            add("Non-standard port", "Host uses port ${parsed.port}.", 0.2)
        }

        if (parsed.path.length > 180 || parsed.queryParams.size > 12) {
            add(
                "Long URL / excessive parameters",
                "Path length ${parsed.path.length}, ${parsed.queryParams.size} parameters — typical of redirect chains and tracking funnels.",
                0.2
            )
        }

        if (!parsed.isHttps) {
            add("Plaintext HTTP", "The URL does not use HTTPS.", 0.25)
        }

        // Data / blob-ish schemes smuggled into a URL field.
        val rawLower = parsed.raw.lowercase()
        if (rawLower.startsWith("javascript:") || rawLower.startsWith("data:")) {
            add("Script/data scheme", "URL uses a ${parsed.raw.substringBefore(':')} scheme that executes content rather than navigating.", 0.6)
        }

        return out
    }

    /** Extract all URLs found in arbitrary text (APK strings, messages, notes). */
    fun extractUrls(text: String): List<String> =
        Regex("(?:https?://|www\\.)[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]{4,2048}")
            .findAll(text)
            .map { it.value }
            .distinct()
            .take(500)
            .toList()
}
