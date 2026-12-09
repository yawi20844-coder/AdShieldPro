package com.adshield.pro.core.net

/**
 * Decides what happens to DNS work when the phone changes networks (R12-F01).
 *
 * `AdShieldVpnService` already reacts to connectivity callbacks and re-applies the underlying
 * network, but it makes no decision about the work in progress. Two consequences are visible in the
 * field: queries issued during a transition fail as unexplained timeouts, and answers cached on one
 * network — including answers from a hotel captive portal — survive into the next one.
 *
 * This policy answers three questions per transition:
 *
 *  1. **What is the state of the new network?** A captive portal or an unvalidated interface is not a
 *     working network, and saying "connected" there is the kind of claim this program does not make.
 *  2. **What happens to each query?** Answered queries are never discarded. Unanswered ones are
 *     retried on a validated network within a bounded budget, and failed with a stated reason
 *     otherwise. A captive portal never receives a retry, because it answers every query itself.
 *  3. **What must be invalidated?** The DNS cache is flushed when the resolver identity changes or
 *     when the previous network was a portal; a metered-only change flushes nothing.
 *
 * A metered-only change deliberately keeps in-flight work: nothing about resolvability changed, and
 * retrying there would be pure waste on the network the user is paying for.
 *
 * Pure and deterministic; the clock is an input, not a dependency.
 */
object HandoverPolicy {

    enum class Transport { WIFI, CELLULAR, ETHERNET, VPN, OTHER, NONE }

    /** What the platform says about the network we would use. No SSID, no addresses. */
    data class NetworkState(
        val transport: Transport,
        val metered: Boolean = false,
        val validated: Boolean = true,
        val captivePortal: Boolean = false,
        /** Order-independent fingerprint of the resolver set, not the resolvers themselves. */
        val dnsSignature: String = "",
        /** Increments on every transition; stale decisions are rejected by the caller. */
        val generation: Long = 0L
    )

    enum class Phase { QUEUED, IN_FLIGHT, ANSWERED }

    data class Query(val id: String, val phase: Phase, val attempts: Int = 0) {
        init {
            require(id.isNotBlank()) { "query id must not be blank" }
            require(attempts >= 0) { "attempts must not be negative" }
        }
    }

    data class Policy(
        /** Retries allowed per query per handover. Zero means fail rather than retry. */
        val maxAttemptsPerHandover: Int = 1,
        /** How long a lost network is tolerated before unanswered queries fail. */
        val graceWindowMs: Long = 1_500L,
        /** Defer background sync when the current network is metered. */
        val suspendBackgroundSyncOnMetered: Boolean = true
    ) {
        init {
            require(maxAttemptsPerHandover >= 0) { "maxAttemptsPerHandover must not be negative" }
            require(graceWindowMs >= 0L) { "graceWindowMs must not be negative" }
        }
    }

    enum class Outcome {
        /** Leave the query alone: either it is answered, or there is nothing to be gained yet. */
        KEEP,

        /** Dispatch it again on the new network. */
        RETRY_ON_NEW_NETWORK,

        /** No usable network within the grace window. */
        FAIL_NO_NETWORK,

        /** The interface is up but the system has not validated it. */
        FAIL_UNVALIDATED,

        /** A portal answers everything itself, so a retry would cache a substitution. */
        FAIL_CAPTIVE_PORTAL,

        /** The per-handover retry budget is spent. */
        FAIL_RETRY_EXHAUSTED
    }

    /** What the app may tell the user about the tunnel. Never claims more than it knows. */
    enum class Status { WAITING_FOR_NETWORK, CAPTIVE_PORTAL, UNVALIDATED, CONNECTED }

    data class Decision(val queryId: String, val outcome: Outcome, val reason: String)

    data class Plan(
        val decisions: List<Decision>,
        val flushDnsCache: Boolean,
        val suspendBackgroundSync: Boolean,
        val status: Status,
        val generation: Long,
        val notes: List<String>
    ) {
        fun outcomeFor(id: String): Outcome? = decisions.firstOrNull { it.queryId == id }?.outcome
    }

    fun plan(
        previous: NetworkState?,
        current: NetworkState?,
        queries: List<Query>,
        policy: Policy = Policy(),
        /** Milliseconds since the network was lost, when the network is currently lost. */
        lossElapsedMs: Long? = null
    ): Plan {
        require(queries.map { it.id }.toSet().size == queries.size) { "query ids must be unique" }

        val notes = ArrayList<String>()
        val generation = current?.generation ?: previous?.generation ?: 0L
        val ordered = queries.sortedBy { it.id }

        // --- No usable network.
        if (current == null || current.transport == Transport.NONE) {
            val flush = previous?.captivePortal == true
            val withinGrace = lossElapsedMs != null && lossElapsedMs < policy.graceWindowMs
            val decisions = ordered.map { query ->
                when {
                    query.phase == Phase.ANSWERED ->
                        Decision(query.id, Outcome.KEEP, "already answered before the network was lost")

                    withinGrace ->
                        Decision(
                            query.id,
                            Outcome.KEEP,
                            "network lost ${lossElapsedMs}ms ago, inside the ${policy.graceWindowMs}ms grace window"
                        )

                    else -> Decision(query.id, Outcome.FAIL_NO_NETWORK, "no usable network is available")
                }
            }
            if (withinGrace) notes.add("unanswered queries are held for the grace window instead of failing immediately")
            if (flush) notes.add("the previous network was a captive portal, so cached answers are discarded")
            return Plan(decisions, flush, true, Status.WAITING_FOR_NETWORK, generation, notes)
        }

        // --- Captive portal: up, but answering everything itself.
        if (current.captivePortal) {
            val decisions = ordered.map { query ->
                if (query.phase == Phase.ANSWERED) {
                    Decision(query.id, Outcome.KEEP, "already answered before the portal was detected")
                } else {
                    Decision(
                        query.id,
                        Outcome.FAIL_CAPTIVE_PORTAL,
                        "the network is a captive portal and would answer this query itself; retrying would cache a substitution"
                    )
                }
            }
            notes.add("no query is retried through a captive portal")
            return Plan(decisions, flushDnsCache = true, suspendBackgroundSync = true, Status.CAPTIVE_PORTAL, generation, notes)
        }

        // --- Interface up, not validated: not yet able to reach the internet.
        if (!current.validated) {
            val flush = previous != null && (previous.captivePortal || previous.dnsSignature != current.dnsSignature)
            val decisions = ordered.map { query ->
                if (query.phase == Phase.ANSWERED) {
                    Decision(query.id, Outcome.KEEP, "already answered before this network appeared")
                } else {
                    Decision(
                        query.id,
                        Outcome.FAIL_UNVALIDATED,
                        "the network is not validated yet, so there is nowhere for this query to go"
                    )
                }
            }
            notes.add("the interface is up but unvalidated; queries fail fast instead of timing out")
            return Plan(decisions, flush, true, Status.UNVALIDATED, generation, notes)
        }

        // --- Validated network: the ordinary case, including a first connection.
        val transitioned = previous != null &&
            (previous.transport != current.transport ||
                previous.dnsSignature != current.dnsSignature ||
                previous.captivePortal)
        val flush = transitioned
        val suspend = current.metered && policy.suspendBackgroundSyncOnMetered

        val decisions = ordered.map { query ->
            when {
                query.phase == Phase.ANSWERED ->
                    Decision(query.id, Outcome.KEEP, "already answered and delivered")

                previous != null && !transitioned ->
                    // A metered-only change does not affect resolvability; leave the work where it is:
                    // an in-flight query keeps waiting, a queued one is dispatched by the normal loop.
                    Decision(query.id, Outcome.KEEP, "the network changed only in price or capability, not in identity")

                query.attempts >= policy.maxAttemptsPerHandover ->
                    Decision(
                        query.id,
                        Outcome.FAIL_RETRY_EXHAUSTED,
                        "already retried ${query.attempts} time(s) on a previous handover"
                    )

                else -> Decision(
                    query.id,
                    Outcome.RETRY_ON_NEW_NETWORK,
                    if (previous == null) "first usable network" else "retried on the new network"
                )
            }
        }

        if (flush) {
            notes.add(
                "cached answers are discarded because the network identity changed " +
                    "(${previous?.transport} -> ${current.transport})"
            )
        }
        if (suspend) notes.add("the network is metered, so background sync is deferred")
        if (queries.isEmpty()) notes.add("no queries were in flight or queued at the transition")

        return Plan(decisions, flush, suspend, Status.CONNECTED, generation, notes)
    }
}
