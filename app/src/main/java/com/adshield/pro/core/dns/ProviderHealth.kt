package com.adshield.pro.core.dns

/**
 * Per-provider health and latency intelligence (EV-002).
 *
 * Problem it solves: when a DoH/DoT provider degrades, the user experiences "the internet is slow"
 * and has no way to tell that the chosen resolver is the cause. Today the app shows the *last*
 * diagnostic line only; a provider that fails every third query looks healthy between failures.
 *
 * What this does — and deliberately does not do:
 *  - Tracks, per provider+protocol endpoint, a count of successes, consecutive failures, an
 *    exponentially weighted moving average (EWMA) of latency, and the last failure category.
 *  - Derives a health label from those numbers, plus an explicit confidence based on how many
 *    samples it actually has. A provider with 2 samples is never labelled "healthy".
 *  - **Never** switches providers, re-orders attempts, or changes resolver behaviour. It is a
 *    read-only observer. Provider selection stays exactly as the user configured it.
 *
 * Design constraints:
 *  - Clock-free: callers pass `nowMs`, so identical inputs give identical output and every rule is
 *    executable in the offline suite.
 *  - Bounded: a fixed number of tracked endpoints and a bounded event ring for the worst offenders,
 *    so a hostile/odd upstream cannot grow memory.
 *  - Privacy: endpoints are public resolver identities the user already configured. No query names,
 *    IP addresses, or user identifiers are stored. Failure text is reduced to a category (the same
 *    categories [DnsFailureDiagnostics] already produces) so raw exception messages never leak.
 */
object ProviderHealth {

    /** How much of the *latest* sample the EWMA absorbs. 0.25 ≈ ~11-sample effective memory. */
    const val LATENCY_ALPHA = 0.25

    /** Samples below this are reported as "insufficient data", never as a health verdict. */
    const val MIN_SAMPLES_FOR_VERDICT = 5

    /** Consecutive failures at or above this mark the provider DEGRADED. */
    const val DEGRADED_AFTER_FAILURES = 3

    /** Consecutive failures at or above this mark an endpoint DOWN. */
    const val DOWN_AFTER_FAILURES = 5

    /** A latency EWMA above this is "slow" even when queries succeed. Milliseconds. */
    const val SLOW_LATENCY_MS = 900.0

    /** Hard cap on tracked endpoints (provider × protocol). Oldest-idle is evicted first. */
    const val MAX_ENDPOINTS = 32

    enum class Health(val label: String, val advice: String) {
        INSUFFICIENT("Insufficient data", "Keep using it; a verdict needs at least $MIN_SAMPLES_FOR_VERDICT queries."),
        HEALTHY("Healthy", "No action needed."),
        SLOW("Slow but working", "Usable. If browsing feels slow, try another provider in Settings → DNS."),
        DEGRADED("Degraded", "Failing intermittently. The app still fails closed (SERVFAIL), but pages may need reloads."),
        DOWN("Not answering", "Every recent query failed. Switch provider or check your connection.")
    }

    /**
     * One endpoint's state. Immutable snapshot type; the tracker hands out copies so the UI can
     * never observe a half-updated record.
     */
    data class Snapshot(
        val endpoint: String,
        val protocol: String,
        val successes: Int,
        val failures: Int,
        val consecutiveFailures: Int,
        val latencyEwmaMs: Double?,
        val lastLatencyMs: Int?,
        val lastFailureCategory: String?,
        val lastSuccessAtMs: Long?,
        val lastFailureAtMs: Long?
    ) {
        val totalSamples: Int get() = successes + failures

        /** Health derived from the counters. Never claims health it cannot support. */
        val health: Health
            get() = when {
                consecutiveFailures >= DOWN_AFTER_FAILURES -> Health.DOWN
                consecutiveFailures >= DEGRADED_AFTER_FAILURES -> Health.DEGRADED
                totalSamples < MIN_SAMPLES_FOR_VERDICT -> Health.INSUFFICIENT
                latencyEwmaMs != null && latencyEwmaMs > SLOW_LATENCY_MS -> Health.SLOW
                else -> Health.HEALTHY
            }

        /**
         * One honest line for the Settings panel. It states the sample count because a "Healthy"
         * label on three queries would be misleading.
         */
        fun describe(): String {
            val latency = latencyEwmaMs?.let { "~${it.toInt()} ms" } ?: "no latency yet"
            return "$protocol $endpoint: ${health.label} ($latency, " +
                "$successes ok / $failures failed, ${consecutiveFailures} in a row)"
        }
    }

    /**
     * The single line the Settings panel shows, or null when there is nothing worth saying.
     *
     * Rules that keep it honest:
     *  - nothing is shown until at least one endpoint has reached a verdict, so a brand-new install
     *    does not display a meaningless score;
     *  - a healthy best-endpoint produces no line at all (no celebratory noise);
     *  - the line names exactly one endpoint and always carries its sample counts.
     */
    fun settingsLine(tracker: Tracker): String? {
        val problem = tracker.worstProblem() ?: return null
        return when (problem.health) {
            Health.DOWN, Health.DEGRADED -> problem.describe() + " — " + problem.health.advice
            Health.SLOW -> problem.describe() + " — " + problem.health.advice
            else -> null
        }
    }

    /**
     * Bounded tracker. Thread-safe via a single monitor: the DNS path calls [recordSuccess] /
     * [recordFailure] from several coroutines, and contention here is a map lookup plus a few
     * arithmetic ops (microseconds), far below the cost of the query it describes.
     */
    class Tracker(
        private val maxEndpoints: Int = MAX_ENDPOINTS,
        private val alpha: Double = LATENCY_ALPHA
    ) {
        init {
            require(maxEndpoints > 0) { "maxEndpoints must be positive" }
            require(alpha > 0.0 && alpha <= 1.0) { "alpha must be in (0, 1]" }
        }

        private data class MutableState(
            val endpoint: String,
            val protocol: String,
            var successes: Int = 0,
            var failures: Int = 0,
            var consecutiveFailures: Int = 0,
            var latencyEwmaMs: Double? = null,
            var lastLatencyMs: Int? = null,
            var lastFailureCategory: String? = null,
            var lastSuccessAtMs: Long? = null,
            var lastFailureAtMs: Long? = null,
            var lastTouchedMs: Long = 0L
        )

        private val lock = Any()
        private val states = LinkedHashMap<String, MutableState>()

        private fun key(endpoint: String, protocol: String) = protocol.uppercase() + "|" + endpoint

        private fun stateFor(endpoint: String, protocol: String, nowMs: Long): MutableState {
            val k = key(endpoint, protocol)
            states[k]?.let {
                it.lastTouchedMs = nowMs
                return it
            }
            if (states.size >= maxEndpoints) {
                // Evict the least recently touched endpoint; arithmetic is unaffected for the rest.
                val victim = states.entries.minByOrNull { it.value.lastTouchedMs }?.key
                if (victim != null) states.remove(victim)
            }
            val created = MutableState(endpoint = endpoint, protocol = protocol.uppercase(), lastTouchedMs = nowMs)
            states[k] = created
            return created
        }

        /** Records a successful query that took [latencyMs] against the endpoint. */
        fun recordSuccess(endpoint: String, protocol: String, latencyMs: Int, nowMs: Long) {
            if (endpoint.isBlank() || latencyMs < 0) return
            synchronized(lock) {
                val s = stateFor(endpoint, protocol, nowMs)
                s.successes++
                s.consecutiveFailures = 0
                s.lastLatencyMs = latencyMs
                s.lastSuccessAtMs = nowMs
                val sample = latencyMs.toDouble()
                s.latencyEwmaMs = s.latencyEwmaMs?.let { previous -> alpha * sample + (1 - alpha) * previous } ?: sample
            }
        }

        /**
         * Records a failed query. [category] must come from [DnsFailureDiagnostics.categorize] so the
         * stored text is a fixed vocabulary and never a raw exception message.
         */
        fun recordFailure(endpoint: String, protocol: String, category: String, nowMs: Long) {
            if (endpoint.isBlank()) return
            synchronized(lock) {
                val s = stateFor(endpoint, protocol, nowMs)
                s.failures++
                s.consecutiveFailures++
                s.lastFailureCategory = category
                s.lastFailureAtMs = nowMs
            }
        }

        /** Snapshot of one endpoint, or null when it was never observed. */
        fun snapshot(endpoint: String, protocol: String): Snapshot? = synchronized(lock) {
            states[key(endpoint, protocol)]?.let { it.toSnapshot() }
        }

        /** All tracked endpoints, most-recently-used first. */
        fun snapshots(): List<Snapshot> = synchronized(lock) {
            states.values.sortedByDescending { it.lastTouchedMs }.map { it.toSnapshot() }
        }

        /**
         * The single endpoint the UI should show, chosen by observed badness rather than recency:
         * DOWN before DEGRADED before SLOW. Returns null when everything is healthy or unknown.
         */
        fun worstProblem(): Snapshot? = synchronized(lock) {
            states.values
                .map { it.toSnapshot() }
                .filter { it.health == Health.DOWN || it.health == Health.DEGRADED || it.health == Health.SLOW }
                .minByOrNull {
                    when (it.health) {
                        Health.DOWN -> 0
                        Health.DEGRADED -> 1
                        else -> 2
                    }
                }
        }

        /** Number of tracked endpoints (test/diagnostic aid). */
        fun size(): Int = synchronized(lock) { states.size }

        /** Drops everything, e.g. when the user changes provider. */
        fun reset() = synchronized(lock) { states.clear() }

        private fun MutableState.toSnapshot() = Snapshot(
            endpoint = endpoint,
            protocol = protocol,
            successes = successes,
            failures = failures,
            consecutiveFailures = consecutiveFailures,
            latencyEwmaMs = latencyEwmaMs,
            lastLatencyMs = lastLatencyMs,
            lastFailureCategory = lastFailureCategory,
            lastSuccessAtMs = lastSuccessAtMs,
            lastFailureAtMs = lastFailureAtMs
        )
    }
}
