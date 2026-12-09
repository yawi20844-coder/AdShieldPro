package com.adshield.pro.core.dns

/**
 * Bounded cache of "which app owns this uid".
 *
 * The DNS hot path asks this for **every packet**. The previous implementation was an unbounded
 * `ConcurrentHashMap` that also cached the *negative* result (an app label that could not be read
 * at that moment). Two consequences, both real:
 *
 *  - **Unbounded growth.** Every uid ever seen stayed for the life of the service.
 *  - **Permanent wrong attribution.** A transient `PackageManager` failure (package being
 *    installed, permission hiccup) was remembered forever, so that app's DNS traffic was
 *    attributed to nobody for the rest of the session.
 *
 * This cache is explicit about the difference between "app has no label" and "we could not find
 * out right now": only a positive answer is stored irrevocably; a miss is remembered briefly so a
 * burst of packets from one uid does not hammer `PackageManager`, then retried.
 */
class UidAttributionCache(
    private val maxEntries: Int = 512,
    private val negativeTtlMs: Long = 10_000L
) {
    private data class Entry(val packageName: String?, val label: String?, val expiresAtMs: Long, val positive: Boolean)

    private val map = object : LinkedHashMap<Int, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Entry>?): Boolean =
            size > maxEntries
    }

    fun size(): Int = synchronized(map) { map.size }

    /** A definite answer, cached for the life of the cache (evicted only by LRU pressure). */
    fun putResolved(uid: Int, packageName: String, label: String, nowMs: Long) {
        synchronized(map) {
            map[uid] = Entry(packageName, label, Long.MAX_VALUE, positive = true)
        }
    }

    /**
     * A lookup that failed to produce a label. Cached briefly **only**: a transient failure must
     * not become this session's permanent answer.
     */
    fun putUnresolved(uid: Int, nowMs: Long) {
        synchronized(map) {
            map[uid] = Entry(null, null, nowMs + negativeTtlMs, positive = false)
        }
    }

    /** Returns the cached package/label pair, or null when absent, expired, or unresolved. */
    fun get(uid: Int, nowMs: Long): Pair<String, String>? {
        synchronized(map) {
            val entry = map[uid] ?: return null
            if (!entry.positive) {
                // Keep the entry as a short-lived negative marker until it expires.
                if (nowMs < entry.expiresAtMs) return null
                map.remove(uid)
                return null
            }
            val pkg = entry.packageName ?: return null
            return pkg to (entry.label ?: pkg)
        }
    }

    /** True when a negative marker is still in force, so the caller should skip PackageManager. */
    fun isKnownUnresolved(uid: Int, nowMs: Long): Boolean = synchronized(map) {
        val entry = map[uid] ?: return false
        !entry.positive && nowMs < entry.expiresAtMs
    }

    fun clear() = synchronized(map) { map.clear() }
}
