package com.adshield.pro.core.intel

import kotlin.math.pow

/**
 * Lets old intelligence lose weight instead of staying true forever (R12-02, Round 12).
 *
 * A blocklist entry from three years ago is a guess; one re-confirmed yesterday is evidence. A
 * half-life means a stale entry fades rather than flipping from "blocked" to "trusted", and the
 * fade is visible so the user is never told something is fresh when it is not.
 */
object ReputationDecay {

    /** Reputation halves every 45 days of no re-confirmation. */
    const val HALF_LIFE_DAYS = 45.0
    const val DAY_MS = 24L * 60L * 60L * 1000L

    fun decayed(strength: Double, ageMs: Long): Double {
        val initial = strength.coerceIn(0.0, 1.0)
        if (ageMs <= 0L) return initial
        val halfLives = ageMs.toDouble() / (HALF_LIFE_DAYS * DAY_MS)
        return (initial * 0.5.pow(halfLives)).coerceIn(0.0, 1.0)
    }

    fun band(decayedStrength: Double): String = when {
        decayedStrength >= 0.75 -> "current"
        decayedStrength >= 0.40 -> "ageing"
        decayedStrength >= 0.15 -> "stale"
        else -> "expired"
    }

    fun describe(decayedStrength: Double, ageDays: Int): String =
        "Confidence ${(decayedStrength * 100).toInt()}% after $ageDays day(s): ${band(decayedStrength)}."
}
