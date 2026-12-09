package com.adshield.pro.core

import com.adshield.pro.core.dns.DnsOutcomeLedger
import com.adshield.pro.core.dns.DnsOutcomeLedger.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R4-01 - outcome counters must describe the engine, never the user's browsing. */
class DnsOutcomeLedgerTest {

    @Test
    fun emptyLedgerSaysSo() {
        val snapshot = DnsOutcomeLedger().snapshot()
        assertEquals(0L, snapshot.total)
        assertFalse(snapshot.summary.contains("queries:"))
        assertTrue(snapshot.summary.contains("No DNS queries"))
    }

    @Test
    fun countsAndRatesAreDerived() {
        val ledger = DnsOutcomeLedger()
        repeat(30) { ledger.record(Outcome.CACHED) }
        repeat(10) { ledger.record(Outcome.ACCEPTED) }
        repeat(10) { ledger.record(Outcome.REJECTED) }
        val snapshot = ledger.snapshot()
        assertEquals(50L, snapshot.total)
        assertEquals(0.6, snapshot.cacheHitRate, 0.0001)
        assertEquals(0.2, snapshot.rejectionRate, 0.0001)
        assertTrue(snapshot.summary.contains("30 from cache"))
    }

    @Test
    fun upstreamTroubleNeedsEnoughSamples() {
        val ledger = DnsOutcomeLedger()
        ledger.record(Outcome.UPSTREAM_FAIL)
        assertFalse("one failure is not a trend", ledger.looksLikeUpstreamTrouble())

        repeat(100) { ledger.record(Outcome.ACCEPTED) }
        repeat(20) { ledger.record(Outcome.UPSTREAM_FAIL) }
        assertTrue(ledger.looksLikeUpstreamTrouble())
    }

    @Test
    fun resetClearsEverything() {
        val ledger = DnsOutcomeLedger()
        ledger.record(Outcome.ACCEPTED)
        ledger.reset()
        assertEquals(0L, ledger.total())
    }

    @Test
    fun budgetPressureHasItsOwnBucket() {
        val ledger = DnsOutcomeLedger()
        repeat(3) { ledger.record(Outcome.BUDGET_PRESSURE) }
        assertEquals(3L, ledger.count(Outcome.BUDGET_PRESSURE))
        assertTrue(ledger.snapshot().summary.contains("budget events"))
    }
}
