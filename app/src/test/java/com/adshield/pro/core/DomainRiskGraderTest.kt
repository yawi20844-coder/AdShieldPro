package com.adshield.pro.core

import com.adshield.pro.core.intel.DomainRiskGrader
import com.adshield.pro.core.intel.DomainRiskGrader.Signals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-09 / EV-022 - one explainable grade, with the user's allowlist always winning. */
class DomainRiskGraderTest {

    @Test
    fun userAllowlistOverridesEveryHeuristic() {
        val grade = DomainRiskGrader.grade(
            Signals(onThreatList = true, onAdBlockList = true, userAllowlisted = true),
        )
        assertEquals(0, grade.score)
        assertEquals("trusted", grade.band)
        assertEquals("allow", grade.action)
        assertEquals("certain", grade.confidence)
    }

    @Test
    fun threatListDomainIsHighRisk() {
        val grade = DomainRiskGrader.grade(Signals(onThreatList = true))
        assertTrue(grade.score >= 70)
        assertEquals("high", grade.band)
        assertEquals("block", grade.action)
        assertTrue(grade.reasons.any { it.contains("threat/malware") })
    }

    @Test
    fun cleanDomainIsMinimalAndSaysSo() {
        val grade = DomainRiskGrader.grade(Signals())
        assertEquals(0, grade.score)
        assertEquals("minimal", grade.band)
        assertEquals("allow", grade.action)
        assertTrue(grade.reasons.any { it.contains("Not on a known threat list") })
        assertEquals("low", grade.confidence)
    }

    @Test
    fun freshLookalikeDomainAddsUp() {
        val grade = DomainRiskGrader.grade(
            Signals(
                onAdBlockList = true,
                domainAgeDays = 3,
                homoglyphDistance = 1,
                anomalyScore = 0.8,
            ),
        )
        assertTrue("score was ${grade.score}", grade.score >= 70)
        assertTrue(grade.reasons.any { it.contains("day(s) ago") })
        assertTrue(grade.reasons.any { it.contains("protected brand") })
        assertTrue(grade.reasons.any { it.contains("anomaly score") })
        assertEquals("high", grade.confidence)
    }

    @Test
    fun subdomainFanoutIsExplained() {
        val grade = DomainRiskGrader.grade(Signals(onAdBlockList = true, subdomainFanout = 500))
        assertTrue(grade.reasons.any { it.contains("500 distinct subdomains") })
    }

    @Test
    fun fastFluxVolatilityAddsRisk() {
        val base = DomainRiskGrader.grade(Signals(onAdBlockList = true))
        val flux = DomainRiskGrader.grade(Signals(onAdBlockList = true, ttlVolatility = 2.0))
        assertTrue(flux.score > base.score)
        assertTrue(flux.reasons.any { it.contains("fast-flux") })
    }

    @Test
    fun mediumBandAsksForReview() {
        val grade = DomainRiskGrader.grade(Signals(onAdBlockList = true, domainAgeDays = 5, anomalyScore = 0.5))
        assertEquals("medium", grade.band)
        assertEquals("review", grade.action)
    }

    @Test
    fun scoreIsAlwaysBounded() {
        val grade = DomainRiskGrader.grade(
            Signals(
                onThreatList = true,
                onAdBlockList = true,
                category = "MALWARE",
                domainAgeDays = 1,
                homoglyphDistance = 1,
                anomalyScore = 1.0,
                ttlVolatility = 5.0,
                subdomainFanout = 10_000,
            ),
        )
        assertTrue(grade.score in 0..100)
        assertEquals(100, grade.score)
        assertTrue(grade.reasons.any { it.contains("malware") })
    }
}
