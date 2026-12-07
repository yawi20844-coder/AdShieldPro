package com.adshield.pro.core

import com.adshield.pro.core.dns.SettingsMemo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression tests for the DNS hot-path settings cache.
 *
 * The bug: `settingsFlow.first()` ran twice per DNS query (once in the service, once in
 * recordDnsQueryEvent). Each call decodes every preference in the app. At realistic query rates
 * that is a permanent decode loop on the path that is supposed to be fast.
 */
class SettingsMemoTest {

    @Test
    fun repeatedQueriesWithinTheWindowDoNotReload() = runBlocking {
        val memo = SettingsMemo<String>(ttlMs = 2_000)
        var calls = 0
        repeat(50) { i ->
            val v = memo.getOrLoad(nowMs = i.toLong()) { calls++; "mode-STANDARD" }
            assertEquals("mode-STANDARD", v)
        }
        assertEquals("50 queries must cost one load, not 100", 1, calls)
        assertEquals(1L, memo.loadCount())
    }

    @Test
    fun anExpiredEntryIsReloaded() = runBlocking {
        val memo = SettingsMemo<String>(ttlMs = 1_000)
        var calls = 0
        memo.getOrLoad(nowMs = 0) { calls++; "old" }
        val fresh = memo.getOrLoad(nowMs = 1_500) { calls++; "new" }
        assertEquals("new", fresh)
        assertEquals(2, calls)
    }

    @Test
    fun aWriteInvalidatesImmediately() = runBlocking {
        // The user flips protection mode; the very next query must see it, not a stale mode.
        val memo = SettingsMemo<String>(ttlMs = 60_000)
        memo.getOrLoad(nowMs = 0) { "STANDARD" }
        memo.invalidate()
        val afterWrite = memo.getOrLoad(nowMs = 10) { "AGGRESSIVE" }
        assertEquals("AGGRESSIVE", afterWrite)
    }

    @Test
    fun aClockGoingBackwardsDoesNotServeAFutureEntryForever() = runBlocking {
        val memo = SettingsMemo<String>(ttlMs = 1_000)
        memo.getOrLoad(nowMs = 5_000) { "first" }
        // Wall clock jumps back (NTP correction, timezone change): must not treat the entry as
        // valid for the next 4 seconds of skew.
        val v = memo.getOrLoad(nowMs = 100) { "second" }
        assertEquals("second", v)
    }

    @Test
    fun peekNeverLoads() {
        val memo = SettingsMemo<String>(ttlMs = 1_000)
        assertNull(memo.peek(nowMs = 0))
        assertEquals("no load may happen without a caller asking for one", 0L, memo.loadCount())
    }
}
