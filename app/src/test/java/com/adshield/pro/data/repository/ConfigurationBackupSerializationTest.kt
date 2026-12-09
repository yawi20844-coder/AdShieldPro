package com.adshield.pro.data.repository

import com.adshield.pro.domain.model.CustomRule
import com.adshield.pro.domain.model.DnsProtocol
import com.adshield.pro.domain.model.DnsProviderPreset
import com.adshield.pro.domain.model.DnsResolverConfig
import com.adshield.pro.domain.model.ProtectionMode
import com.adshield.pro.domain.model.RuleCategory
import com.adshield.pro.domain.model.RuleMatchType
import com.adshield.pro.domain.model.RuleType
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConfigurationBackupSerializationTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun versionThreeBackupRoundTripsResolverAndRules() {
        val original = AdShieldRepository.FullConfigurationBackup(
            version = AdShieldRepository.CURRENT_BACKUP_VERSION,
            exportedAtEpochMs = 1_700_000_000_000L,
            protectionMode = ProtectionMode.STANDARD,
            customRules = listOf(
                CustomRule(
                    id = 42L,
                    rawPattern = "||ads.example^",
                    normalizedPattern = "ads.example",
                    ruleType = RuleType.BLOCK,
                    matchType = RuleMatchType.SUBDOMAIN,
                    category = RuleCategory.ADS,
                    priority = 10,
                    isEnabled = true,
                    comment = "round trip",
                    createdAtEpochMs = 1_600_000_000_000L
                )
            ),
            browserSiteExceptions = setOf("video.example"),
            excludedAppPackages = setOf("com.example.banking"),
            resolverConfig = DnsResolverConfig(
                preset = DnsProviderPreset.CUSTOM,
                protocol = DnsProtocol.DOH,
                customDohUrl = "https://dns.example/dns-query",
                customDotHost = "dns.example",
                customPrimaryIpv4 = "1.1.1.1",
                enableIpv6 = false,
                allowCrossProviderFallback = true
            )
        )

        val encoded = json.encodeToString(AdShieldRepository.FullConfigurationBackup.serializer(), original)
        val decoded = json.decodeFromString(AdShieldRepository.FullConfigurationBackup.serializer(), encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun legacyBackupWithoutVersionDecodesAsVersionTwoWithoutResolver() {
        val legacy = """
            {
              "protectionMode": "STANDARD",
              "customRules": [],
              "browserSiteExceptions": [],
              "excludedAppPackages": []
            }
        """.trimIndent()

        val decoded = json.decodeFromString(AdShieldRepository.FullConfigurationBackup.serializer(), legacy)

        assertEquals(2, decoded.version)
        assertEquals(ProtectionMode.STANDARD, decoded.protectionMode)
        assertNull(decoded.resolverConfig)
    }
}
