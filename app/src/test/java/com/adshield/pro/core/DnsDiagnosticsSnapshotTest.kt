package com.adshield.pro.core

import com.adshield.pro.core.dns.DnsDiagnosticsSnapshot
import com.adshield.pro.core.dns.DnsOutcomeLedger
import com.adshield.pro.core.dns.DnsOutcomeLedger.Outcome
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R4-06 - diagnostics must be useful to support and safe to post in public. */
class DnsDiagnosticsSnapshotTest {

    private fun input(upstreams: List<DnsDiagnosticsSnapshot.UpstreamHealth> = emptyList()): DnsDiagnosticsSnapshot.Input {
        val ledger = DnsOutcomeLedger()
        repeat(80) { ledger.record(Outcome.CACHED) }
        repeat(20) { ledger.record(Outcome.ACCEPTED) }
        return DnsDiagnosticsSnapshot.Input(
            ledger = ledger.snapshot(),
            cacheEntries = 512,
            cacheCapacity = 1024,
            upstreams = upstreams,
        )
    }

    @Test
    fun textContainsCountersAndCacheUse() {
        val text = DnsDiagnosticsSnapshot.text(input())
        assertTrue(text.startsWith("DNS engine"))
        assertTrue(text.contains("100 queries"))
        assertTrue(text.contains("512 of 1024 entries"))
        assertTrue(text.contains("no health recorded yet"))
    }

    @Test
    fun upstreamHealthIsListedPerEndpoint() {
        val text = DnsDiagnosticsSnapshot.text(
            input(
                listOf(
                    DnsDiagnosticsSnapshot.UpstreamHealth("DoH (Cloudflare)", 0, 42.5, false),
                    DnsDiagnosticsSnapshot.UpstreamHealth("DoT (secondary)", 3, null, true),
                ),
            ),
        )
        assertTrue(text.contains("DoH (Cloudflare)"))
        assertTrue(text.contains("43 ms"))
        assertTrue(text.contains("cooling down"))
    }

    @Test
    fun blockCarriesNoDomainLikeToken() {
        val text = DnsDiagnosticsSnapshot.text(input())
        assertFalse("diagnostics leaked a domain-like token: $text", DnsDiagnosticsSnapshot.containsDomainLikeToken(text))
    }

    @Test
    fun detectorCatchesAnAccidentalDomain() {
        assertTrue(DnsDiagnosticsSnapshot.containsDomainLikeToken("last failure: ads.example.com"))
        assertFalse(DnsDiagnosticsSnapshot.containsDomainLikeToken("100 queries: 80 from cache"))
    }
}
