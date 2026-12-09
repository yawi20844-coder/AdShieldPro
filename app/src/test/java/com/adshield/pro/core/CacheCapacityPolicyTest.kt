package com.adshield.pro.core

import com.adshield.pro.core.dns.CacheCapacityPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** R4-05 - cache size scales with the heap the process actually has, inside fixed bounds. */
class CacheCapacityPolicyTest {

    @Test
    fun smallHeapGetsTheFloor() {
        assertEquals(CacheCapacityPolicy.MIN_ENTRIES, CacheCapacityPolicy.entriesForHeap(40L * 1024 * 1024))
    }

    @Test
    fun largeHeapIsCapped() {
        assertEquals(CacheCapacityPolicy.MAX_ENTRIES, CacheCapacityPolicy.entriesForHeap(8L * 1024 * 1024 * 1024))
    }

    @Test
    fun midRangeHeapScales() {
        val entries = CacheCapacityPolicy.entriesForHeap(512L * 1024 * 1024)
        assertTrue("was $entries", entries > CacheCapacityPolicy.MIN_ENTRIES)
        assertTrue(entries < CacheCapacityPolicy.MAX_ENTRIES)
    }

    @Test
    fun neverOutsideBounds() {
        for (heap in listOf(0L, 1L, 16L * 1024 * 1024, 256L * 1024 * 1024, Long.MAX_VALUE)) {
            val entries = CacheCapacityPolicy.entriesForHeap(heap)
            assertTrue(entries in CacheCapacityPolicy.MIN_ENTRIES..CacheCapacityPolicy.MAX_ENTRIES)
        }
    }

    @Test
    fun descriptionIsHumanReadable() {
        val text = CacheCapacityPolicy.describe(1024, 256L * 1024 * 1024)
        assertTrue(text.contains("1024"))
        assertTrue(text.contains("MB"))
    }
}
