package com.adshield.pro.core

import com.adshield.pro.core.dns.DnsCachePolicy
import com.adshield.pro.core.dns.TtlAdvisor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-06 / EV-019 - narrow-only cache advice derived from real TTLs. */
class TtlAdvisorTest {

    @Test
    fun thinSampleKeepsCurrentBounds() {
        val advice = TtlAdvisor.advise(listOf(60, 120, 300), currentHitRate = 0.4)
        assertFalse(advice.sufficient)
        assertEquals(DnsCachePolicy.MIN_TTL_SECONDS, advice.minTtlSeconds)
        assertEquals(DnsCachePolicy.MAX_TTL_SECONDS, advice.maxTtlSeconds)
        assertTrue(advice.rationale.contains("TTL sample"))
    }

    @Test
    fun shortTtlNetworkGetsATightCeiling() {
        val advice = TtlAdvisor.advise(List(40) { 60 }, currentHitRate = 0.5)
        assertTrue(advice.sufficient)
        assertEquals(60, advice.minTtlSeconds)
        assertEquals(240, advice.maxTtlSeconds)
        assertTrue(advice.maxTtlSeconds >= advice.minTtlSeconds)
    }

    @Test
    fun longTtlNetworkIsCappedAtThePolicyCeiling() {
        val advice = TtlAdvisor.advise(List(40) { 86_400 }, currentHitRate = 0.5)
        assertEquals(300, advice.minTtlSeconds)
        assertEquals(DnsCachePolicy.MAX_TTL_SECONDS, advice.maxTtlSeconds)
    }

    @Test
    fun tinyTtlsCannotDropBelowThePolicyFloor() {
        val advice = TtlAdvisor.advise(List(30) { 2 }, currentHitRate = 0.3)
        assertEquals(DnsCachePolicy.MIN_TTL_SECONDS, advice.minTtlSeconds)
        assertTrue(advice.maxTtlSeconds >= advice.minTtlSeconds)
    }

    @Test
    fun alwaysInsideSafetyEnvelope() {
        val odd = listOf(0, 1, 5, 30, 900, 3_600, 86_400, 400_000) + List(20) { 45 }
        val advice = TtlAdvisor.advise(odd, currentHitRate = 0.9)
        assertTrue(advice.maxTtlSeconds <= DnsCachePolicy.MAX_TTL_SECONDS)
        assertTrue(advice.minTtlSeconds >= DnsCachePolicy.MIN_TTL_SECONDS)
        assertTrue(advice.maxTtlSeconds >= advice.minTtlSeconds)
    }

    @Test
    fun lowHitRateOnLongTtlNetworkProjectsGain() {
        val advice = TtlAdvisor.advise(List(40) { 300 }, currentHitRate = 0.1, currentMax = 60)
        assertNotNull(advice.projectedHitRateGain)
        assertTrue(advice.projectedHitRateGain!! > 0.0)
        assertTrue(advice.rationale.contains("effective"))
    }

    @Test
    fun healthyHitRateGetsNoSpeculativeGain() {
        val advice = TtlAdvisor.advise(List(40) { 300 }, currentHitRate = 0.9)
        assertNull(advice.projectedHitRateGain)
    }

    @Test
    fun percentileIsNearestRank() {
        val values = (1..100).toList()
        assertEquals(1, TtlAdvisor.percentile(values, 0.0))
        assertEquals(100, TtlAdvisor.percentile(values, 1.0))
        assertEquals(50, TtlAdvisor.percentile(values, 0.5))
        assertEquals(0, TtlAdvisor.percentile(emptyList(), 0.5))
        assertEquals(7, TtlAdvisor.percentile(listOf(7), 0.9))
    }

    @Test
    fun medianIsReportedToTheUser() {
        val advice = TtlAdvisor.advise(List(40) { 120 }, currentHitRate = 0.5)
        assertEquals(120, advice.observedMedianSeconds)
    }
}
