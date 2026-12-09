package com.adshield.pro.core

import com.adshield.pro.core.dns.UpstreamFallbackLadder
import com.adshield.pro.core.dns.UpstreamFallbackLadder.Endpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-19 / EV-032 - fail over between encrypted resolvers, never silently to plaintext. */
class UpstreamFallbackLadderTest {

    private val doh = Endpoint("doh-primary", "doh", encrypted = true, priority = 1)
    private val dot = Endpoint("dot-secondary", "dot", encrypted = true, priority = 2)
    private val plain = Endpoint("udp-legacy", "udp", encrypted = false, priority = 3)

    private fun ladder() = UpstreamFallbackLadder(listOf(plain, dot, doh))

    @Test
    fun priorityOrderIsRespected() {
        val ladder = ladder()
        assertEquals(listOf(doh, dot), ladder.order(nowMs = 0))
        assertEquals(doh, ladder.primary(nowMs = 0))
    }

    @Test
    fun plaintextIsExcludedUnlessExplicitlyAllowed() {
        val ladder = ladder()
        assertFalse(ladder.order(0).contains(plain))
        assertTrue(ladder.order(0, allowPlaintext = true).contains(plain))
        assertEquals(doh, ladder.order(0, allowPlaintext = true).first())
    }

    @Test
    fun failingEndpointIsDemotedAfterThreshold() {
        val ladder = UpstreamFallbackLadder(listOf(doh, dot), failureThreshold = 2)
        ladder.recordFailure(doh.id, 0)
        assertEquals(doh, ladder.primary(0))
        ladder.recordFailure(doh.id, 0)
        assertEquals(dot, ladder.primary(0))
        assertEquals(listOf(dot, doh), ladder.order(0).take(2))
    }

    @Test
    fun successClearsCooldownAndFailureCount() {
        val ladder = UpstreamFallbackLadder(listOf(doh, dot), failureThreshold = 1)
        ladder.recordFailure(doh.id, 0)
        assertEquals(dot, ladder.primary(0))
        ladder.recordSuccess(doh.id, latencyMs = 40, nowMs = 1_000)
        assertEquals(doh, ladder.primary(1_000))
        assertEquals(0, ladder.statuses(1_000).first { it.endpoint == doh }.consecutiveFailures)
    }

    @Test
    fun cooldownExpiresOnItsOwn() {
        val ladder = UpstreamFallbackLadder(listOf(doh, dot), failureThreshold = 1, baseCooldownMs = 5_000)
        ladder.recordFailure(doh.id, 0)
        assertEquals(dot, ladder.primary(0))
        assertEquals(doh, ladder.primary(6_000))
    }

    @Test
    fun backoffGrowsAndIsCapped() {
        val ladder = UpstreamFallbackLadder(
            listOf(doh),
            failureThreshold = 1,
            baseCooldownMs = 10_000,
            maxCooldownMs = 25_000,
        )
        ladder.recordFailure(doh.id, 0)
        val first = ladder.statuses(0).single().cooldownUntilMs
        ladder.recordFailure(doh.id, 0)
        val second = ladder.statuses(0).single().cooldownUntilMs
        ladder.recordFailure(doh.id, 0)
        val third = ladder.statuses(0).single().cooldownUntilMs
        assertEquals(10_000L, first)
        assertEquals(20_000L, second)
        assertEquals(25_000L, third)
    }

    @Test
    fun everyEndpointCoolingMeansNoPrimary() {
        val ladder = UpstreamFallbackLadder(listOf(doh, dot), failureThreshold = 1)
        ladder.recordFailure(doh.id, 0)
        ladder.recordFailure(dot.id, 0)
        assertNull(ladder.primary(0))
        assertEquals(2, ladder.order(0).size)
    }

    @Test
    fun latencyIsAveragedWithAnEwma() {
        val ladder = UpstreamFallbackLadder(listOf(doh))
        ladder.recordSuccess(doh.id, 100, 0)
        ladder.recordSuccess(doh.id, 200, 1)
        // 100*0.7 + 200*0.3 = 130
        assertEquals(130.0, ladder.statuses(1).single().averageLatencyMs!!, 0.0001)
    }

    @Test
    fun resetRestoresInitialOrder() {
        val ladder = UpstreamFallbackLadder(listOf(doh, dot), failureThreshold = 1)
        ladder.recordFailure(doh.id, 0)
        ladder.reset()
        assertEquals(doh, ladder.primary(0))
    }
}
