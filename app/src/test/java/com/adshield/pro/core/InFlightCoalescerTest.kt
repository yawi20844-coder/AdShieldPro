package com.adshield.pro.core

import com.adshield.pro.core.dns.InFlightCoalescer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for DNS look-up coalescing.
 *
 * Defect pinned: every packet launched its own coroutine and every one of them ran a full upstream
 * round trip, even for the same name at the same instant. A page load repeats each subresource
 * name, and several apps ask for the same tracker name within a second, so a burst of N identical
 * queries meant N upstream lookups for one answer - exactly when the network is already struggling.
 *
 * The first version of this fix only *detected* the duplicate (it returned JOIN_EXISTING) and then
 * resolved anyway, so the declared behaviour was not delivered. These tests assert the observable
 * property instead of the intent: N concurrent identical queries must cost exactly ONE lookup.
 */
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
                when (c.begin("ads.example.com:1:1")) {
                    is InFlightCoalescer.Role.Leader -> {
                        leaders.incrementAndGet()
                        Thread.sleep(30)   // stand in for the upstream round trip
                        c.finish("ads.example.com:1:1", answer)
                    }
                    is InFlightCoalescer.Role.Follower -> {
                        followers.incrementAndGet()
                        c.await("ads.example.com:1:1", 2_000L)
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
        assertEquals(InFlightCoalescer.Role.Leader("x:1:1"), c.begin("x:1:1"))

        val t = Thread {
            c.begin("x:1:1")
            got.set(c.await("x:1:1", 2_000L))
        }
        t.start()
        Thread.sleep(60)
        c.finish("x:1:1", answer)
        t.join(5_000L)

        assertTrue("the follower must be handed the leader's bytes", got.get()?.contentEquals(answer) == true)
    }

    @Test
    fun aFailedLeaderMakesFollowersRetryRatherThanShareTheFailure() {
        // One cancelled coroutine should not fail a lookup it never attempted.
        val c = InFlightCoalescer()
        val sawNull = AtomicReference<Boolean?>(null)
        c.begin("y:1:1")
        val t = Thread {
            c.begin("y:1:1")
            sawNull.set(c.await("y:1:1", 2_000L) == null)
        }
        t.start()
        Thread.sleep(60)
        c.finish("y:1:1", null)
        t.join(5_000L)
        assertEquals(true, sawNull.get())
    }

    @Test
    fun aFollowerTimesOutInsteadOfWaitingForever() {
        // If the leader is cancelled between the upstream call and its finally, followers must not
        // hang for the life of the service.
        val c = InFlightCoalescer()
        c.begin("z:1:1")
        val start = System.currentTimeMillis()
        val result = c.await("z:1:1", 120L)
        val elapsed = System.currentTimeMillis() - start
        assertNull(result)
        assertTrue("must return near the timeout, took ${elapsed}ms", elapsed >= 100L && elapsed < 2_000L)
    }

    @Test
    fun finishIsIdempotentAndAWokenFollowerIsNotWokenTwice() {
        val c = InFlightCoalescer()
        val calls = AtomicInteger(0)
        val answer = byteArrayOf(7)
        c.begin("a:1:1")
        c.onCompleted("a:1:1") { calls.incrementAndGet() }
        c.finish("a:1:1", answer)
        c.finish("a:1:1", answer)
        assertEquals("a follower must be woken exactly once", 1, calls.get())
    }

    @Test
    fun onCompletedFiresImmediatelyForAnAlreadyFinishedLeader() {
        val c = InFlightCoalescer()
        val answer = byteArrayOf(5, 5)
        c.begin("b:1:1")
        c.finish("b:1:1", answer)
        val got = AtomicReference<ByteArray?>(null)
        assertTrue(c.onCompleted("b:1:1") { got.set(it) })
        assertTrue(got.get()?.contentEquals(answer) == true)
    }

    @Test
    fun afterCompletionTheNextCallerLeadsAgain() {
        // A completed lookup must not permanently shadow the name: the next query is a real one.
        val c = InFlightCoalescer()
        c.begin("k:1:1")
        c.finish("k:1:1", byteArrayOf(1))
        assertTrue(c.begin("k:1:1") is InFlightCoalescer.Role.Leader)
    }

    @Test
    fun differentKeysDoNotBlockEachOther() {
        val c = InFlightCoalescer()
        assertTrue(c.begin("a:1:1") is InFlightCoalescer.Role.Leader)
        assertTrue(c.begin("b:1:1") is InFlightCoalescer.Role.Leader)
        assertTrue(c.begin("a:28:1") is InFlightCoalescer.Role.Leader)
        assertEquals(3, c.inFlight())
    }

    @Test
    fun anUnknownKeyHasNothingToWaitFor() {
        val c = InFlightCoalescer()
        assertNull(c.await("never-seen:1:1", 50L))
        assertFalse(c.onCompleted("never-seen:1:1") { })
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
        c.begin("q:1:1")
        c.onCompleted("q:1:1") { released.incrementAndGet() }
        c.clear()
        assertEquals("a cleared lookup must not leave a follower blocked", 1, released.get())
        assertEquals(0, c.inFlight())
    }
}
