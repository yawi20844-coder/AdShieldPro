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
 * Every admission carries a monotonically increasing [Decision.token]. Only the START caller owns
 * a slot and may release it. Token-checked release is essential: a query that aged out can finish
 * after a replacement query for the same key was admitted, and a key-only release would silently
 * remove the replacement's slot and corrupt the ceiling.
 *
 * Deliberately clock-free: the caller supplies `nowMs`, so the same inputs always give the same
 * verdict and the rules can be executed in tests.
 */
class QueryDispatcher(
    private val maxInFlight: Int = DEFAULT_MAX_IN_FLIGHT,
    private val duplicateWindowMs: Long = DEFAULT_DUPLICATE_WINDOW_MS,
    private val maxTrackedKeys: Int = DEFAULT_MAX_TRACKED_KEYS
) {

    init {
        require(maxInFlight > 0) { "maxInFlight must be positive" }
        require(duplicateWindowMs > 0L) { "duplicateWindowMs must be positive" }
        require(maxTrackedKeys > 0) { "maxTrackedKeys must be positive" }
    }

    enum class Admission {
        /** Caller may resolve this query now and owns one slot until [release]. */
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
        val inFlight: Int,
        /** Generation of the tracked query; null only for REJECTED. */
        val token: Long? = null
    )

    private data class InFlight(val token: Long, val startedAtMs: Long)

    private val inFlightByKey = LinkedHashMap<String, InFlight>()
    private var inFlightCount = 0
    private var nextToken = 0L

    /** Number of queries currently believed to be running. */
    fun inFlight(nowMs: Long): Int = synchronized(this) {
        evictStaleLocked(nowMs)
        inFlightCount
    }

    /**
     * Asks permission to resolve [key] (typically the cache key: name + qtype + qclass).
     * A caller that receives [Admission.START] must call [release] exactly once with the returned
     * token. JOIN_EXISTING callers do not own a slot and must not release the leader's admission.
     */
    fun admit(key: String, nowMs: Long): Decision = synchronized(this) {
        evictStaleLocked(nowMs)

        val existing = inFlightByKey[key]
        if (existing != null) {
            return Decision(
                Admission.JOIN_EXISTING,
                "an identical query for '$key' started ${nowMs - existing.startedAtMs}ms ago",
                inFlightCount,
                existing.token
            )
        }
        if (inFlightCount >= maxInFlight) {
            return Decision(
                Admission.REJECTED,
                "in-flight limit $maxInFlight reached; answering SERVFAIL so the client retries",
                inFlightCount
            )
        }
        val token = ++nextToken
        inFlightByKey[key] = InFlight(token, nowMs)
        inFlightCount++
        Decision(Admission.START, "admitted", inFlightCount, token)
    }

    /**
     * Releases the slot owned by a START admission. Safe to call more than once, and harmless for
     * an expired/cleared admission, but it can never release a newer admission for the same key.
     */
    fun release(key: String, token: Long?) {
        // Block body, not `= synchronized(this) { ... }`. `return` inside an expression-bodied
        // function without an explicit return type is a Kotlin compile error; Kotlin 2.0's K2
        // frontend tolerated this shape, newer frontends reject it outright. Keeping the block
        // body preserves the exact release semantics and keeps the file buildable on both.
        synchronized(this) {
            val current = inFlightByKey[key] ?: return
            if (token == null || current.token != token) return
            inFlightByKey.remove(key)
            inFlightCount = (inFlightCount - 1).coerceAtLeast(0)
        }
    }

    /** Drops every tracked query, e.g. when the upstream configuration changes. */
    fun clear() {
        synchronized(this) {
            inFlightByKey.clear()
            inFlightCount = 0
        }
    }

    /**
     * Removes entries older than the duplicate window.
     *
     * This is not just housekeeping: a process-level cancellation or OEM bug can otherwise leave a
     * key tracked forever. Ageing entries out bounds that damage to one window. Token-checked
     * release ensures the expired query's later `finally` cannot delete a replacement admission.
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
        // Defensive ceiling. A deliberately smaller key ceiling simply lowers the effective
        // admission limit; either way the map must remain bounded.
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
