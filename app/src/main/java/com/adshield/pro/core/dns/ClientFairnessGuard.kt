package com.adshield.pro.core.dns

/**
 * Per-client fairness for DNS admission (finding F-01).
 *
 * The existing [QueryDispatcher] enforces a *global* in-flight ceiling. That protects the process,
 * but it is not fair: the ceiling is a shared resource, so one client that opens a hundred lookups
 * — a retry storm, a freshly installed app doing its first-run sync, or a malicious app on the same
 * device — can hold every slot. Every other app then receives SERVFAIL for its own lookups, which
 * on a phone means "the network is broken" for the user, caused by an unrelated app.
 *
 * This guard adds the missing dimension without touching the packet path, the cache or the
 * resolver: it decides whether a client may take one more slot *given the other clients that are
 * already present*.
 *
 * Three rules, each chosen for a failure mode seen in DNS proxies:
 *
 *  1. **A soft per-client cap.** No client holds more than [perClientCap] slots while it is the only
 *     one asking. A single app legitimately parallelises page loads, so the cap cannot be 1.
 *  2. **Reserved capacity.** A client may only exceed the soft cap while there is still free
 *     capacity above [reservedSlots]. The reserve is what guarantees that a newcomer always has a
 *     route to an answer when one noisy app is running.
 *  3. **Token-checked release.** Slots are owned by a generation token, exactly like
 *     [QueryDispatcher]: a query that aged out can complete after a replacement was admitted, and a
 *     key-only release would free the replacement's slot and corrupt both ceilings.
 *
 * Deliberately clock-free and allocation-light: the caller supplies `nowMs`, keys are interned by
 * the caller (package name or client address), and a caller that stops calling [release] cannot
 * grow the map without bound — stale entries are evicted on admission after [idleEvictionMs].
 *
 * Nothing here answers DNS. A rejected caller must still produce a normal DNS response (SERVFAIL),
 * never a dropped packet: a dropped packet makes a client wait out its timeout, while SERVFAIL
 * makes it retry sensibly elsewhere.
 */
class ClientFairnessGuard(
    private val maxInFlight: Int = DEFAULT_MAX_IN_FLIGHT,
    private val perClientCap: Int = defaultPerClientCap(DEFAULT_MAX_IN_FLIGHT),
    private val reservedSlots: Int = defaultReservedSlots(DEFAULT_MAX_IN_FLIGHT),
    private val idleEvictionMs: Long = DEFAULT_IDLE_EVICTION_MS,
    private val maxTrackedClients: Int = DEFAULT_MAX_TRACKED_CLIENTS
) {

    init {
        require(maxInFlight > 0) { "maxInFlight must be positive" }
        require(perClientCap > 0) { "perClientCap must be positive" }
        require(reservedSlots >= 0) { "reservedSlots must not be negative" }
        require(reservedSlots < maxInFlight) {
            "reservedSlots ($reservedSlots) must leave room under maxInFlight ($maxInFlight)"
        }
        require(idleEvictionMs > 0L) { "idleEvictionMs must be positive" }
        require(maxTrackedClients > 0) { "maxTrackedClients must be positive" }
    }

    enum class Admission {
        /** The client may take a slot now and must call [release] with the returned token. */
        ALLOW,

        /** This client already holds [perClientCap] slots and cannot take another right now. */
        CLIENT_SATURATED,

        /** The global ceiling is reached and the reserve is not available to this client. */
        GLOBAL_SATURATED
    }

    data class Decision(
        val admission: Admission,
        val reason: String,
        val clientInFlight: Int,
        val totalInFlight: Int,
        /** Generation of the granted slot; null when nothing was granted. */
        val token: Long? = null
    )

    private data class Slot(val token: Long, val grantedAtMs: Long)

    private class ClientState {
        val slots = LinkedHashMap<Long, Slot>()
        var lastSeenMs: Long = 0L
        var rejections: Long = 0L
    }

    private val clients = LinkedHashMap<String, ClientState>()
    private var totalInFlight = 0
    private var nextToken = 0L

    /** Slots currently granted across all clients. */
    fun inFlight(nowMs: Long): Int = synchronized(this) {
        evictIdleLocked(nowMs)
        totalInFlight
    }

    /** Slots currently granted to one client. */
    fun inFlightFor(clientKey: String, nowMs: Long): Int = synchronized(this) {
        evictIdleLocked(nowMs)
        clients[clientKey]?.slots?.size ?: 0
    }

    /** Rejections accumulated for a client, for the diagnostics screen. Never throws. */
    fun rejectionsFor(clientKey: String): Long = synchronized(this) {
        clients[clientKey]?.rejections ?: 0L
    }

    /**
     * Asks whether [clientKey] may resolve one more name.
     *
     * @param clientKey stable identity of the asker (package name, or client address when the
     *        package is unknown). Blank keys are refused rather than pooled under one bucket, since
     *        pooling unknowns would recreate the starvation this class exists to prevent.
     */
    fun admit(clientKey: String, nowMs: Long): Decision = synchronized(this) {
        if (clientKey.isBlank()) {
            return Decision(
                Admission.CLIENT_SATURATED,
                "no client identity available; refusing rather than sharing one bucket across callers",
                clientInFlight = 0,
                totalInFlight = totalInFlight
            )
        }
        evictIdleLocked(nowMs)
        val state = clients.getOrPut(clientKey) { ClientState() }
        state.lastSeenMs = nowMs
        val clientInFlight = state.slots.size

        if (totalInFlight >= maxInFlight) {
            state.rejections++
            return Decision(
                Admission.GLOBAL_SATURATED,
                "global ceiling $maxInFlight reached; answer SERVFAIL so the client retries",
                clientInFlight,
                totalInFlight
            )
        }

        if (clientInFlight >= perClientCap) {
            val freeAboveReserve = (maxInFlight - totalInFlight) - reservedSlots
            // Exceeding the soft cap is allowed while a reserve still exists for others; that is
            // what turns a hard per-client limit into fairness instead of a second ceiling.
            if (freeAboveReserve <= 0) {
                state.rejections++
                return Decision(
                    Admission.CLIENT_SATURATED,
                    "'$clientKey' holds $clientInFlight of a $perClientCap soft cap and only " +
                        "$freeAboveReserve slot(s) remain above the $reservedSlots-slot reserve",
                    clientInFlight,
                    totalInFlight
                )
            }
        }

        val token = ++nextToken
        state.slots[token] = Slot(token, nowMs)
        totalInFlight++
        Decision(
            Admission.ALLOW,
            "'$clientKey' granted slot $token ($clientInFlight/$perClientCap, total $totalInFlight/$maxInFlight)",
            clientInFlight + 1,
            totalInFlight,
            token
        )
    }

    /**
     * Releases one slot owned by [clientKey].
     *
     * Safe to call twice, safe after eviction, and safe with a stale token: a stale token belongs to
     * a query that already aged out and was reclaimed, so releasing it must not decrement the total
     * a second time.
     *
     * @return true when a slot was actually released
     */
    fun release(clientKey: String, token: Long?): Boolean = synchronized(this) {
        if (token == null) return false
        val state = clients[clientKey] ?: return false
        if (state.slots.remove(token) == null) return false
        totalInFlight = (totalInFlight - 1).coerceAtLeast(0)
        if (state.slots.isEmpty()) clients.remove(clientKey)
        true
    }

    /** Drops every slot, e.g. when the tunnel is torn down or the upstream configuration changes. */
    fun clear() = synchronized(this) {
        clients.clear()
        totalInFlight = 0
    }

    /**
     * Snapshot for the diagnostics screen: busiest clients first.
     * Returns `packageOrAddress to inFlight` without exposing anything the caller did not supply.
     */
    fun busiestClients(nowMs: Long, limit: Int = 5): List<Pair<String, Int>> = synchronized(this) {
        evictIdleLocked(nowMs)
        clients.entries
            .sortedWith(compareByDescending<Map.Entry<String, ClientState>> { it.value.slots.size }
                .thenBy { it.key })
            .take(limit.coerceAtLeast(1))
            .map { it.key to it.value.slots.size }
    }

    private fun evictIdleLocked(nowMs: Long) {
        if (clients.isEmpty()) return
        val iterator = clients.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val state = entry.value
            // Only clients holding nothing can be forgotten; an idle client with live slots is the
            // definition of a leaked slot and must still be released by its owner.
            if (state.slots.isEmpty() && nowMs - state.lastSeenMs > idleEvictionMs) {
                iterator.remove()
            }
        }
        if (clients.size <= maxTrackedClients) return
        // Bound the map even if many distinct identities appear: drop the oldest idle entries.
        val idle = clients.entries.filter { it.value.slots.isEmpty() }
            .sortedBy { it.value.lastSeenMs }
        val excess = clients.size - maxTrackedClients
        idle.take(excess).forEach { clients.remove(it.key) }
    }

    companion object {
        const val DEFAULT_MAX_IN_FLIGHT = 96

        /** A quarter of the ceiling: enough for a browser's parallel lookups, far from all of it. */
        fun defaultPerClientCap(maxInFlight: Int): Int = (maxInFlight / 4).coerceAtLeast(2)

        /** A quarter of the ceiling is held back so a newcomer always has a route to an answer. */
        fun defaultReservedSlots(maxInFlight: Int): Int = (maxInFlight / 4).coerceAtLeast(1)

        const val DEFAULT_IDLE_EVICTION_MS = 60_000L
        const val DEFAULT_MAX_TRACKED_CLIENTS = 128
    }
}
