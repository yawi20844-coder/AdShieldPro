package com.adshield.pro.core

import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidenceMath
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for evidence decay.
 *
 * Defect pinned: `freshness` computed age as `(nowMs - observedAtMs).coerceAtLeast(0L)`, so an
 * observation dated in the FUTURE was read as age zero and earned full freshness. A wrong device
 * clock - routine on Android after a battery pull or a failed NTP sync - would then make every new
 * observation immune to decay. Measured: a record dated ten years ahead scored freshness 1.0 and
 * full confidence 0.675.
 *
 * An observation that claims to come from the future is not more credible than one from now. It
 * carries a timestamp we cannot interpret, so it earns no trust - except for a small allowance
 * covering ordinary jitter between the resolver and the analysis pass, which observe the same
 * event milliseconds apart.
 */
class EvidenceFreshnessTest {

    private val now = 1_000_000_000_000L
    private val day = 86_400_000L

    private fun record(
        at: Long,
        source: EvidenceSource = EvidenceSource.DNS_OBSERVATION,
        weight: Double = 0.9
    ) = EvidenceRecord(
        EvidenceKind.OBSERVED, source, "s", "d", EvidencePolarity.SUPPORTS, weight, at, "x.example"
    )

    @Test
    fun currentEvidenceIsFullyFresh() {
        assertEquals(1.0, EvidenceMath.freshness(record(now), now), 1e-9)
    }

    @Test
    fun evidenceDecaysByOneHalfPerHalfLife() {
        // DNS observation half-life is 3 days.
        assertEquals(0.5, EvidenceMath.freshness(record(now - 3 * day), now), 1e-6)
        assertEquals(0.25, EvidenceMath.freshness(record(now - 6 * day), now), 1e-6)
    }

    @Test
    fun futureDatedEvidenceEarnsNoFreshness() {
        assertEquals(
            "evidence dated 100 days ahead must not be fresh",
            0.0, EvidenceMath.freshness(record(now + 100 * day), now), 1e-9
        )
        assertEquals(
            "evidence dated 10 years ahead must not be fresh",
            0.0, EvidenceMath.freshness(record(now + 3650 * day), now), 1e-9
        )
    }

    @Test
    fun aForwardClockCannotMakeEveryObservationImmuneToDecay() {
        val futureOnly = listOf(record(now + 3650 * day))
        assertEquals(
            "a forward device clock must not grant full confidence",
            0.0, EvidenceMath.combinedConfidence(futureOnly, now), 1e-9
        )
    }

    @Test
    fun ordinaryClockJitterIsStillTolerated() {
        // Two components observing the same event milliseconds apart must not lose the signal.
        assertEquals(
            "a few milliseconds of skew is normal",
            1.0, EvidenceMath.freshness(record(now + 100), now), 1e-9
        )
        assertTrue(
            "within the allowance, freshness stays usable",
            EvidenceMath.freshness(record(now + EvidenceMath.MAX_FUTURE_SKEW_MS - 1), now) > 0.99
        )
    }

    @Test
    fun theAllowanceBoundaryIsExact() {
        assertEquals(1.0, EvidenceMath.freshness(record(now + EvidenceMath.MAX_FUTURE_SKEW_MS), now), 1e-9)
        assertEquals(
            "one millisecond beyond the allowance is not trusted",
            0.0, EvidenceMath.freshness(record(now + EvidenceMath.MAX_FUTURE_SKEW_MS + 1), now), 1e-9
        )
    }

    @Test
    fun structuralEvidenceBarelyDecays() {
        // Code-level facts (a deprecated algorithm) stay true for years; the half-life is 10 years.
        val tenYears = 3650 * day
        val stillStrong = EvidenceMath.freshness(
            record(now - tenYears, source = EvidenceSource.APK_STATIC_ANALYSIS), now
        )
        assertTrue("structural facts decay slowly, was $stillStrong", stillStrong > 0.4)
    }

    @Test
    fun noClockSuppliedKeepsTheHistoricalBehaviour() {
        // nowMs = Long.MIN_VALUE is the documented "no clock" sentinel and must not decay anything.
        val c = EvidenceMath.combinedConfidence(listOf(record(now)), Long.MIN_VALUE)
        assertTrue("the no-clock path must still produce confidence", c > 0.0)
    }
}
