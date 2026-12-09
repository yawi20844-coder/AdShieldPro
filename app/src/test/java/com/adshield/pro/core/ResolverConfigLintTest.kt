package com.adshield.pro.core

import com.adshield.pro.core.dns.ResolverConfigLint
import com.adshield.pro.domain.model.DnsProtocol
import com.adshield.pro.domain.model.DnsProviderPreset
import com.adshield.pro.domain.model.DnsResolverConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R4-03 - "well-formed" is not the same as "will resolve". */
class ResolverConfigLintTest {

    @Test
    fun defaultCloudflareConfigIsClean() {
        val report = ResolverConfigLint.lint(DnsResolverConfig())
        assertTrue(report.summary, report.usable)
        assertTrue(report.problems.isEmpty())
    }

    @Test
    fun httpDohIsBlocking() {
        val config = DnsResolverConfig(
            preset = DnsProviderPreset.CUSTOM,
            protocol = DnsProtocol.DOH,
            customDohUrl = "http://dns.example.com/dns-query",
        )
        val report = ResolverConfigLint.lint(config)
        assertFalse(report.usable)
        assertTrue(report.blocking.single().message.contains("https://"))
    }

    @Test
    fun dotWithBareIpIsAWarningNotABlock() {
        val config = DnsResolverConfig(
            preset = DnsProviderPreset.CUSTOM,
            protocol = DnsProtocol.DOT,
            customDotHost = "1.1.1.1",
        )
        val report = ResolverConfigLint.lint(config)
        assertTrue(report.usable)
        assertTrue(report.problems.single().message.contains("hostname verification"))
    }

    @Test
    fun customPresetWithoutUrlIsBlocking() {
        val config = DnsResolverConfig(
            preset = DnsProviderPreset.CUSTOM,
            protocol = DnsProtocol.DOH,
            customDohUrl = "   ",
        )
        assertFalse(ResolverConfigLint.isUsable(config))
    }

    @Test
    fun invalidIpv4IsBlocking() {
        val config = DnsResolverConfig(
            preset = DnsProviderPreset.CUSTOM,
            customPrimaryIpv4 = "1.1.1.999",
        )
        assertFalse(ResolverConfigLint.isUsable(config))
    }

    @Test
    fun identicalPrimaryAndSecondaryIsFlagged() {
        val config = DnsResolverConfig(
            preset = DnsProviderPreset.CUSTOM,
            customPrimaryIpv4 = "9.9.9.9",
            customSecondaryIpv4 = "9.9.9.9",
        )
        val report = ResolverConfigLint.lint(config)
        assertTrue(report.usable)
        assertTrue(report.summary.contains("no fallback"))
    }

    @Test
    fun plaintextIsAlwaysDisclosed() {
        val config = DnsResolverConfig(preset = DnsProviderPreset.CUSTOM, protocol = DnsProtocol.UDP_TCP)
        val report = ResolverConfigLint.lint(config)
        assertTrue(report.usable)
        assertTrue(report.summary.contains("unencrypted"))
    }
}
