package com.adshield.pro.core.dns

import java.util.Locale
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.math.roundToInt

/**
 * Counts what actually happened to every DNS query (R4-01, Round 4).
 *
 * The resolver already increments three ad-hoc counters (`rejectedAnswers`, `dnssecBearingAnswers`,
 * and per-source effectiveness). None of them answers the question the diagnostics screen needs:
 * *of everything this device asked, how much was served from cache, how much was refused, and how
 * much never reached an upstream?* This ledger is that single place, and it is deliberately
 * outcome-only: no domains, no app names, nothing that would make it a browsing log.
 */
class DnsOutcomeLedger {

    enum class Outcome {
        /** A fresh answer passed validation. */
        ACCEPTED,

        /** Served from the TTL cache, no upstream traffic. */
        CACHED,

        /** Structurally invalid, spoof-suspicious, or failing question-echo: answered SERVFAIL. */
        REJECTED,

        /** Every upstream candidate failed, or the transport threw. */
        UPSTREAM_FAIL,

        /** The selected resolver configuration could not be used at all. */
        CONFIG_ERROR,

        /** A query storm hit the per-app budget; recorded, never silently dropped. */
        BUDGET_PRESSURE,
    }

    data class Snapshot(
        val counts: Map<Outcome, Long>,
        val total: Long,
        val cacheHitRate: Double,
        val rejectionRate: Double,
        val summary: String,
    )

    private val counters = AtomicLongArray(Outcome.entries.size)

    fun record(outcome: Outcome) {
        counters.incrementAndGet(outcome.ordinal)
    }

    fun count(outcome: Outcome): Long = counters.get(outcome.ordinal)

    fun total(): Long {
        var sum = 0L
        for (index in 0 until counters.length()) sum += counters.get(index)
        return sum
    }

    fun reset() {
        for (index in 0 until counters.length()) counters.set(index, 0L)
    }

    fun snapshot(): Snapshot {
        val map = Outcome.entries.associateWith { counters.get(it.ordinal) }
        val total = map.values.sum()
        val cacheHits = map.getValue(Outcome.CACHED)
        val rejected = map.getValue(Outcome.REJECTED)
        val summary = if (total == 0L) {
            "No DNS queries recorded yet."
        } else {
            String.format(
                Locale.ROOT,
                "%d queries: %d from cache (%.0f%%), %d rejected, %d upstream failures, %d config errors, %d budget events.",
                total,
                cacheHits,
                cacheHits * 100.0 / total,
                rejected,
                map.getValue(Outcome.UPSTREAM_FAIL),
                map.getValue(Outcome.CONFIG_ERROR),
                map.getValue(Outcome.BUDGET_PRESSURE),
            )
        }
        return Snapshot(
            counts = map,
            total = total,
            cacheHitRate = if (total == 0L) 0.0 else cacheHits.toDouble() / total,
            rejectionRate = if (total == 0L) 0.0 else rejected.toDouble() / total,
            summary = summary,
        )
    }

    /** True when the numbers suggest the upstream is broken rather than the rules being aggressive. */
    fun looksLikeUpstreamTrouble(): Boolean {
        val total = total()
        if (total < 50) return false
        val failures = count(Outcome.UPSTREAM_FAIL) + count(Outcome.CONFIG_ERROR)
        return (failures * 100.0 / total).roundToInt() >= 10
    }
}
