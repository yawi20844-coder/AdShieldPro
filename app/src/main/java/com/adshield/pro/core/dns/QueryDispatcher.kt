package com.adshield.pro.core.dns

/**
 * Admission control for the DNS hot path.
 *
 * The packet loop used to `launch` one coroutine per packet with no bound at all. A DNS server
 * that stops answering does not make a broken phone produce *fewer* packets - it makes it produce
 * more, because every failed lookup is retried. Each of those coroutines then blocked on a socket
 * for up to 2.5s (3.0s over TCP, 3.5s over DoT) while the whole budget was two servers times an
 * EDNS retry, so one stalled upstream put hundreds of blocked threads behind a 64-thread
 * `Dispatchers.IO` pool. Latency for every unrelated app climbs, and the queue never drains
 * because new lookups arrive faster than the dead ones time out.
 *
 * Two rules fix that, and both are testable without Android:
 *
 *  1. **A ceiling.** At most [maxInFlight] queries run at once. Beyond that the caller gets
 *     REJECTED and must answer SERVFAIL immediately, which is a *correct* DNS answer that a client
 *     retries normally - very different from a packet silently dropped into a queue.
 *  2. **One query per name at a time.** `ads.example.com` is often asked by several apps at once,
 *     and a page load repeats the same names for every subresource. Running those concurrently
 *     multiplies upstream traffic for identical answers. A duplicate inside the window is told to
 *     wait for the owner rather than start a second lookup.
 *
 * Deliberately clock-free: the caller supplies `nowMs`, so the same inputs always give the same
 * verdict and the rules can be executed in tests.
 */
class QueryDispatcher(
    private val maxInFlight: Int = DEFAULT_MAX_IN_FLIGHT,
    private val duplicateWindowMs: Long = DEFAULT_DUPLICATE_WINDOW_MS,
    private val maxTrackedKeys: Int = DEFAULT_MAX_TRACKED_KEYS
) {

    enum class Admission {
        /** Caller may resolve this query now. */
        START,

        /** An identical query is already in flight; wait for it instead of duplicating it. */
        JOIN_EXISTING,

        /**
         * Too many queries are already in flight. The caller must answer SERVFAIL immediately.
         * Never silently drop the packet: a client that receives SERVFAIL retries, a client whose
         * packet vanished waits out its own timeout.
         */
        REJECTED
    }

    data class Decision(
        val admission: Admission,
        val reason: String,
        val inFlight: Int
    )

    private data class InFlight(val startedAtMs: Long)

    private val inFlightByKey = LinkedHashMap<String, InFlight>()
    private var inFlightCount = 0

    /** Number of queries currently believed to be running. */
    fun inFlight(nowMs: Long): Int = synchronized(this) {
        evictStaleLocked(nowMs)
        inFlightCount
    }

    /**
     * Asks permission to resolve [key] (typically the cache key: name + qtype + qclass).
     * A caller that receives [Admission.START] or [Admission.JOIN_EXISTING] must call [release]
     * exactly once when it is done, or the slot leaks.
     */
    fun admit(key: String, nowMs: Long): Decision = synchronized(this) {
        evictStaleLocked(nowMs)

        val existing = inFlightByKey[key]
        if (existing != null) {
            return Decision(
                Admission.JOIN_EXISTING,
                "an identical query for '$key' started ${nowMs - existing.startedAtMs}ms ago",
                inFlightCount
            )
        }
        if (inFlightCount >= maxInFlight) {
            return Decision(
                Admission.REJECTED,
                "in-flight limit $maxInFlight reached; answering SERVFAIL so the client retries",
                inFlightCount
            )
        }
        inFlightByKey[key] = InFlight(nowMs)
        inFlightCount++
        Decision(Admission.START, "admitted", inFlightCount)
    }

    /**
     * Releases a slot. Safe to call for a key that was never admitted or already released, because
     * the resolve path has several early returns and a leaked slot would slowly close the service.
     */
    fun release(key: String) = synchronized(this) {
        if (inFlightByKey.remove(key) != null) {
            inFlightCount = (inFlightCount - 1).coerceAtLeast(0)
        }
    }

    /** Drops every tracked query, e.g. when the upstream configuration changes. */
    fun clear() = synchronized(this) {
        inFlightByKey.clear()
        inFlightCount = 0
    }

    /**
     * Removes entries older than the duplicate window.
     *
     * This is not just housekeeping: `release` is skipped if a coroutine is cancelled between the
     * upstream call and its `finally`, and a stuck key would otherwise make every later query for
     * that name "join" a lookup that no longer exists. Ageing them out bounds that damage to one
     * window instead of the life of the process.
     */
    private fun evictStaleLocked(nowMs: Long) {
        if (inFlightByKey.isEmpty()) return
        val iterator = inFlightByKey.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMs - entry.value.startedAtMs >= duplicateWindowMs) {
                iterator.remove()
                inFlightCount = (inFlightCount - 1).coerceAtLeast(0)
            }
        }
        // Absolute ceiling on tracked keys so a flood of distinct names cannot grow the map
        // without bound. Oldest first, since LinkedHashMap preserves insertion order.
        while (inFlightByKey.size > maxTrackedKeys) {
            val oldest = inFlightByKey.keys.iterator().next()
            inFlightByKey.remove(oldest)
            inFlightCount = (inFlightCount - 1).coerceAtLeast(0)
        }
    }

    companion object {
        /**
         * Sized to the upstream timeout budget rather than to a thread count: with a 2.5s UDP
         * timeout, 64 concurrent queries means even a fully stalled upstream drains in ~2.5s
         * instead of unboundedly. Well past what a phone needs for real browsing.
         */
        const val DEFAULT_MAX_IN_FLIGHT = 64

        /** Long enough to collapse a page load's repeated lookups, short enough to recover. */
        const val DEFAULT_DUPLICATE_WINDOW_MS = 3_000L

        const val DEFAULT_MAX_TRACKED_KEYS = 512
    }
}
