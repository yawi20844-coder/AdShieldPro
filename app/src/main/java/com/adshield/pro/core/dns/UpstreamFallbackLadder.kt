package com.adshield.pro.core.dns

import kotlin.math.min

/**
 * Orders the configured resolvers by health, with a hard rule against silent downgrade
 * (R20-19, EV-032).
 *
 * With DoH selected, an unreachable provider currently means every lookup fails until it returns.
 * Falling back to the next *encrypted* endpoint keeps protection working; falling back to
 * plaintext would leak every query to the network operator, so that is only ever offered when the
 * user has explicitly chosen a plaintext protocol. Failures trigger a bounded cooldown so a dead
 * endpoint stops costing a timeout on every query.
 *
 * Clock-injected and thread-safe via a single monitor: deterministic in tests.
 */
class UpstreamFallbackLadder(
    endpoints: List<Endpoint>,
    private val failureThreshold: Int = 2,
    private val baseCooldownMs: Long = 30_000,
    private val maxCooldownMs: Long = 10 * 60_000,
) {

    data class Endpoint(
        val id: String,
        val protocol: String,
        val encrypted: Boolean,
        val priority: Int,
    )

    data class Status(
        val endpoint: Endpoint,
        val consecutiveFailures: Int,
        val averageLatencyMs: Double?,
        val cooldownUntilMs: Long,
    ) {
        fun inCooldown(nowMs: Long): Boolean = cooldownUntilMs > nowMs
    }

    private class Mutable(
        val endpoint: Endpoint,
        var failures: Int = 0,
        var latency: Double? = null,
        var cooldownUntil: Long = 0,
        var cooldownLevel: Int = 0,
    )

    private val lock = Any()
    private val entries = endpoints.sortedBy { it.priority }.map { Mutable(it) }

    /**
     * Every permitted endpoint, healthy ones first. Cooling endpoints stay in the list on purpose:
     * if *nothing* is healthy, trying a cooling endpoint beats returning SERVFAIL for every name.
     *
     * @param allowPlaintext true only when the user picked UDP/TCP explicitly
     */
    fun order(nowMs: Long, allowPlaintext: Boolean = false): List<Endpoint> = synchronized(lock) {
        entries
            .filter { it.endpoint.encrypted || allowPlaintext }
            .sortedWith(
                compareBy<Mutable> { if (it.cooldownUntil > nowMs) 1 else 0 }
                    .thenBy { it.endpoint.priority }
                    .thenBy { it.failures },
            )
            .map { it.endpoint }
    }

    /** Endpoints not in cooldown, healthy first. */
    fun available(nowMs: Long, allowPlaintext: Boolean = false): List<Endpoint> = synchronized(lock) {
        entries
            .filter { (it.endpoint.encrypted || allowPlaintext) && it.cooldownUntil <= nowMs }
            .sortedWith(compareBy<Mutable> { it.endpoint.priority }.thenBy { it.failures })
            .map { it.endpoint }
    }

    /** First healthy endpoint, or null when every permitted option is cooling down. */
    fun primary(nowMs: Long, allowPlaintext: Boolean = false): Endpoint? =
        available(nowMs, allowPlaintext).firstOrNull()

    fun recordSuccess(id: String, latencyMs: Long, nowMs: Long) {
        synchronized(lock) {
            val entry = entries.firstOrNull { it.endpoint.id == id } ?: return
            entry.failures = 0
            entry.cooldownUntil = 0
            entry.cooldownLevel = 0
            val sample = latencyMs.coerceIn(0, 60_000).toDouble()
            entry.latency = entry.latency?.let { it * 0.7 + sample * 0.3 } ?: sample
        }
    }

    fun recordFailure(id: String, nowMs: Long) {
        synchronized(lock) {
            val entry = entries.firstOrNull { it.endpoint.id == id } ?: return
            entry.failures += 1
            if (entry.failures >= failureThreshold) {
                entry.cooldownLevel = min(entry.cooldownLevel + 1, 6)
                val backoff = baseCooldownMs shl (entry.cooldownLevel - 1)
                entry.cooldownUntil = nowMs + backoff.coerceAtMost(maxCooldownMs)
            }
        }
    }

    fun statuses(nowMs: Long): List<Status> = synchronized(lock) {
        entries.map {
            Status(it.endpoint, it.failures, it.latency, it.cooldownUntil)
        }
    }

    fun reset() {
        synchronized(lock) {
            entries.forEach {
                it.failures = 0
                it.latency = null
                it.cooldownUntil = 0
                it.cooldownLevel = 0
            }
        }
    }
}
