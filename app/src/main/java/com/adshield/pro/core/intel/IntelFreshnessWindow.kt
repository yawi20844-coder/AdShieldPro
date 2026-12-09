package com.adshield.pro.core.intel

/**
 * Answers "is this intelligence still worth acting on?" (R12-06, Round 12).
 *
 * A malicious-domain feed from today is useful; the same feed from last quarter is a suggestion.
 * Different evidence ages at different rates, and decisions should be able to say "too old to judge"
 * rather than treating silence as clearance.
 */
object IntelFreshnessWindow {

    enum class Kind(val maxAgeHours: Long) {
        MALWARE_DOMAIN(72),
        PHISHING_HOST(96),
        TRACKER(24 * 30),
        LOOKALIKE(24 * 14),
        BEHAVIOURAL_LEAD(72),
    }

    enum class Verdict { FRESH, AGEING, EXPIRED }

    data class Result(val verdict: Verdict, val ageHours: Long, val reason: String) {
        val usable: Boolean get() = verdict != Verdict.EXPIRED
    }

    fun evaluate(kind: Kind, observedAtEpochMs: Long, nowEpochMs: Long): Result {
        val ageMs = (nowEpochMs - observedAtEpochMs).coerceAtLeast(0L)
        val ageHours = ageMs / (60L * 60L * 1000L)
        val max = kind.maxAgeHours
        val verdict = when {
            ageHours <= max / 2 -> Verdict.FRESH
            ageHours <= max -> Verdict.AGEING
            else -> Verdict.EXPIRED
        }
        val reason = when (verdict) {
            Verdict.FRESH -> "Within the ${max}h window for ${kind.name.lowercase().replace('_', ' ')}."
            Verdict.AGEING -> "Half of the ${max}h window has passed; treat with less weight."
            Verdict.EXPIRED -> "Older than the ${max}h window: too old to act on without a new sighting."
        }
        return Result(verdict, ageHours, reason)
    }
}
