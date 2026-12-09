package com.adshield.pro.data.local.preferences

import com.adshield.pro.core.intel.DomainUtils
import com.adshield.pro.domain.model.DnsResolverConfig
import com.adshield.pro.domain.model.ResolverConfigValidator

/** Pure pre-mutation validation for the portable portion of a configuration backup. */
internal object ConfigurationSettingsValidator {

    const val MAX_EXCLUDED_PACKAGES = 2_000
    const val MAX_BROWSER_EXCEPTIONS = 2_000

    data class PortableSettings(
        val resolverConfig: DnsResolverConfig?,
        val browserSiteExceptions: Set<String>,
        val excludedAppPackages: Set<String>
    )

    /** The exact values that passed validation; persistence must never use the raw input instead. */
    fun normalizeResolverConfig(config: DnsResolverConfig): DnsResolverConfig = config.copy(
        customDohUrl = config.customDohUrl.trim(),
        customDotHost = config.customDotHost.trim(),
        customPrimaryIpv4 = config.customPrimaryIpv4.trim(),
        customSecondaryIpv4 = config.customSecondaryIpv4.trim()
    )

    fun validate(
        resolverConfig: DnsResolverConfig?,
        browserSiteExceptions: Set<String>,
        excludedAppPackages: Set<String>
    ): Result<PortableSettings> = runCatching {
        val normalizedResolver = resolverConfig?.let(::normalizeResolverConfig)
        require(normalizedResolver == null || ResolverConfigValidator.isValid(normalizedResolver)) {
            "Invalid DNS resolver configuration"
        }
        require(browserSiteExceptions.size <= MAX_BROWSER_EXCEPTIONS) {
            "Too many browser site exceptions"
        }
        require(excludedAppPackages.size <= MAX_EXCLUDED_PACKAGES) {
            "Too many excluded applications"
        }

        val normalizedSites = browserSiteExceptions.mapNotNull { normalizeBrowserException(it) }.toSet()
        val normalizedPackages = excludedAppPackages.mapNotNull { normalizePackageName(it) }.toSet()
        require(normalizedSites.size == browserSiteExceptions.size) { "Invalid browser site exception" }
        require(normalizedPackages.size == excludedAppPackages.size) { "Invalid excluded application package" }
        PortableSettings(normalizedResolver, normalizedSites, normalizedPackages)
    }

    fun normalizePackageName(raw: String): String? {
        val packageName = raw.trim()
        return packageName.takeIf {
            it.length in 1..255 && ANDROID_PACKAGE_REGEX.matches(it)
        }
    }

    fun normalizeBrowserException(raw: String): String? {
        var normalized = raw.trim().lowercase().trimEnd('.')
        if (normalized.startsWith("www.")) normalized = normalized.removePrefix("www.")
        if (normalized.isEmpty() || normalized.length > 253) return null
        return normalized.takeIf {
            DomainUtils.isValidHostname(it) ||
                (!it.contains('.') && SINGLE_LABEL_HOST_REGEX.matches(it))
        }
    }

    private val ANDROID_PACKAGE_REGEX = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
    private val SINGLE_LABEL_HOST_REGEX = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
}
