package com.adshield.pro.core.dns

import com.adshield.pro.domain.model.DnsProtocol
import com.adshield.pro.domain.model.DnsProviderPreset
import com.adshield.pro.domain.model.DnsResolverConfig
import java.util.Locale

/**
 * Pre-flight checks for a resolver configuration (R4-03, Round 4).
 *
 * [com.adshield.pro.domain.model.ResolverConfigValidator] answers "is this input well-formed?".
 * This answers the different question the tunnel needs before it claims protection: "will this
 * configuration actually resolve anything on this device?" A DoT host that is a bare IP passes the
 * first test and fails hostname verification at runtime; a DoH URL pointing at a directory instead
 * of the wireformat endpoint passes too, and every query 404s.
 *
 * Pure and advisory: the caller decides whether to block the switch or merely warn.
 */
object ResolverConfigLint {

    data class Problem(val field: String, val message: String, val blocking: Boolean)

    data class Report(val problems: List<Problem>) {
        val blocking: List<Problem> get() = problems.filter { it.blocking }
        val usable: Boolean get() = blocking.isEmpty()
        val summary: String
            get() = when {
                problems.isEmpty() -> "Resolver configuration looks usable."
                else -> problems.joinToString(" ") { it.message }
            }
    }

    private val IPV4_SHAPE = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /** Shape plus range: 1.1.1.999 has the right shape and is not an address. */
    private fun isIpv4(value: String): Boolean =
        IPV4_SHAPE.matches(value) && value.split('.').all { octet -> octet.toIntOrNull()?.let { it in 0..255 } == true }

    fun lint(config: DnsResolverConfig): Report {
        val problems = ArrayList<Problem>()

        when (config.protocol) {
            DnsProtocol.DOH, DnsProtocol.DOH3 -> {
                val url = config.activeDohUrl.trim()
                val lower = url.lowercase(Locale.ROOT)
                if (!lower.startsWith("https://")) {
                    problems += Problem("dohUrl", "DoH must use https://.", blocking = true)
                } else if (url.contains(' ')) {
                    problems += Problem("dohUrl", "DoH URL contains a space.", blocking = true)
                } else if (!lower.substringAfter("https://").contains('/')) {
                    problems += Problem(
                        "dohUrl",
                        "DoH URL has no path; resolvers need a wireformat endpoint such as /dns-query.",
                        blocking = false,
                    )
                }
                if (config.preset == DnsProviderPreset.CUSTOM && config.customDohUrl.isBlank()) {
                    problems += Problem("dohUrl", "Custom preset is selected but no DoH URL is set.", blocking = true)
                }
            }
            DnsProtocol.DOT -> {
                val host = config.activeDotHost.trim()
                if (host.isBlank()) {
                    problems += Problem("dotHost", "DoT needs a host name.", blocking = true)
                } else if (isIpv4(host) || host.contains(':')) {
                    problems += Problem(
                        "dotHost",
                        "DoT is configured with an IP address; TLS hostname verification will fail unless the " +
                            "certificate names that IP. Use the provider's host name.",
                        blocking = false,
                    )
                }
            }
            DnsProtocol.UDP_TCP -> Unit
        }

        val primary = config.activePrimaryIpv4.trim()
        val secondary = config.activeSecondaryIpv4.trim()
        if (primary.isNotEmpty() && !isIpv4(primary)) {
            problems += Problem("primaryIpv4", "\"$primary\" is not an IPv4 address.", blocking = true)
        }
        if (secondary.isNotEmpty() && !isIpv4(secondary)) {
            problems += Problem("secondaryIpv4", "\"$secondary\" is not an IPv4 address.", blocking = true)
        }
        if (primary.isNotEmpty() && primary == secondary) {
            problems += Problem(
                "secondaryIpv4",
                "Primary and secondary are the same address, so there is no fallback.",
                blocking = false,
            )
        }
        if (config.protocol == DnsProtocol.UDP_TCP) {
            problems += Problem(
                "protocol",
                "UDP/TCP is unencrypted: this network can read and alter DNS answers.",
                blocking = false,
            )
        }

        return Report(problems)
    }

    fun isUsable(config: DnsResolverConfig): Boolean = lint(config).usable
}
