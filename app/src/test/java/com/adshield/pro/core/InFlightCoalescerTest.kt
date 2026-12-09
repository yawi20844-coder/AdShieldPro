package com.adshield.pro.core

import com.adshield.pro.core.dns.InFlightCoalescer
import com.adshield.pro.core.dns.InFlightCoalescer.Role
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for generation-safe DNS look-up coalescing. */
class InFlightCoalescerTest {

    @Test
    fun sixteenConcurrentIdenticalQueriesCostOneUpstreamLookup() {
        val c = InFlightCoalescer()
        val leaders = AtomicInteger(0)
        val followers = AtomicInteger(0)
        val answer = byteArrayOf(1, 2, 3, 4)
        val ready = CountDownLatch(16)
        val go = CountDownLatch(1)

        val threads = (0 until 16).map {
            Thread {
                ready.countDown()
                go.await()
                when (val role = c.begin("ads.example.com:1:1")) {
                    is Role.Leader -> {
                        leaders.incrementAndGet()
                        Thread.sleep(30)
                        c.finish(role.key, role.token, answer)
                    }
                    is Role.Follower -> {
                        followers.incrementAndGet()
                        c.await(role.key, role.token, 2_000L)
                    }
                }
            }
        }
        threads.forEach { it.start() }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        go.countDown()
        threads.forEach { it.join(5_000L) }

        assertEquals("exactly one caller must perform the lookup", 1, leaders.get())
        assertEquals("every other caller must wait for it", 15, followers.get())
    }

    @Test
    fun aFollowerReceivesTheLeadersAnswer() {
        val c = InFlightCoalescer()
        val answer = byteArrayOf(9, 9, 9, 9)
        val got = AtomicReference<ByteArray?>(null)
        val leader = c.begin("x:1:1") as Role.Leader

        val t = Thread {
            val follower = c.begin("x:1:1") as Role.Follower
            got.set(c.await(follower.key, follower.token, 2_000L))
        }
        t.start()
        Thread.sleep(60)
        c.finish(leader.key, leader.token, answer)
        t.join(5_000L)

        assertTrue("the follower must be handed the leader's bytes", got.get()?.contentEquals(answer) == true)
    }

    @Test
    fun aFailedLeaderMakesFollowersRetryRatherThanShareTheFailure() {
        val c = InFlightCoalescer()
        val sawNull = AtomicReference<Boolean?>(null)
        val leader = c.begin("y:1:1") as Role.Leader
        val t = Thread {
            val follower = c.begin("y:1:1") as Role.Follower
            sawNull.set(c.await(follower.key, follower.token, 2_000L) == null)
        }
        t.start()
        Thread.sleep(60)
        c.finish(leader.key, leader.token, null)
        t.join(5_000L)
        assertEquals(true, sawNull.get())
    }

    @Test
    fun aFollowerTimesOutInsteadOfWaitingForever() {
        val c = InFlightCoalescer()
        val leader = c.begin("z:1:1") as Role.Leader
        val start = System.currentTimeMillis()
        val result = c.await(leader.key, leader.token, 120L)
        val elapsed = System.currentTimeMillis() - start
        assertNull(result)
        assertTrue("must return near the timeout, took ${elapsed}ms", elapsed >= 100L && elapsed < 2_000L)
    }

    @Test
    fun finishIsIdempotentAndAWokenFollowerIsNotWokenTwice() {
        val c = InFlightCoalescer()
        val calls = AtomicInteger(0)
        val answer = byteArrayOf(7)
        val leader = c.begin("a:1:1") as Role.Leader
        assertTrue(c.onCompleted(leader.key, leader.token) { calls.incrementAndGet() })
        c.finish(leader.key, leader.token, answer)
        c.finish(leader.key, leader.token, answer)
        assertEquals("a follower must be woken exactly once", 1, calls.get())
    }

    @Test
    fun onCompletedFiresImmediatelyForAnAlreadyFinishedLeader() {
        val c = InFlightCoalescer()
        val answer = byteArrayOf(5, 5)
        val leader = c.begin("b:1:1") as Role.Leader
        c.finish(leader.key, leader.token, answer)
        val got = AtomicReference<ByteArray?>(null)
        assertTrue(c.onCompleted(leader.key, leader.token) { got.set(it) })
        assertTrue(got.get()?.contentEquals(answer) == true)
    }

    @Test
    fun afterCompletionTheNextCallerLeadsAgain() {
        val c = InFlightCoalescer()
        val first = c.begin("k:1:1") as Role.Leader
        c.finish(first.key, first.token, byteArrayOf(1))
        assertTrue(c.begin("k:1:1") is Role.Leader)
    }

    @Test
    fun differentKeysDoNotBlockEachOther() {
        val c = InFlightCoalescer()
        assertTrue(c.begin("a:1:1") is Role.Leader)
        assertTrue(c.begin("b:1:1") is Role.Leader)
        assertTrue(c.begin("a:28:1") is Role.Leader)
        assertEquals(3, c.inFlight())
    }

    @Test
    fun anUnknownKeyHasNothingToWaitFor() {
        val c = InFlightCoalescer()
        assertNull(c.await("never-seen:1:1", 99L, 50L))
        assertFalse(c.onCompleted("never-seen:1:1", 99L) { })
    }

    @Test
    fun aFloodOfDistinctNamesStaysBounded() {
        val c = InFlightCoalescer(maxTrackedKeys = 8)
        for (i in 0 until 100) c.begin("name$i.example.com:1:1")
        assertTrue("tracked lookups must stay bounded, was ${c.inFlight()}", c.inFlight() <= 8)
    }

    @Test
    fun clearReleasesEveryWaiter() {
        val c = InFlightCoalescer()
        val released = AtomicInteger(0)
        val leader = c.begin("q:1:1") as Role.Leader
        c.onCompleted(leader.key, leader.token) { released.incrementAndGet() }
        c.clear()
        assertEquals("a cleared lookup must not leave a follower blocked", 1, released.get())
        assertEquals(0, c.inFlight())
    }

    @Test
    fun aStaleLeaderCannotCompleteAReplacementGeneration() {
        val c = InFlightCoalescer()
        val oldLeader = c.begin("same:1:1", admissionToken = 10L) as Role.Leader
        val replacement = c.begin("same:1:1", admissionToken = 11L) as Role.Leader
        val replacementAnswer = AtomicReference<ByteArray?>(null)
        assertTrue(c.onCompleted(replacement.key, replacement.token) { replacementAnswer.set(it) })

        c.finish(oldLeader.key, oldLeader.token, byteArrayOf(1))
        assertNull("the old answer must not complete the replacement", replacementAnswer.get())

        val expected = byteArrayOf(2)
        c.finish(replacement.key, replacement.token, expected)
        assertTrue(replacementAnswer.get()?.contentEquals(expected) == true)
    }

    @Test
    fun aCompletedAdmissionRemainsJoinableUntilItsDispatcherSlotIsReleased() {
        val c = InFlightCoalescer()
        val answer = byteArrayOf(4, 5)
        val leader = c.begin("race:1:1", admissionToken = 42L) as Role.Leader
        c.finish(leader.key, leader.token, answer)

        // QueryDispatcher still reports JOIN_EXISTING for token 42 in the small window between
        // coalescer publication and slot release. That caller must receive the published answer,
        // not become a second leader that does not own a dispatcher slot.
        val follower = c.begin("race:1:1", admissionToken = 42L)
        assertTrue(follower is Role.Follower)
        follower as Role.Follower
        assertTrue(c.await(follower.key, follower.token, 100L)?.contentEquals(answer) == true)
    }

    @Test
    fun callbacksRunOutsideTheCoalescerMonitor() {
        val c = InFlightCoalescer()
        val leader = c.begin("reentrant:1:1") as Role.Leader
        var nested = false
        c.onCompleted(leader.key, leader.token) {
            // This would deadlock if finish invoked callbacks while holding the map monitor.
            nested = c.begin("other:1:1") is Role.Leader
        }
        c.finish(leader.key, leader.token, byteArrayOf(1))
        assertTrue(nested)
    }
}
