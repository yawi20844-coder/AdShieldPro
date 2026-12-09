package com.adshield.pro.core.optimizer

/**
 * Ranks junk candidates by what removing them is actually worth (R7-03, Round 7).
 *
 * The list used to be sorted by size alone, which puts one 200 MB video above the 900 small cache
 * files that a user can delete without thinking. The score rewards size *and* age *and* safety, and
 * penalises anything needing confirmation, so the top of the list is the low-risk, high-return part.
 */
object CleanupValueScore {

    const val MAX_SCORE = 100

    fun score(
        sizeBytes: Long,
        ageHours: Long,
        requiresConfirmation: Boolean,
        categoryAutoDeleteSafe: Boolean,
    ): Int {
        val size = sizeBytes.coerceAtLeast(0L)
        val sizePoints = when {
            size < 64L * 1024 -> 5
            size < 1024L * 1024 -> 15
            size < 10L * 1024 * 1024 -> 28
            size < 100L * 1024 * 1024 -> 38
            else -> 45
        }
        val agePoints = ((ageHours.coerceAtLeast(0L) / 24L).toInt()).coerceIn(0, 30)
        val safetyPoints = if (categoryAutoDeleteSafe) 20 else 0
        val confirmationPenalty = if (requiresConfirmation) 20 else 0
        return (sizePoints + agePoints + safetyPoints - confirmationPenalty).coerceIn(0, MAX_SCORE)
    }

    fun reason(score: Int, requiresConfirmation: Boolean): String = when {
        requiresConfirmation -> "Needs your confirmation before removal (score $score)."
        score >= 70 -> "Large, old and safe to remove (score $score)."
        score >= 40 -> "Worth removing (score $score)."
        else -> "Minor gain (score $score)."
    }
}
