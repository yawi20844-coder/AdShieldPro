package com.adshield.pro.core.dns

import java.util.Locale

/**
 * Chooses how many DNS answers to keep in memory (R4-05, Round 4).
 *
 * The cache size is a fixed 1024 entries today. On a 512 MB device that is a meaningful slice of
 * a small heap; on a modern phone it is far below what would help. The policy scales with the heap
 * the process is actually given, and is bounded on both ends so neither extreme is possible.
 */
object CacheCapacityPolicy {

    /** Below this a cache stops paying for itself. */
    const val MIN_ENTRIES = 256
    /** Above this the hit rate stops improving and the memory is better spent elsewhere. */
    const val MAX_ENTRIES = 4_096

    /** Rough retained size of one cached answer, including its key. */
    const val APPROX_BYTES_PER_ENTRY = 1_400L

    /** Fraction of the heap the DNS cache may occupy. */
    const val HEAP_FRACTION = 0.02

    fun entriesForHeap(maxHeapBytes: Long): Int {
        if (maxHeapBytes <= 0L) return MIN_ENTRIES
        val budget = (maxHeapBytes * HEAP_FRACTION).toLong()
        val entries = (budget / APPROX_BYTES_PER_ENTRY).toInt()
        return entries.coerceIn(MIN_ENTRIES, MAX_ENTRIES)
    }

    fun entriesForRuntime(): Int = entriesForHeap(Runtime.getRuntime().maxMemory())

    /** User-facing explanation; useful in diagnostics and in the settings copy. */
    fun describe(entries: Int, maxHeapBytes: Long = Runtime.getRuntime().maxMemory()): String = String.format(
        Locale.ROOT,
        "Keeping up to %d DNS answers (%d MB of a %d MB heap).",
        entries.coerceIn(MIN_ENTRIES, MAX_ENTRIES),
        entries.coerceIn(MIN_ENTRIES, MAX_ENTRIES) * APPROX_BYTES_PER_ENTRY / (1024 * 1024),
        maxHeapBytes / (1024 * 1024),
    )
}
