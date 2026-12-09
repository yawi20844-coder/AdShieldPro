package com.adshield.pro.core.lists

import java.util.Locale

/**
 * Caps how much of one list the device will hold (R5-07, Round 5).
 *
 * A hostile or misconfigured source can ship millions of entries; the parser then either exhausts
 * the heap or the app spends minutes on a list nobody asked for. The budget scales with the heap
 * and is reported as truncation rather than silently dropping the tail.
 */
object SourceParseBudget {

    const val MIN_ENTRIES = 5_000
    const val MAX_ENTRIES = 150_000
    /** Rough retained size of one rule, including its pattern and attribution. */
    const val APPROX_BYTES_PER_ENTRY = 120L

    fun entriesForHeap(maxHeapBytes: Long): Int {
        if (maxHeapBytes <= 0L) return MIN_ENTRIES
        val budget = (maxHeapBytes * 0.05).toLong() // 5% of the heap across all sources
        val entries = (budget / APPROX_BYTES_PER_ENTRY).toInt()
        return entries.coerceIn(MIN_ENTRIES, MAX_ENTRIES)
    }

    /** @return how many entries to keep, and whether the source was truncated */
    fun apply(entryCount: Int, maxHeapBytes: Long): Pair<Int, Boolean> {
        val limit = entriesForHeap(maxHeapBytes)
        val safe = entryCount.coerceAtLeast(0)
        return if (safe <= limit) safe to false else limit to true
    }

    fun describe(limit: Int): String = String.format(
        Locale.ROOT,
        "Each source is capped at %d entries to keep memory predictable.",
        limit.coerceIn(MIN_ENTRIES, MAX_ENTRIES),
    )
}
