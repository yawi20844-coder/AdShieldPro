package com.adshield.pro.core

import com.adshield.pro.core.dns.QueryDispatcher
import com.adshield.pro.core.dns.QueryDispatcher.Admission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for DNS admission control.
 *
 * Defect pinned: the packet loop launched one coroutine per packet with no ceiling and no
 * deduplication. A stalled upstream does not reduce a phone's query rate - it increases it,
 * because every failed lookup is retried - and each coroutine blocked a thread for up to 2.5s
 * (3.0s TCP, 3.5s DoT) while the budget allowed two servers times an EDNS retry. On a 64-thread
 * `Dispatchers.IO` pool the queue never drained: unrelated apps saw climbing latency and the
 * device looked like the network had died, not like one upstream was slow.
 *
 * The rules are clock-free so they can be executed here. `nowMs` is supplied by the caller,
 * which is also what makes the duplicate window testable at all.
 */
class QueryDispatcherTest {

    private fun dispatcher(max: Int = 4, window: Long = 3_000L, maxKeys: Int = 512) =
        QueryDispatcher(maxInFlight = max, duplicateWindowMs = window, maxTrackedKeys = maxKeys)

    @Test
    fun theFirstQueryForANameIsAdmitted() {
        val d = dispatcher()
        val decision = d.admit("example.com:1:1", 1_000L)
        assertEquals(Admission.START, decision.admission)
        assertEquals(1, decision.inFlight)
    }

    @Test
    fun anIdenticalQueryInFlightIsJoinedNotDuplicated() {
        // A page load asks the same names once per subresource; several apps ask the same name
        // at once. Starting a second lookup for an identical answer multiplies upstream traffic.
        val d = dispatcher()
        assertEquals(Admission.START, d.admit("ads.example.com:1:1", 1_000L).admission)
        val second = d.admit("ads.example.com:1:1", 1_100L)
        assertEquals(Admission.JOIN_EXISTING, second.admission)
        assertEquals("joining must not consume a second slot", 1, second.inFlight)
    }

    @Test
    fun differentNamesAreIndependent() {
        val d = dispatcher()
        assertEquals(Admission.START, d.admit("a.example.com:1:1", 1_000L).admission)
        assertEquals(Admission.START, d.admit("b.example.com:1:1", 1_000L).admission)
        assertEquals(Admission.START, d.admit("a.example.com:28:1", 1_000L).admission)
        assertEquals(Admission.START, d.admit("a.example.com:1:3", 1_000L).admission)
    }

    @Test
    fun theCeilingIsEnforcedAndSaysSo() {
        val d = dispatcher(max = 3)
        assertEquals(Admission.START, d.admit("one.example.com:1:1", 1_000L).admission)
        assertEquals(Admission.START, d.admit("two.example.com:1:1", 1_000L).admission)
        assertEquals(Admission.START, d.admit("three.example.com:1:1", 1_000L).admission)

        val over = d.admit("four.example.com:1:1", 1_000L)
        assertEquals(Admission.REJECTED, over.admission)
        assertEquals(3, over.inFlight)
        assertTrue(
            "the caller is told to answer SERVFAIL, not to drop the packet",
            over.reason.contains("SERVFAIL")
        )
    }

    @Test
    fun releasingASlotLetsTheNextQueryIn() {
        val d = dispatcher(max = 1)
        val first = d.admit("a.example.com:1:1", 1_000L)
        assertEquals(Admission.START, first.admission)
        assertEquals(Admission.REJECTED, d.admit("b.example.com:1:1", 1_000L).admission)
        d.release("a.example.com:1:1", first.token)
        assertEquals(Admission.START, d.admit("b.example.com:1:1", 1_100L).admission)
    }

    @Test
    fun releaseIsIdempotentSoAnEarlyReturnCannotLeakASlot() {
        // The resolve path has several early returns and a cancellation point. A double release
        // must not free a slot that belongs to someone else.
        val d = dispatcher(max = 2)
        val first = d.admit("a.example.com:1:1", 1_000L)
        d.admit("b.example.com:1:1", 1_000L)
        d.release("a.example.com:1:1", first.token)
        d.release("a.example.com:1:1", first.token)
        d.release("never-was-admitted", first.token)
        assertEquals(1, d.inFlight(1_000L))
        assertEquals("the freed slot is still available", Admission.START, d.admit("c.example.com:1:1", 1_000L).admission)
    }

    @Test
    fun aStuckQueryAgesOutSoItCannotWedgedTheNameForever() {
        // If a coroutine is cancelled between the upstream call and its finally, the key would
        // otherwise block that name for the life of the process.
        val d = dispatcher(max = 4, window = 3_000L)
        assertEquals(Admission.START, d.admit("stuck.example.com:1:1", 1_000L).admission)
        assertEquals(Admission.JOIN_EXISTING, d.admit("stuck.example.com:1:1", 2_000L).admission)
        // Still inside the window at 3999ms since the start.
        assertEquals(Admission.JOIN_EXISTING, d.admit("stuck.example.com:1:1", 3_999L).admission)
        // Past the window it is treated as gone and re-admitted.
        assertEquals(Admission.START, d.admit("stuck.example.com:1:1", 4_000L).admission)
    }

    @Test
    fun agingOutFreesTheSlotItWasHolding() {
        val d = dispatcher(max = 1, window = 1_000L)
        assertEquals(Admission.START, d.admit("a.example.com:1:1", 0L).admission)
        assertEquals(Admission.REJECTED, d.admit("b.example.com:1:1", 500L).admission)
        // At 999ms the entry is still live and still holds the only slot.
        assertEquals(1, d.inFlight(999L))
        // At 1000ms it is stale: the slot it was holding is freed, not leaked.
        assertEquals(0, d.inFlight(1_000L))
        assertEquals(Admission.START, d.admit("b.example.com:1:1", 1_000L).admission)
    }

    @Test
    fun aFloodOfDistinctNamesCannotGrowTheMapWithoutBound() {
        val d = dispatcher(max = 1_000, maxKeys = 8)
        for (i in 0 until 100) {
            d.admit("name$i.example.com:1:1", 1_000L)
        }
        assertTrue("tracked keys must stay bounded", d.inFlight(1_000L) <= 8)
    }

    @Test
    fun clearDropsEverything() {
        val d = dispatcher(max = 2)
        d.admit("a.example.com:1:1", 1_000L)
        d.admit("b.example.com:1:1", 1_000L)
        assertEquals(2, d.inFlight(1_000L))
        d.clear()
        assertEquals(0, d.inFlight(1_000L))
        assertEquals(Admission.START, d.admit("a.example.com:1:1", 1_000L).admission)
    }

    @Test
    fun joiningQueriesShareTheAdmissionGeneration() {
        val d = dispatcher(max = 1)
        val leader = d.admit("same.example.com:1:1", 1_000L)
        val follower = d.admit("same.example.com:1:1", 1_100L)
        assertEquals(Admission.JOIN_EXISTING, follower.admission)
        assertEquals(leader.token, follower.token)

        // The service releases in `finally` only when its role is Leader/START. The token alone
        // cannot distinguish roles because both deliberately identify the same generation.
        assertEquals(Admission.START, leader.admission)
        assertEquals(Admission.JOIN_EXISTING, follower.admission)
        assertEquals("the generation remains tracked until the START caller finishes", 1, d.inFlight(1_100L))
        assertEquals(Admission.REJECTED, d.admit("other.example.com:1:1", 1_100L).admission)

        d.release("same.example.com:1:1", leader.token)
        assertEquals(0, d.inFlight(1_100L))
    }

    @Test
    fun anExpiredLeaderCannotReleaseAReplacementSlot() {
        val d = dispatcher(max = 1, window = 1_000L)
        val oldLeader = d.admit("same.example.com:1:1", 0L)
        val replacement = d.admit("same.example.com:1:1", 1_000L)
        assertEquals(Admission.START, replacement.admission)
        assertTrue(oldLeader.token != replacement.token)

        d.release("same.example.com:1:1", oldLeader.token)
        assertEquals("the replacement's slot must survive the stale release", 1, d.inFlight(1_000L))
        assertEquals(Admission.REJECTED, d.admit("other.example.com:1:1", 1_000L).admission)
    }

    @Test
    fun invalidLimitsAreRejectedInsteadOfDisablingAdmissionControl() {
        listOf(0, -1).forEach { max ->
            runCatching { QueryDispatcher(maxInFlight = max) }.also {
                assertTrue("maxInFlight=$max must be rejected", it.isFailure)
            }
        }
        runCatching { QueryDispatcher(duplicateWindowMs = 0L) }.also {
            assertTrue("a zero duplicate window must be rejected", it.isFailure)
        }
        runCatching { QueryDispatcher(maxTrackedKeys = 0) }.also {
            assertTrue("a non-positive key ceiling must be rejected", it.isFailure)
        }
    }

    @Test
    fun theDefaultCeilingIsFiniteAndReasonable() {
        // A regression guard: an "unlimited" default would restore the original defect.
        assertTrue(QueryDispatcher.DEFAULT_MAX_IN_FLIGHT in 1..1_024)
        assertTrue(QueryDispatcher.DEFAULT_DUPLICATE_WINDOW_MS in 500..10_000)
        assertTrue(QueryDispatcher.DEFAULT_MAX_TRACKED_KEYS >= QueryDispatcher.DEFAULT_MAX_IN_FLIGHT)
    }
}
