package com.adshield.pro.core

import com.adshield.pro.core.dns.DnsCachePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for cache decisions in the VPN DNS path.
 *
 * Each of these encodes a failure the previous resolver code actually had:
 *  - SERVFAIL and truncated answers were stored (blackholed domains / half answers replayed).
 *  - A second, shorter-TTL answer overwrote a longer-lived cached one.
 *  - The lifetime was taken from the first answer record instead of the whole set.
 */
class DnsCachePolicyTest {

    @Test
    fun servFailIsNeverCached() {
        val d = DnsCachePolicy.decide(responseSize = 64, rcode = 2, isTruncated = false, minAnswerTtlSeconds = 600)
        assertFalse("SERVFAIL must not be cached", d.cache)
        assertEquals(0, d.ttlSeconds)
        assertTrue(d.reason.contains("transient"))
    }

    @Test
    fun refusedAndFormErrAreNeverCached() {
        for (rcode in listOf(1, 4, 5)) {
            val d = DnsCachePolicy.decide(responseSize = 64, rcode = rcode, isTruncated = false, minAnswerTtlSeconds = 600)
            assertFalse("RCODE $rcode must not be cached", d.cache)
        }
    }

    @Test
    fun truncatedAnswerIsNeverCached() {
        val d = DnsCachePolicy.decide(responseSize = 64, rcode = 0, isTruncated = true, minAnswerTtlSeconds = 600)
        assertFalse("truncated answers must be retried over TCP, not cached", d.cache)
    }

    @Test
    fun answerShorterThanAHeaderIsNotCached() {
        val d = DnsCachePolicy.decide(responseSize = 11, rcode = 0, isTruncated = false, minAnswerTtlSeconds = 60)
        assertFalse(d.cache)
    }

    @Test
    fun positiveAnswerIsCachedWithinBounds() {
        val d = DnsCachePolicy.decide(responseSize = 100, rcode = 0, isTruncated = false, minAnswerTtlSeconds = 300)
        assertTrue(d.cache)
        assertEquals(300, d.ttlSeconds)
    }

    @Test
    fun tinyTtlIsRaisedToTheFloorAndHugeTtlIsCapped() {
        // A positive but very small TTL is raised to the floor: serving for 15s is the minimum
        // useful lifetime, and 1-second churn records would otherwise re-resolve continuously.
        assertEquals(
            DnsCachePolicy.MIN_TTL_SECONDS,
            DnsCachePolicy.decide(100, 0, false, 1).ttlSeconds
        )
        assertEquals(
            DnsCachePolicy.MAX_TTL_SECONDS,
            DnsCachePolicy.decide(100, 0, false, 604_800).ttlSeconds
        )
    }

    @Test
    fun aZeroTtlIsNeverCached() {
        // RFC 2181 section 8: TTL 0 means "valid for this transaction only". Failover and
        // load-balancing DNS use it deliberately, so clamping it up to the 15s floor kept
        // serving an address the operator had already moved away from.
        val d = DnsCachePolicy.decide(100, 0, false, 0)
        assertFalse("a zero-TTL record must not be cached", d.cache)
        assertEquals(0, d.ttlSeconds)
        assertTrue(
            "the reason must cite the rule so the decision is auditable",
            d.reason.contains("RFC 2181")
        )
    }

    @Test
    fun aZeroTtlIsNotCachedForNegativeAnswersEither() {
        val d = DnsCachePolicy.decide(100, 3, false, 0)
        assertFalse(d.cache)
    }

    @Test
    fun anUnknownTtlStillFallsBackToTheDefault() {
        // null means "we could not read a lifetime", which is different from "the record says 0".
        val d = DnsCachePolicy.decide(100, 0, false, null)
        assertTrue(d.cache)
        assertEquals(DnsCachePolicy.FALLBACK_TTL_SECONDS, d.ttlSeconds)
    }

    @Test
    fun negativeAnswerGetsAShortCeiling() {
        val d = DnsCachePolicy.decide(responseSize = 100, rcode = 3, isTruncated = false, minAnswerTtlSeconds = 3600)
        assertTrue(d.cache)
        assertEquals(DnsCachePolicy.NEGATIVE_MAX_TTL_SECONDS, d.ttlSeconds)
    }

    @Test
    fun missingTtlFallsBackRatherThanRefusing() {
        val d = DnsCachePolicy.decide(responseSize = 100, rcode = 0, isTruncated = false, minAnswerTtlSeconds = null)
        assertTrue(d.cache)
        assertEquals(DnsCachePolicy.FALLBACK_TTL_SECONDS, d.ttlSeconds)
    }

    @Test
    fun shorterNewAnswerNeverOverwritesALongerCachedOne() {
        // THE regression: previously the LRU was overwritten unconditionally, so re-asking a
        // question with a short-TTL answer destroyed a better entry that still had 900s left.
        val d = DnsCachePolicy.decide(
            responseSize = 100,
            rcode = 0,
            isTruncated = false,
            minAnswerTtlSeconds = 30,
            existingRemainingTtlSeconds = 900
        )
        assertFalse("must not shorten a better cached answer", d.cache)
        assertEquals(900, d.ttlSeconds)
        assertTrue(d.reason.contains("remaining"))
    }

    @Test
    fun longerNewAnswerDoesReplaceAShorterCachedOne() {
        val d = DnsCachePolicy.decide(
            responseSize = 100,
            rcode = 0,
            isTruncated = false,
            minAnswerTtlSeconds = 600,
            existingRemainingTtlSeconds = 20
        )
        assertTrue(d.cache)
        assertEquals(600, d.ttlSeconds)
    }
}
