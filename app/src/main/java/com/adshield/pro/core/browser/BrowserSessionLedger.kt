package com.adshield.pro.core.browser

/**
 * Bounded per-site counters for the browser's own report (R6-05, Round 6).
 *
 * The screen only had session totals, so "what did it block on this page?" was unanswerable. This
 * keeps counts per host, capped so a tab left open for hours cannot grow without limit, and drops
 * the least recently seen host first - a browsing-log-shaped structure with a hard size.
 */
class BrowserSessionLedger(private val capacity: Int = DEFAULT_CAPACITY) {

    data class SiteStats(val host: String, val blocked: Int, val popups: Int, val trackersStripped: Int)

    private val entries = object : LinkedHashMap<String, IntArray>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>?): Boolean =
            size > capacity
    }

    fun recordBlocked(host: String) = bump(host, 0)
    fun recordPopup(host: String) = bump(host, 1)
    fun recordStripped(host: String) = bump(host, 2)

    private fun bump(host: String, index: Int) {
        val key = host.trim().lowercase().trimEnd('.')
        if (key.isEmpty()) return
        val row = entries.getOrPut(key) { IntArray(3) }
        row[index] = row[index] + 1
    }

    fun statsFor(host: String): SiteStats? {
        val key = host.trim().lowercase().trimEnd('.')
        val row = entries[key] ?: return null
        return SiteStats(key, row[0], row[1], row[2])
    }

    fun topSites(limit: Int = 10): List<SiteStats> = entries.entries
        .map { (host, row) -> SiteStats(host, row[0], row[1], row[2]) }
        .sortedWith(compareByDescending<SiteStats> { it.blocked + it.popups }.thenBy { it.host })
        .take(limit.coerceAtLeast(0))

    fun totals(): SiteStats = entries.values.fold(SiteStats("", 0, 0, 0)) { acc, row ->
        SiteStats("", acc.blocked + row[0], acc.popups + row[1], acc.trackersStripped + row[2])
    }

    fun trackedHosts(): Int = entries.size

    fun clear() = entries.clear()

    companion object {
        const val DEFAULT_CAPACITY = 200
    }
}
