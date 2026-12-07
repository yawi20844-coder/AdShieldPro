package com.adshield.pro.core

import com.adshield.pro.core.dns.BypassVisibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** EV-010 — bypass visibility: exact endpoint matching and coverage labels that never lie. */
class BypassVisibilityTest {

    @Test
    fun knownResolverEndpointsMatchExactly() {
        assertTrue(BypassVisibility.isKnownResolverEndpoint("1.1.1.1"))
        assertTrue(BypassVisibility.isKnownResolverEndpoint("dns.google"))
        assertTrue(BypassVisibility.isKnownResolverEndpoint("DNS.Google."))
        assertFalse("hostname must not match by substring", BypassVisibility.isKnownResolverEndpoint("dns.google.evil.example"))
        assertFalse(BypassVisibility.isKnownResolverEndpoint("my-dns.google.com"))
    }

    @Test
    fun privateDnsSettingParsesHonestly() {
        assertEquals(BypassVisibility.PrivateDnsState.OFF, BypassVisibility.parsePrivateDnsSetting("off"))
        assertEquals(BypassVisibility.PrivateDnsState.OPPORTUNISTIC, BypassVisibility.parsePrivateDnsSetting("opportunistic"))
        assertEquals(BypassVisibility.PrivateDnsState.PROVIDER, BypassVisibility.parsePrivateDnsSetting("hostname:dns.google"))
        assertEquals(BypassVisibility.PrivateDnsState.PROVIDER, BypassVisibility.parsePrivateDnsSetting("Hostname:dns.google"))
        assertEquals(BypassVisibility.PrivateDnsState.UNKNOWN, BypassVisibility.parsePrivateDnsSetting(null))
        assertEquals(BypassVisibility.PrivateDnsState.UNKNOWN, BypassVisibility.parsePrivateDnsSetting("hostname:"))
    }

    @Test
    fun coverageLabelNeverClaimsTheWholeDevice() {
        val clean = BypassVisibility.coverageLabel(1200, 0)
        assertTrue(clean.contains("1200 queries that reached it"))
        assertFalse("coverage of the device is never implied", clean.contains("100%"))
        assertTrue("outside traffic is named even in the clean case", clean.contains("outside this count"))

        val dirty = BypassVisibility.coverageLabel(1200, 2)
        assertTrue(dirty.contains("2 signal(s)"))
        assertTrue(dirty.contains("NOT filtered"))
    }
}
