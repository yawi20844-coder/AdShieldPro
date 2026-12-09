package com.adshield.pro.core.dns

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

/** Privacy-safe categorization of upstream failures; exception messages are never exposed. */
object DnsFailureDiagnostics {
    enum class Category(val label: String) {
        TIMEOUT("timeout"),
        NETWORK("network blocked/unreachable"),
        DNS("no DNS answer"),
        TLS("TLS/certificate error"),
        CONFIGURATION("configuration error"),
        UNKNOWN("unknown error")
    }

    data class Attempt(val stage: String, val error: Throwable) {
        val category: Category get() = categorize(error)
    }

    fun categorize(error: Throwable): Category {
        val chain = generateSequence(error) { it.cause }.toList()
        return when {
            chain.any { it is SocketTimeoutException } -> Category.TIMEOUT
            chain.any { it is SSLHandshakeException || it is SSLException } -> Category.TLS
            chain.any { it is UnknownHostException || it is UnresolvedAddressException } -> Category.DNS
            chain.any { it is IllegalArgumentException } -> Category.CONFIGURATION
            chain.any { it is java.io.IOException } -> Category.NETWORK
            else -> Category.UNKNOWN
        }
    }

    fun failure(protocol: String, attempts: List<Attempt>): String {
        if (attempts.isEmpty()) return "$protocol failed: no upstream answered. Check the network or try another DNS resolver."
        val details = attempts.distinctBy { it.stage to it.category }
            .take(4)
            .joinToString("; ") { "${it.stage}=${it.category.label}" }
        val advice = when {
            attempts.any { it.category == Category.TLS } ->
                "Check the device date/time, network TLS inspection, or choose another resolver."
            attempts.any { it.category == Category.DNS } ->
                "Check custom bootstrap IPs or choose a preset resolver."
            attempts.any { it.category == Category.CONFIGURATION } ->
                "Open DNS settings and correct the custom resolver fields."
            else -> "Check Wi-Fi/mobile data, VPN blocking, private DNS, or try another resolver."
        }
        return "$protocol failed ($details). $advice"
    }

    fun success(protocol: String, latencyMs: Int): String = "Last DNS query: $protocol (${latencyMs} ms)"
}
