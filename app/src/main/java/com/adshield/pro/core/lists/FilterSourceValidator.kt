package com.adshield.pro.core.lists

import java.util.Locale

/**
 * Checks a user-supplied filter-list URL and guesses the list format from a sample
 * (R20-12, EV-025).
 *
 * Users add "custom HTTPS list sources". Today a typo produces a silent sync failure, and an
 * `http://` URL quietly downgrades the whole feed to plaintext. This validates before the source
 * is saved, explains what will happen in plain language, and sniffs the payload so the sync worker
 * can pick the right parser instead of failing later.
 */
object FilterSourceValidator {

    enum class Format { HOSTS, DOMAIN_LIST, ADBLOCK, UNKNOWN }

    data class UrlCheck(
        val accepted: Boolean,
        val normalised: String?,
        val reason: String,
        val warnings: List<String>,
    )

    data class FormatGuess(
        val format: Format,
        val confidence: String,
        val sampleLines: Int,
    )

    private val HOST_RE = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$")
    private val IPV4_RE = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /**
     * @param url what the user typed
     * @param allowHttp explicit user acknowledgement that plaintext is acceptable
     */
    fun checkUrl(url: String, allowHttp: Boolean = false): UrlCheck {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return UrlCheck(false, null, "Enter a list URL.", emptyList())

        val lower = trimmed.lowercase(Locale.ROOT)
        val warnings = ArrayList<String>()

        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            return UrlCheck(
                false, null,
                "The URL must start with https:// so the list cannot be modified in transit.",
                emptyList(),
            )
        }
        if (lower.startsWith("http://") && !allowHttp) {
            return UrlCheck(
                false, null,
                "Plain http:// is blocked because anyone on the network could replace the list. Use https://.",
                emptyList(),
            )
        }
        if (lower.startsWith("http://")) {
            warnings += "Plaintext http://: the list can be altered in transit."
        }

        val afterScheme = trimmed.substringAfter("://")
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return UrlCheck(false, null, "The URL has no host name.", warnings)

        if (authority.contains('@')) {
            return UrlCheck(false, null, "URLs with embedded credentials are not supported.", warnings)
        }

        val host = authority.substringBefore(':').trimEnd('.').lowercase(Locale.ROOT)
        val port = authority.substringAfter(':', "")
        if (port.isNotEmpty()) {
            val portNumber = port.toIntOrNull()
            if (portNumber == null || portNumber !in 1..65535) {
                return UrlCheck(false, null, "Port \"$port\" is not valid.", warnings)
            }
        }

        if (IPV4_RE.matches(host) || host.startsWith("[") || host.contains(':')) {
            return UrlCheck(
                false, null,
                "Use a host name rather than a bare IP address; IP-based lists break when the server moves.",
                warnings,
            )
        }
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) {
            return UrlCheck(false, null, "Local addresses cannot be fetched over the internet.", warnings)
        }
        if (!HOST_RE.matches(host)) {
            return UrlCheck(false, null, "\"$host\" is not a valid host name.", warnings)
        }
        if (host.startsWith("xn--") || host.split('.').any { it.startsWith("xn--") }) {
            warnings += "This host uses punycode; double-check it is the site you intended."
        }
        if (host.count { it == '.' } >= 5) {
            warnings += "This host has an unusual number of subdomains."
        }

        val normalised = (if (lower.startsWith("https://")) "https://" else "http://") + afterScheme
        return UrlCheck(true, normalised, "URL accepted.", warnings)
    }

    /**
     * Sniffs the first lines of a downloaded list. Only the *shape* is inspected; no content is
     * retained, and an unknown format is reported rather than guessed.
     */
    fun detectFormat(sample: String, maxLines: Int = 200): FormatGuess {
        val lines = sample.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") && !it.startsWith("[") }
            .take(maxLines)
            .toList()

        if (lines.isEmpty()) return FormatGuess(Format.UNKNOWN, "none", 0)

        val hosts = lines.count { line ->
            val parts = line.split(' ', '\t').filter { it.isNotEmpty() }
            parts.size >= 2 && (parts[0] == "0.0.0.0" || parts[0] == "127.0.0.1" || parts[0] == "::" || parts[0] == "::1")
        }
        val adblock = lines.count { it.startsWith("||") || it.startsWith("@@||") || it.startsWith("/") }
        val domains = lines.count { HOST_RE.matches(it.lowercase(Locale.ROOT)) }

        val total = lines.size.toDouble()
        return when {
            hosts / total >= 0.6 -> FormatGuess(Format.HOSTS, confidence(hosts / total), lines.size)
            adblock / total >= 0.3 -> FormatGuess(Format.ADBLOCK, confidence(adblock / total), lines.size)
            domains / total >= 0.6 -> FormatGuess(Format.DOMAIN_LIST, confidence(domains / total), lines.size)
            else -> FormatGuess(Format.UNKNOWN, "low", lines.size)
        }
    }

    private fun confidence(ratio: Double): String = when {
        ratio >= 0.95 -> "high"
        ratio >= 0.75 -> "medium"
        else -> "low"
    }
}
