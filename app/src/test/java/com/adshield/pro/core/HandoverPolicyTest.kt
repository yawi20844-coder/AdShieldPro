package com.adshield.pro.core

import com.adshield.pro.core.net.HandoverPolicy
import com.adshield.pro.core.net.HandoverPolicy.NetworkState
import com.adshield.pro.core.net.HandoverPolicy.Outcome
import com.adshield.pro.core.net.HandoverPolicy.Phase
import com.adshield.pro.core.net.HandoverPolicy.Policy
import com.adshield.pro.core.net.HandoverPolicy.Query
import com.adshield.pro.core.net.HandoverPolicy.Status
import com.adshield.pro.core.net.HandoverPolicy.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R12-F01. The defects being prevented: unexplained timeouts across a network
 * change, and answers from one network (or a captive portal) surviving into the next.
 */
class HandoverPolicyTest {

    private fun wifi(
        metered: Boolean = false,
        validated: Boolean = true,
        portal: Boolean = false,
        dns: String = "dns-wifi",
        generation: Long = 1
    ) = NetworkState(Transport.WIFI, metered, validated, portal, dns, generation)

    private fun cell(
        metered: Boolean = true,
        validated: Boolean = true,
        portal: Boolean = false,
        dns: String = "dns-cell",
        generation: Long = 2
    ) = NetworkState(Transport.CELLULAR, metered, validated, portal, dns, generation)

    private fun queued(id: String, attempts: Int = 0) = Query(id, Phase.QUEUED, attempts)
    private fun inFlight(id: String, attempts: Int = 0) = Query(id, Phase.IN_FLIGHT, attempts)
    private fun answered(id: String) = Query(id, Phase.ANSWERED)

    @Test
    fun aFirstUsableNetworkDispatchesQueuedWork() {
        val plan = HandoverPolicy.plan(null, wifi(), listOf(queued("a"), inFlight("b")))
        assertEquals(Status.CONNECTED, plan.status)
        assertEquals(Outcome.RETRY_ON_NEW_NETWORK, plan.outcomeFor("a"))
        assertEquals(Outcome.RETRY_ON_NEW_NETWORK, plan.outcomeFor("b"))
        assertFalse("there is nothing to invalidate on a first connection", plan.flushDnsCache)
        assertFalse(plan.suspendBackgroundSync)
    }

    @Test
    fun aTransportChangeFlushesTheCacheAndRetries() {
        val plan = HandoverPolicy.plan(wifi(), cell(), listOf(queued("a")))
        assertEquals(Outcome.RETRY_ON_NEW_NETWORK, plan.outcomeFor("a"))
        assertTrue(plan.flushDnsCache)
        assertTrue(plan.notes.any { it.contains("network identity changed") })
        assertTrue("cellular is metered by default here", plan.suspendBackgroundSync)
    }

    @Test
    fun aMeteredOnlyChangeKeepsWorkInFlightAndFlushesNothing() {
        // Same transport, same resolver identity: only the price changed.
        val plan = HandoverPolicy.plan(
            wifi(metered = false),
            wifi(metered = true),
            listOf(inFlight("a"), queued("b"))
        )
        assertEquals(Outcome.KEEP, plan.outcomeFor("a"))
        assertEquals(Outcome.KEEP, plan.outcomeFor("b"))
        assertFalse(plan.flushDnsCache)
        assertTrue(plan.suspendBackgroundSync)
    }

    @Test
    fun aResolverChangeOnTheSameTransportStillFlushes() {
        val plan = HandoverPolicy.plan(wifi(dns = "old"), wifi(dns = "new"), listOf(queued("a")), Policy())
        assertTrue("a DHCP renewal can change resolvers without changing transport", plan.flushDnsCache)
        assertEquals(Outcome.RETRY_ON_NEW_NETWORK, plan.outcomeFor("a"))
    }

    @Test
    fun answeredQueriesAreNeverDiscardedEvenThroughAPortal() {
        val plan = HandoverPolicy.plan(wifi(), wifi(portal = true), listOf(answered("a")))
        assertEquals(Outcome.KEEP, plan.outcomeFor("a"))
        assertEquals(Status.CAPTIVE_PORTAL, plan.status)
    }

    @Test
    fun aCaptivePortalNeverReceivesARetry() {
        val plan = HandoverPolicy.plan(wifi(), wifi(portal = true), listOf(queued("a"), inFlight("b")))
        assertEquals(Outcome.FAIL_CAPTIVE_PORTAL, plan.outcomeFor("a"))
        assertEquals(Outcome.FAIL_CAPTIVE_PORTAL, plan.outcomeFor("b"))
        assertTrue(plan.decisions.none { it.outcome == Outcome.RETRY_ON_NEW_NETWORK })
        assertTrue(plan.flushDnsCache)
        assertTrue(plan.suspendBackgroundSync)
        assertTrue(plan.decisions.first { it.queryId == "a" }.reason.contains("substitution"))
    }

    @Test
    fun leavingAPortalFlushesWhatThePortalMayHavePlanted() {
        val plan = HandoverPolicy.plan(wifi(portal = true), wifi(), listOf(queued("a")))
        assertTrue(plan.flushDnsCache)
        assertEquals(Status.CONNECTED, plan.status)
        assertEquals(Outcome.RETRY_ON_NEW_NETWORK, plan.outcomeFor("a"))
    }

    @Test
    fun anUnvalidatedNetworkFailsFastInsteadOfTimingOut() {
        val plan = HandoverPolicy.plan(null, wifi(validated = false), listOf(queued("a")))
        assertEquals(Status.UNVALIDATED, plan.status)
        assertEquals(Outcome.FAIL_UNVALIDATED, plan.outcomeFor("a"))
        assertTrue(plan.suspendBackgroundSync)
        assertTrue(plan.notes.any { it.contains("unvalidated") })
    }

    @Test
    fun aLostNetworkFailsUnansweredWorkWithAReason() {
        val plan = HandoverPolicy.plan(wifi(), null, listOf(queued("a"), answered("b")), lossElapsedMs = 5_000L)
        assertEquals(Status.WAITING_FOR_NETWORK, plan.status)
        assertEquals(Outcome.FAIL_NO_NETWORK, plan.outcomeFor("a"))
        assertEquals(Outcome.KEEP, plan.outcomeFor("b"))
        assertTrue(plan.suspendBackgroundSync)
        assertFalse(plan.flushDnsCache)
    }

    @Test
    fun aLossInsideTheGraceWindowHoldsWorkInsteadOfFailingIt() {
        val plan = HandoverPolicy.plan(wifi(), null, listOf(queued("a")), lossElapsedMs = 100L)
        assertEquals(Outcome.KEEP, plan.outcomeFor("a"))
        assertTrue(plan.decisions.single().reason.contains("grace"))
        assertTrue(plan.notes.any { it.contains("grace window") })
    }

    @Test
    fun theGraceWindowBoundaryIsExact() {
        val policy = Policy(graceWindowMs = 1_000L)
        val inside = HandoverPolicy.plan(wifi(), null, listOf(queued("a")), policy, lossElapsedMs = 999L)
        val atBoundary = HandoverPolicy.plan(wifi(), null, listOf(queued("a")), policy, lossElapsedMs = 1_000L)
        assertEquals(Outcome.KEEP, inside.outcomeFor("a"))
        assertEquals(Outcome.FAIL_NO_NETWORK, atBoundary.outcomeFor("a"))
    }

    @Test
    fun theRetryBudgetIsPerQueryPerHandover() {
        val policy = Policy(maxAttemptsPerHandover = 1)
        val plan = HandoverPolicy.plan(
            wifi(),
            cell(),
            listOf(queued("fresh", attempts = 0), queued("spent", attempts = 1))
        )
        assertEquals(Outcome.RETRY_ON_NEW_NETWORK, plan.outcomeFor("fresh"))
        assertEquals(Outcome.FAIL_RETRY_EXHAUSTED, plan.outcomeFor("spent"))
    }

    @Test
    fun aZeroRetryPolicyRefusesToRetryAtAll() {
        val plan = HandoverPolicy.plan(wifi(), cell(), listOf(queued("a")), Policy(maxAttemptsPerHandover = 0))
        assertEquals(Outcome.FAIL_RETRY_EXHAUSTED, plan.outcomeFor("a"))
    }

    @Test
    fun theStatusNeverClaimsConnectedWhenTheNetworkIsNotUsable() {
        val cases = listOf(
            HandoverPolicy.plan(null, null, emptyList()),
            HandoverPolicy.plan(wifi(), wifi(portal = true), emptyList()),
            HandoverPolicy.plan(wifi(), wifi(validated = false), emptyList()),
            HandoverPolicy.plan(wifi(), NetworkState(Transport.NONE, generation = 3), emptyList())
        )
        assertTrue(cases.all { it.status != Status.CONNECTED })
    }

    @Test
    fun anUnmeteredValidatedNetworkDoesNotSuspendSync() {
        val plan = HandoverPolicy.plan(wifi(), wifi(generation = 5), emptyList())
        assertFalse(plan.suspendBackgroundSync)
    }

    @Test
    fun theGenerationComesFromTheNewestState() {
        val plan = HandoverPolicy.plan(wifi(generation = 7), cell(generation = 8), listOf(queued("a")))
        assertEquals(8L, plan.generation)
    }

    @Test
    fun decisionsAreDeterministicAcrossInputOrder() {
        val queries = listOf(queued("c"), answered("a"), inFlight("b"))
        val forward = HandoverPolicy.plan(wifi(), cell(), queries)
        val backward = HandoverPolicy.plan(wifi(), cell(), queries.reversed())
        assertEquals(forward.decisions.map { it.queryId to it.outcome }, backward.decisions.map { it.queryId to it.outcome })
        assertEquals(forward.flushDnsCache, backward.flushDnsCache)
        assertEquals(forward.status, backward.status)
    }

    @Test
    fun everyDecisionCarriesANonEmptyReason() {
        val plan = HandoverPolicy.plan(wifi(), cell(), listOf(queued("a"), inFlight("b"), answered("c")))
        assertTrue(plan.decisions.all { it.reason.isNotBlank() })
        assertEquals(3, plan.decisions.size)
    }

    @Test
    fun anEmptyQueryListStillProducesAUsablePlan() {
        val plan = HandoverPolicy.plan(wifi(), cell(), emptyList())
        assertTrue(plan.decisions.isEmpty())
        assertTrue(plan.notes.any { it.contains("no queries") })
        assertEquals(Status.CONNECTED, plan.status)
    }

    @Test
    fun invalidInputsAreRejected() {
        var negative = false
        try {
            Policy(maxAttemptsPerHandover = -1)
        } catch (e: IllegalArgumentException) {
            negative = true
        }
        var duplicates = false
        try {
            HandoverPolicy.plan(wifi(), cell(), listOf(queued("same"), queued("same")))
        } catch (e: IllegalArgumentException) {
            duplicates = true
        }
        assertTrue(negative)
        assertTrue(duplicates)
    }
}
