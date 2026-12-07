package com.adshield.pro.core.dns

/**
 * EV-010 — DoH / Private-DNS bypass visibility (detection and honest labelling only).
 *
 * Some traffic never reaches the local resolver: apps with in-app DoH, or the device's
 * Private DNS setting. Interception is deliberately a known gap (it needs TLS
 * interception). What this module does instead is refuse to lie about coverage:
 * [coverageLabel] never claims 100% of the device's queries — only "queries that
 * reached us" — and names the bypass signals it has actually seen.
 *
 * Phase 2 ("route but don't touch" port 853/443 metadata) is opt-in and needs its own
 * review; nothing here inspects payloads.
 */
object BypassVisibility {

    /** Public resolver endpoints apps commonly pin. Exact host/IP match only. */
    val KNOWN_PUBLIC_RESOLVERS: Set<String> = setOf(
        "1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4", "9.9.9.9", "149.112.112.112",
        "208.67.222.222", "208.67.220.220",
        "dns.google", "dns.google.com", "cloudflare-dns.com", "dns.quad9.net",
        "doh.opendns.com", "doh.cleanbrowsing.org"
    )

    /** The device's Private DNS mode as Android reports it in global settings. */
    enum class PrivateDnsState { OFF, OPPORTUNISTIC, PROVIDER, UNKNOWN }

    fun isKnownResolverEndpoint(hostOrIp: String): Boolean =
        hostOrIp.trim().trimEnd('.').lowercase() in KNOWN_PUBLIC_RESOLVERS.map { it.lowercase() }

    fun parsePrivateDnsSetting(rawValue: String?): PrivateDnsState = when {
        rawValue == null -> PrivateDnsState.UNKNOWN
        rawValue.equals("off", ignoreCase = true) -> PrivateDnsState.OFF
        rawValue.equals("opportunistic", ignoreCase = true) -> PrivateDnsState.OPPORTUNISTIC
        rawValue.startsWith("hostname:", ignoreCase = true) &&
            rawValue.removePrefix("hostname:").removePrefix("HOSTNAME:").isNotBlank() ->
            PrivateDnsState.PROVIDER
        else -> PrivateDnsState.UNKNOWN
    }

    /**
     * The honest coverage line. With zero bypass signals the wording is still scoped to
     * "queries that reached us" — coverage of the device is never implied.
     */
    fun coverageLabel(filteredQueries: Long, bypassSignals: Int): String {
        val base = "AdShield filtered $filteredQueries queries that reached it"
        return if (bypassSignals <= 0) "$base. Apps using their own encrypted DNS are outside this count."
        else "$base. $bypassSignals signal(s) suggest traffic bypassing this filter (app DoH / Private DNS) — those are NOT filtered here."
    }
}
