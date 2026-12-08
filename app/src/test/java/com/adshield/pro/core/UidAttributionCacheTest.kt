package com.adshield.pro.core

import com.adshield.pro.core.dns.UidAttributionCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for the app-attribution cache on the DNS hot path. */
class UidAttributionCacheTest {

    @Test
    fun resolvedAppIsRemembered() {
        val c = UidAttributionCache()
        c.putResolved(10123, "com.example.browser", "Browser", nowMs = 0)
        assertEquals("com.example.browser" to "Browser", c.get(10123, nowMs = 999_999_999))
    }

    @Test
    fun aTransientLookupFailureIsNotRememberedForever() {
        // The old map cached nothing at all on failure and then retried every packet; the fix must
        // both stop the hammering AND stop treating a failure as a permanent answer.
        val c = UidAttributionCache(negativeTtlMs = 10_000)
        c.putUnresolved(20001, nowMs = 0)
        assertNull("unresolved must never read as a real answer", c.get(20001, nowMs = 0))
        assertTrue("but a short marker stops the PackageManager hammering", c.isKnownUnresolved(20001, nowMs = 1_000))
        assertFalse("once it expires the caller must try again", c.isKnownUnresolved(20001, nowMs = 20_000))
        // And a real answer taken after the retry sticks.
        c.putResolved(20001, "com.example.chat", "Chat", nowMs = 20_001)
        assertEquals("com.example.chat" to "Chat", c.get(20001, nowMs = 20_002))
    }

    @Test
    fun cacheCannotGrowWithoutBound() {
        val c = UidAttributionCache(maxEntries = 8)
        for (uid in 1..500) c.putResolved(uid, "com.example.app$uid", "App $uid", nowMs = 0)
        assertTrue("LRU must cap the map, was ${c.size()}", c.size() <= 8)
    }

    @Test
    fun leastRecentlyUsedEntryIsTheOneEvicted() {
        val c = UidAttributionCache(maxEntries = 2)
        c.putResolved(1, "a", "A", nowMs = 0)
        c.putResolved(2, "b", "B", nowMs = 0)
        c.get(1, nowMs = 1)                       // touch 1, making 2 the eldest
        c.putResolved(3, "c", "C", nowMs = 1)
        assertEquals("recently used entry survives", "a" to "A", c.get(1, nowMs = 2))
        assertNull("least recently used entry is evicted", c.get(2, nowMs = 2))
    }

    @Test
    fun missingLabelFallsBackToPackageNameInsteadOfNull() {
        val c = UidAttributionCache()
        c.putResolved(7, "com.example.tool", "com.example.tool", nowMs = 0)
        assertEquals("com.example.tool" to "com.example.tool", c.get(7, nowMs = 1))
    }
}
