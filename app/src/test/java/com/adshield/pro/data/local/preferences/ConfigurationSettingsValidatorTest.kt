package com.adshield.pro.data.local.preferences

import com.adshield.pro.domain.model.DnsProtocol
import com.adshield.pro.domain.model.DnsProviderPreset
import com.adshield.pro.domain.model.DnsResolverConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigurationSettingsValidatorTest {
    @Test
    fun validPortableSettingsAreNormalizedBeforeRestore() {
        val result = ConfigurationSettingsValidator.validate(
            resolverConfig = null,
            browserSiteExceptions = setOf("WWW.Example.COM.", "localhost"),
            excludedAppPackages = setOf("com.example.app")
        ).getOrThrow()

        assertEquals(setOf("example.com", "localhost"), result.browserSiteExceptions)
        assertEquals(setOf("com.example.app"), result.excludedAppPackages)
    }

    @Test
    fun resolverWhitespaceIsNormalizedInTheValidatedSnapshot() {
        val result = ConfigurationSettingsValidator.validate(
            resolverConfig = DnsResolverConfig(
                preset = DnsProviderPreset.CUSTOM,
                protocol = DnsProtocol.DOH,
                customDohUrl = "  https://dns.example/dns-query  ",
                customDotHost = "  dns.example  ",
                customPrimaryIpv4 = "  1.1.1.1  ",
                customSecondaryIpv4 = "  1.0.0.1  "
            ),
            browserSiteExceptions = emptySet(),
            excludedAppPackages = emptySet()
        ).getOrThrow()
        val resolver = result.resolverConfig!!
        assertEquals("https://dns.example/dns-query", resolver.customDohUrl)
        assertEquals("dns.example", resolver.customDotHost)
        assertEquals("1.1.1.1", resolver.customPrimaryIpv4)
        assertEquals("1.0.0.1", resolver.customSecondaryIpv4)
    }

    @Test
    fun malformedSitesAndPackagesAreRejected() {
        assertTrue(
            ConfigurationSettingsValidator.validate(
                resolverConfig = null,
                browserSiteExceptions = setOf("not a valid host"),
                excludedAppPackages = emptySet()
            ).isFailure
        )
        assertTrue(
            ConfigurationSettingsValidator.validate(
                resolverConfig = null,
                browserSiteExceptions = emptySet(),
                excludedAppPackages = setOf("com..invalid")
            ).isFailure
        )
    }

    @Test
    fun resolverAndCollectionLimitsAreEnforcedBeforeMutation() {
        assertTrue(
            ConfigurationSettingsValidator.validate(
                resolverConfig = DnsResolverConfig(
                    preset = DnsProviderPreset.CUSTOM,
                    protocol = DnsProtocol.DOH,
                    customDohUrl = "http://insecure.example/dns-query"
                ),
                browserSiteExceptions = emptySet(),
                excludedAppPackages = emptySet()
            ).isFailure
        )
        assertTrue(
            ConfigurationSettingsValidator.validate(
                resolverConfig = null,
                browserSiteExceptions = (1..ConfigurationSettingsValidator.MAX_BROWSER_EXCEPTIONS + 1)
                    .map { "site$it.example" }.toSet(),
                excludedAppPackages = emptySet()
            ).isFailure
        )
        assertTrue(
            ConfigurationSettingsValidator.validate(
                resolverConfig = null,
                browserSiteExceptions = emptySet(),
                excludedAppPackages = (1..ConfigurationSettingsValidator.MAX_EXCLUDED_PACKAGES + 1)
                    .map { "com.example.app$it" }.toSet()
            ).isFailure
        )
    }
}
