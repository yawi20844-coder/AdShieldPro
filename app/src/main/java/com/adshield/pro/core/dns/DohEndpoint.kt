package com.adshield.pro.core.dns

import com.adshield.pro.core.intel.DomainUtils
import java.net.URI

/** Shared endpoint checks so settings/restore and the live resolver accept exactly the same URLs. */
object DohEndpoint {
    fun host(rawUrl: String): String? = runCatching {
        URI(rawUrl).host?.removeSurrounding("[", "]")
    }.getOrNull()

    fun hostIsIpLiteral(rawUrl: String): Boolean = host(rawUrl)?.let(DomainUtils::isIpLiteral) == true

    fun isValidUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        val host = uri.host?.removeSurrounding("[", "]")
        return uri.scheme.equals("https", ignoreCase = true) &&
            !host.isNullOrBlank() &&
            (DomainUtils.isValidHostname(host) || DomainUtils.isIpLiteral(host)) &&
            uri.rawUserInfo == null &&
            uri.rawFragment == null &&
            uri.port in -1..65535 &&
            !rawUrl.any { it.isWhitespace() || it.isISOControl() }
    }
}
