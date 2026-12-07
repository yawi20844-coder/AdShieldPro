package com.adshield.pro.core.presentation

import com.adshield.pro.core.evidence.Severity

/**
 * RISK INDEX — a single number that summarises a set of findings.
 *
 * Why this is not a "security score": it measures *how much unresolved evidence of harm exists
 * right now*, not how good the user's security posture is. Those are different claims and only the
 * first one can be derived from findings. The UI labels it "RISK INDEX" for that reason.
 *
 * The formula is deliberately simple and auditable:
 *   - the worst finding dominates (square-root damping so one CRITICAL is not lost among many lows)
 *   - volume adds, but sub-linearly, and is capped
 *   - rejected hostile answers add a fixed, small amount capped at 15%
 * A single CRITICAL finding can never be diluted to look safe by a hundred INFO findings.
 */
object RiskIndex {

    const val MAX_WEIGHT = 4.0

    /** Severity weight: a CRITICAL weighs 4x a LOW, matching how they should affect urgency. */
    fun weight(severity: Severity): Double = severity.rank.toDouble()

    /**
     * @param findings severities present
     * @param rejectedAnswers hostile/malformed answers rejected this session
     * @return 0..1 risk index
     */
    fun compute(findings: List<Severity>, rejectedAnswers: Long = 0L): Double {
        val severityRisk = if (findings.isEmpty()) 0.0 else {
            val worst = findings.maxOf { weight(it) } / MAX_WEIGHT
            // sqrt damping: the worst finding anchors the index, the rest add less each time.
            val total = findings.sumOf { weight(it) } / MAX_WEIGHT
            val volumeBonus = (kotlin.math.sqrt(total) - kotlin.math.sqrt(worst)) * 0.15
            (worst + volumeBonus).coerceIn(0.0, 1.0)
        }
        // Hostile answers are real attacked-surface evidence, but bounded so a noisy network
        // cannot pin the index at 100% on its own.
        val rejectedRisk = (rejectedAnswers.coerceAtMost(20L) / 20.0) * 0.15
        return (severityRisk + rejectedRisk).coerceIn(0.0, 1.0)
    }

    /**
     * The honest caption for the gauge. Never "you are 87% secure" — that claim cannot be derived
     * from findings, and phrasing it that way is how security products mislead people.
     */
    fun caption(index: Double): String = when {
        index >= 0.75 -> "active concern"
        index >= 0.5 -> "review needed"
        index >= 0.25 -> "watch"
        else -> "quiet"
    }

    /** Rolling history capped at [maxPoints] so memory stays bounded on a long session. */
    fun pushTrend(history: List<Float>, value: Float, maxPoints: Int = 32): List<Float> {
        val updated = history + value.coerceIn(0f, 1f)
        return if (updated.size > maxPoints) updated.takeLast(maxPoints) else updated
    }
}
