package com.adshield.pro.domain.model

import com.adshield.pro.core.intel.DomainUtils
import java.net.URI

/** Pure-JVM validation shared by settings and configuration restore. */
object ResolverConfigValidator {
    fun validate(config: DnsResolverConfig): String? {
        if (config.preset != DnsProviderPreset.CUSTOM) return null
        return when (config.protocol) {
            DnsProtocol.DOH, DnsProtocol.DOH3 -> {
                val raw = config.customDohUrl.trim()
                val uri = runCatching { URI(raw) }.getOrNull()
                when {
                    raw.isEmpty() -> "Enter an HTTPS DoH endpoint."
                    uri == null || !uri.scheme.equals("https", ignoreCase = true) ->
                        "DoH endpoint must be a valid HTTPS URL."
                    uri.host.isNullOrBlank() -> "DoH endpoint must include a valid hostname."
                    uri.rawUserInfo != null -> "DoH endpoint must not contain user information."
                    uri.rawFragment != null -> "DoH endpoint must not contain a fragment."
                    uri.port !in -1..65535 -> "DoH endpoint has an invalid port."
                    !com.adshield.pro.core.dns.DohEndpoint.isValidUrl(raw) ->
                        "DoH endpoint must have a valid HTTPS hostname or IP literal."
                    !com.adshield.pro.core.dns.DohEndpoint.hostIsIpLiteral(raw) &&
                        !DomainUtils.isIpv4Literal(config.customPrimaryIpv4.trim()) ->
                        "Enter a valid primary IPv4 address for protected DoH hostname bootstrap."
                    !hasValidOptionalSecondary(config) -> "Secondary IPv4 must be empty or a valid IPv4 address."
                    else -> null
                }
            }
            DnsProtocol.DOT -> when {
                !DomainUtils.isValidHostname(config.customDotHost.trim()) ->
                    "Enter a valid DoT hostname without a port or path."
                !DomainUtils.isIpv4Literal(config.customPrimaryIpv4.trim()) ->
                    "Enter a valid primary IPv4 address for protected DoH/DoT bootstrap."
                !hasValidOptionalSecondary(config) -> "Secondary IPv4 must be empty or a valid IPv4 address."
                else -> null
            }
            DnsProtocol.UDP_TCP -> when {
                !DomainUtils.isIpv4Literal(config.customPrimaryIpv4.trim()) ->
                    "Enter a valid primary IPv4 DNS server address."
                !hasValidOptionalSecondary(config) -> "Secondary IPv4 must be empty or a valid IPv4 address."
                else -> null
            }
        }
    }

    private fun hasValidOptionalSecondary(config: DnsResolverConfig): Boolean =
        config.customSecondaryIpv4.isBlank() || DomainUtils.isIpv4Literal(config.customSecondaryIpv4.trim())

    fun isValid(config: DnsResolverConfig): Boolean = validate(config) == null
}
