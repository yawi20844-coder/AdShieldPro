package com.adshield.pro.core.dns

/**
 * Per-upstream circuit breaker (R04-F03).
 *
 * The problem this solves is measurable: when a DoH or DoT endpoint is unreachable, every single
 * query pays the full timeout before failing closed. A page load generates dozens of lookups, so one
 * dead resolver turns into tens of seconds of stalls, hot CPU and a flat battery — for a failure the
 * app already knows about after the second attempt.
 *
 * This class remembers that an upstream is failing and stops calling it until it is worth trying
 * again:
 *
 *  - **Closed** — normal operation. `[recordSuccess]` keeps it closed.
 *  - **Open** — after [failureThreshold] consecutive failures. Requests are refused locally
 *    ("short-circuited") until [coolDownMs] has elapsed.
 *  - **Half-open** — after the cool-down, exactly **one** probe is allowed. Success closes the
 *    breaker; failure re-opens it for another full cool-down.
 *
 * Two rules make this safe in a DNS product:
 *
 *  1. **It never selects a protocol.** The breaker only says "do not call this upstream now". The
 *     caller's existing fail-closed behaviour — SERVFAIL for an encrypted upstream — is unchanged.
 *     There is deliberately no method here that returns a fallback resolver, because a convenience
 *     method like that is how a plaintext fallback quietly appears in a later refactor.
 *  2. **It is per upstream, keyed by an opaque id.** One broken provider must not block a working
 *     second one.
 *
 * Clock-free: the caller supplies `nowMs`, so every transition is deterministic and testable.
 */
class UpstreamCircuitBreaker(
    private val failureThreshold: Int = DEFAULT_FAILURE_THRESHOLD,
    private val coolDownMs: Long = DEFAULT_COOL_DOWN_MS,
    private val maxTrackedUpstreams: Int = DEFAULT_MAX_TRACKED_UPSTREAMS
) {

    init {
        require(failureThreshold > 0) { "failureThreshold must be positive" }
        require(coolDownMs > 0L) { "coolDownMs must be positive" }
        require(maxTrackedUpstreams > 0) { "maxTrackedUpstreams must be positive" }
    }

    enum class State {
        /** Upstream may be called. */
        CLOSED,

        /** Upstream is believed down; do not call it until the cool-down expires. */
        OPEN,

        /** A single probe is allowed to decide whether the upstream has recovered. */
        HALF_OPEN
    }

    enum class Verdict {
        /** Call the upstream. */
        ALLOW,

        /** Do not call it; the caller must apply its normal failure behaviour (SERVFAIL). */
        SHORT_CIRCUIT,

        /**
         * This caller owns the single half-open probe. Only one probe may be outstanding; other
         * callers are short-circuited until it resolves. The caller **must** report the outcome.
         */
        PROBE
    }

    data class Decision(
        val verdict: Verdict,
        val state: State,
        val consecutiveFailures: Int,
        val reason: String
    )

    private class Entry {
        var consecutiveFailures: Int = 0
        var openedAtMs: Long = 0L
        var state: State = State.CLOSED
        var probeOutstanding: Boolean = false
    }

    private val entries = LinkedHashMap<String, Entry>()

    fun state(upstreamId: String, nowMs: Long): State = synchronized(this) {
        val entry = entries[upstreamId] ?: return State.CLOSED
        refreshLocked(entry, nowMs)
        entry.state
    }

    fun consecutiveFailures(upstreamId: String): Int = synchronized(this) {
        entries[upstreamId]?.consecutiveFailures ?: 0
    }

    /**
     * Asks whether [upstreamId] may be called now.
     *
     * A [Verdict.PROBE] grant is exclusive: it sets an outstanding-probe flag that only
     * [recordSuccess] or [recordFailure] clears. If the probing caller disappears without reporting,
     * [releaseProbe] must be used so the breaker does not stay stuck.
     */
    fun permit(upstreamId: String, nowMs: Long): Decision = synchronized(this) {
        val entry = entries.getOrPut(upstreamId) { Entry() }
        refreshLocked(entry, nowMs)
        trimLocked(excludeId = upstreamId)

        when (entry.state) {
            State.CLOSED -> Decision(
                Verdict.ALLOW,
                State.CLOSED,
                entry.consecutiveFailures,
                "upstream healthy"
            )

            State.OPEN -> Decision(
                Verdict.SHORT_CIRCUIT,
                State.OPEN,
                entry.consecutiveFailures,
                "upstream failed ${entry.consecutiveFailures} times; cooling down for another " +
                    "${(coolDownMs - (nowMs - entry.openedAtMs)).coerceAtLeast(0L)}ms"
            )

            State.HALF_OPEN -> {
                if (entry.probeOutstanding) {
                    Decision(
                        Verdict.SHORT_CIRCUIT,
                        State.HALF_OPEN,
                        entry.consecutiveFailures,
                        "a recovery probe is already in flight"
                    )
                } else {
                    entry.probeOutstanding = true
                    Decision(
                        Verdict.PROBE,
                        State.HALF_OPEN,
                        entry.consecutiveFailures,
                        "cool-down elapsed; allowing one probe"
                    )
                }
            }
        }
    }

    /** Records a successful exchange: closes the breaker and clears the failure count. */
    fun recordSuccess(upstreamId: String): Decision = synchronized(this) {
        val entry = entries[upstreamId]
        if (entry == null) {
            return Decision(Verdict.ALLOW, State.CLOSED, 0, "upstream healthy")
        }
        val wasRecovering = entry.state != State.CLOSED
        entry.consecutiveFailures = 0
        entry.state = State.CLOSED
        entry.probeOutstanding = false
        Decision(
            Verdict.ALLOW,
            State.CLOSED,
            0,
            if (wasRecovering) "upstream recovered; breaker closed" else "upstream healthy"
        )
    }

    /** Records a failed exchange and advances the breaker state. */
    fun recordFailure(upstreamId: String, nowMs: Long): Decision = synchronized(this) {
        val entry = entries.getOrPut(upstreamId) { Entry() }
        refreshLocked(entry, nowMs)
        trimLocked(excludeId = upstreamId)
        entry.consecutiveFailures++
        entry.probeOutstanding = false
        if (entry.state == State.HALF_OPEN || entry.consecutiveFailures >= failureThreshold) {
            entry.state = State.OPEN
            entry.openedAtMs = nowMs
            Decision(
                Verdict.SHORT_CIRCUIT,
                State.OPEN,
                entry.consecutiveFailures,
                "upstream failed ${entry.consecutiveFailures} times; short-circuiting for ${coolDownMs}ms"
            )
        } else {
            Decision(
                Verdict.ALLOW,
                State.CLOSED,
                entry.consecutiveFailures,
                "failure ${entry.consecutiveFailures}/$failureThreshold recorded"
            )
        }
    }

    /**
     * Clears an outstanding probe without recording an outcome, for a caller that was cancelled.
     * Safe when no probe is outstanding.
     */
    fun releaseProbe(upstreamId: String) = synchronized(this) {
        entries[upstreamId]?.probeOutstanding = false
    }

    /** Snapshot for diagnostics: upstream id → state. Opaque ids only. */
    fun snapshot(nowMs: Long): Map<String, State> = synchronized(this) {
        entries.entries.associate { (id, entry) ->
            refreshLocked(entry, nowMs)
            id to entry.state
        }
    }

    fun clear() = synchronized(this) {
        entries.clear()
    }

    private fun refreshLocked(entry: Entry, nowMs: Long) {
        if (entry.state == State.OPEN && nowMs - entry.openedAtMs >= coolDownMs) {
            entry.state = State.HALF_OPEN
            entry.probeOutstanding = false
        }
    }

    /**
     * Bounds the map so a caller that invents new upstream ids cannot grow memory without limit.
     */
    private fun trimLocked(excludeId: String) {
        if (entries.size <= maxTrackedUpstreams) return
        // Prefer forgetting a healthy upstream: its state carries no information worth keeping.
        val healthy = entries.entries.firstOrNull { it.key != excludeId && it.value.state == State.CLOSED }
        if (healthy != null) {
            entries.remove(healthy.key)
            return
        }
        // Fall back to the oldest non-excluded entry. The hard cap must win over evidence retention,
        // otherwise a caller that invents upstream ids could grow this map without limit; losing the
        // oldest breaker state at worst costs one extra timeout.
        val oldest = entries.keys.firstOrNull { it != excludeId }
        if (oldest != null) entries.remove(oldest)
    }

    companion object {
        /** Two failures in a row is enough evidence to stop paying full timeouts. */
        const val DEFAULT_FAILURE_THRESHOLD = 2

        /** 30 s: long enough to stop a stall storm, short enough to recover promptly. */
        const val DEFAULT_COOL_DOWN_MS = 30_000L

        const val DEFAULT_MAX_TRACKED_UPSTREAMS = 8
    }
}
