package com.adshield.pro.core.service

import java.net.InetAddress

/**
 * The VPN tunnel configuration, computed and validated as plain data (R02-F48).
 *
 * Why this exists. The tunnel is built inline in `AdShieldVpnService` by calling
 * `VpnService.Builder` methods in sequence. That code can only be exercised by running the app on a
 * device, and it has already shipped one real defect of exactly this kind: an invalid IPv6 literal
 * that made `addAddress` throw during setup. Because setup happens before any DNS traffic flows, the
 * symptom was "protection silently does not start", which is the worst failure mode a filtering app
 * can have.
 *
 * This class moves every decision out of the builder and into a pure function:
 *
 *  - which addresses, prefixes, routes, DNS servers and MTU the tunnel will use,
 *  - which packages must be excluded (always including our own, or the tunnel would capture the
 *    app's own upstream sockets and loop),
 *  - whether the requested configuration is legal at all.
 *
 * It adds **no** capability. The routes it allows are exactly the DNS-only routes the app already
 * uses (/32 and /128). A wider route is rejected here on purpose: a default route would turn this
 * DNS filter into a full-tunnel VPN, which the product explicitly is not.
 *
 * Invalid input never throws. It returns [Result.Invalid] with one human-readable reason per
 * problem, so the service can report a specific setup error instead of a generic failure.
 */
object TunnelPlan {

    /** Smallest MTU Android accepts for a tunnel; below this, IPv6 packets cannot be carried. */
    const val MIN_MTU = 1280
    const val MAX_MTU = 9000
    const val DEFAULT_MTU = 1500

    data class Request(
        val ipv4ClientAddress: String,
        val ipv4DnsServer: String,
        val ipv4ClientPrefix: Int = 30,
        /** DNS-only tunnels route a single address, never a subnet. */
        val ipv4RoutePrefix: Int = 32,
        val enableIpv6: Boolean = false,
        val ipv6ClientAddress: String? = null,
        val ipv6DnsServer: String? = null,
        val ipv6ClientPrefix: Int = 126,
        val ipv6RoutePrefix: Int = 128,
        val mtu: Int = DEFAULT_MTU,
        /** This app's package. Always excluded so its own upstream traffic cannot enter the tunnel. */
        val ownPackage: String,
        val userExcludedPackages: List<String> = emptyList()
    )

    data class Plan(
        /** Each entry is `address/prefix`, exactly as `VpnService.Builder.addAddress` expects. */
        val addresses: List<String>,
        /** Each entry is `address/prefix` for `addRoute`. Only /32 and /128 are ever produced. */
        val routes: List<String>,
        /** `addDnsServer` values, in the order the tunnel should prefer them. */
        val dnsServers: List<String>,
        val mtu: Int,
        /** `addDisallowedApplication` values, de-duplicated, own package first. */
        val excludedPackages: List<String>,
        val usesIpv6: Boolean
    ) {
        /** True when every route is a single host route — the DNS-only invariant. */
        val isDnsOnly: Boolean
            get() = routes.all { it.endsWith("/32") || it.endsWith("/128") }
    }

    sealed interface Result {
        data class Valid(val plan: Plan) : Result
        data class Invalid(val reasons: List<String>) : Result
    }

    fun build(request: Request): Result {
        val reasons = ArrayList<String>()

        val clientV4 = parseIpv4(request.ipv4ClientAddress)
        if (clientV4 == null) {
            reasons.add("IPv4 client address '${request.ipv4ClientAddress}' is not a valid literal")
        }
        val dnsV4 = parseIpv4(request.ipv4DnsServer)
        if (dnsV4 == null) {
            reasons.add("IPv4 DNS server '${request.ipv4DnsServer}' is not a valid literal")
        }

        if (request.ipv4ClientPrefix !in 0..32) {
            reasons.add("IPv4 client prefix ${request.ipv4ClientPrefix} is outside 0..32")
        }
        // The DNS-only guarantee. A /31 or wider route would capture traffic that is not DNS.
        if (request.ipv4RoutePrefix != 32) {
            reasons.add(
                "IPv4 route prefix ${request.ipv4RoutePrefix} rejected: this tunnel routes only " +
                    "single DNS addresses (/32); a wider route would capture non-DNS traffic"
            )
        }
        if (clientV4 != null && dnsV4 != null) {
            if (clientV4 == dnsV4) {
                reasons.add("IPv4 client address and DNS server must differ")
            } else if (request.ipv4ClientPrefix in 0..32 &&
                networkOfV4(clientV4, request.ipv4ClientPrefix) != networkOfV4(dnsV4, request.ipv4ClientPrefix)
            ) {
                reasons.add(
                    "IPv4 DNS server '$request.ipv4DnsServer' is outside the client subnet " +
                        "/${request.ipv4ClientPrefix}"
                )
            }
        }

        val addresses = ArrayList<String>(2)
        val routes = ArrayList<String>(2)
        val dnsServers = ArrayList<String>(2)
        if (clientV4 != null && request.ipv4ClientPrefix in 0..32) {
            addresses.add("${request.ipv4ClientAddress}/${request.ipv4ClientPrefix}")
        }
        if (dnsV4 != null && request.ipv4RoutePrefix == 32) {
            routes.add("${request.ipv4DnsServer}/32")
            dnsServers.add(request.ipv4DnsServer)
        }

        var usesIpv6 = false
        if (request.enableIpv6) {
            val clientV6 = request.ipv6ClientAddress?.let { parseIpv6(it) }
            val dnsV6 = request.ipv6DnsServer?.let { parseIpv6(it) }
            if (request.ipv6ClientAddress.isNullOrBlank()) {
                reasons.add("IPv6 client address is required when IPv6 protection is enabled")
            } else if (clientV6 == null) {
                reasons.add("IPv6 client address '${request.ipv6ClientAddress}' is not a valid literal")
            }
            if (request.ipv6DnsServer.isNullOrBlank()) {
                reasons.add("IPv6 DNS server is required when IPv6 protection is enabled")
            } else if (dnsV6 == null) {
                reasons.add("IPv6 DNS server '${request.ipv6DnsServer}' is not a valid literal")
            }
            if (request.ipv6ClientPrefix !in 0..128) {
                reasons.add("IPv6 client prefix ${request.ipv6ClientPrefix} is outside 0..128")
            }
            if (request.ipv6RoutePrefix != 128) {
                reasons.add(
                    "IPv6 route prefix ${request.ipv6RoutePrefix} rejected: this tunnel routes only " +
                        "single DNS addresses (/128)"
                )
            }
            if (clientV6 != null && dnsV6 != null && clientV6.contentEquals(dnsV6)) {
                reasons.add("IPv6 client address and DNS server must differ")
            }
            if (clientV6 != null && request.ipv6ClientPrefix in 0..128) {
                addresses.add("${request.ipv6ClientAddress}/${request.ipv6ClientPrefix}")
            }
            if (dnsV6 != null && request.ipv6RoutePrefix == 128) {
                val dnsText = request.ipv6DnsServer.orEmpty()
                routes.add("$dnsText/128")
                dnsServers.add(dnsText)
                usesIpv6 = true
            }
        }

        if (request.mtu !in MIN_MTU..MAX_MTU) {
            reasons.add("MTU ${request.mtu} is outside $MIN_MTU..$MAX_MTU")
        }

        if (request.ownPackage.isBlank()) {
            reasons.add("own package name is blank; the tunnel could capture the app's own sockets")
        }

        val excluded = LinkedHashSet<String>()
        if (request.ownPackage.isNotBlank()) excluded.add(request.ownPackage)
        for (pkg in request.userExcludedPackages) {
            val trimmed = pkg.trim()
            if (trimmed.isEmpty()) {
                reasons.add("an excluded package name is blank")
                continue
            }
            if (!isPlausiblePackageName(trimmed)) {
                reasons.add("excluded package '$trimmed' is not a valid package name")
                continue
            }
            excluded.add(trimmed)
        }

        if (reasons.isNotEmpty()) return Result.Invalid(reasons)

        return Result.Valid(
            Plan(
                addresses = addresses,
                routes = routes,
                dnsServers = dnsServers,
                mtu = request.mtu,
                excludedPackages = excluded.toList(),
                usesIpv6 = usesIpv6
            )
        )
    }

    // --- literal parsing (never performs a DNS lookup) -------------------------------------

    private fun parseIpv4(value: String): Long? {
        val parts = value.split('.')
        if (parts.size != 4) return null
        var result = 0L
        for (part in parts) {
            if (part.isEmpty() || part.length > 3) return null
            if (!part.all { it in '0'..'9' }) return null
            // Reject leading zeros: some platforms read "010" as octal, which would silently
            // produce a different address than the user configured.
            if (part.length > 1 && part[0] == '0') return null
            val octet = part.toIntOrNull() ?: return null
            if (octet !in 0..255) return null
            result = (result shl 8) or octet.toLong()
        }
        return result
    }

    private fun networkOfV4(address: Long, prefix: Int): Long {
        if (prefix == 0) return 0L
        val mask = (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        return address and mask
    }

    /** Accepts only literal shapes; `InetAddress.getByName` is never asked to resolve a name. */
    private fun parseIpv6(value: String): ByteArray? {
        val candidate = value.trim()
        if (candidate.isEmpty() || candidate.length > 45) return null
        if (candidate.count { it == ':' } < 2) return null
        val allowed = candidate.all { ch ->
            ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' || ch == ':' || ch == '.'
        }
        if (!allowed) return null
        return try {
            val address = InetAddress.getByName(candidate)
            if (address.address.size == 16) address.address else null
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Conservative package check: Android package segments start with a letter and contain only
     * letters, digits and underscores. Deliberately strict — this list is passed to the platform.
     */
    private fun isPlausiblePackageName(value: String): Boolean {
        if (value.length > 255) return false
        val segments = value.split('.')
        if (segments.size < 2) return false
        return segments.all { segment ->
            segment.isNotEmpty() &&
                (segment[0] in 'a'..'z' || segment[0] in 'A'..'Z') &&
                segment.all { it.isLetterOrDigit() || it == '_' }
        }
    }
}
