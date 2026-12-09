package com.adshield.pro.core.optimizer

import java.util.Locale

/**
 * Stops a clean-up run from becoming a storage incident (R7-01, Round 7).
 *
 * The dangerous case is not a user ticking boxes; it is a background run after a bad scan, when
 * thousands of files look like junk at once. This sets a soft budget that background runs respect
 * and a hard ceiling that even an interactive run cannot cross without being split.
 */
object CleanupBudgetGuard {

    enum class Action { PROCEED, LIMIT_TO_BUDGET, REFUSE }

    data class Verdict(
        val action: Action,
        val allowedFiles: Int,
        val allowedBytes: Long,
        val reason: String,
    ) {
        val canDeleteAnything: Boolean get() = action != Action.REFUSE
    }

    const val SOFT_MAX_FILES = 2_000
    const val SOFT_MAX_BYTES = 2L * 1024 * 1024 * 1024 // 2 GB
    const val HARD_MAX_FILES = 5_000
    const val HARD_MAX_BYTES = 5L * 1024 * 1024 * 1024 // 5 GB

    /**
     * @param automatic true for scheduled/background cleaning, which must never exceed the soft budget
     */
    fun review(selectedFiles: Int, selectedBytes: Long, automatic: Boolean): Verdict {
        val files = selectedFiles.coerceAtLeast(0)
        val bytes = selectedBytes.coerceAtLeast(0L)

        if (files > HARD_MAX_FILES || bytes > HARD_MAX_BYTES) {
            return Verdict(
                Action.REFUSE,
                allowedFiles = 0,
                allowedBytes = 0,
                reason = String.format(
                    Locale.ROOT,
                    "This run covers %d files (%.1f GB), beyond the %d-file / %d GB safety ceiling. Clean in smaller batches.",
                    files,
                    bytes / (1024.0 * 1024.0 * 1024.0),
                    HARD_MAX_FILES,
                    HARD_MAX_BYTES / (1024L * 1024L * 1024L),
                ),
            )
        }
        val overSoft = files > SOFT_MAX_FILES || bytes > SOFT_MAX_BYTES
        if (overSoft && automatic) {
            return Verdict(
                Action.LIMIT_TO_BUDGET,
                allowedFiles = SOFT_MAX_FILES,
                allowedBytes = SOFT_MAX_BYTES,
                reason = String.format(
                    Locale.ROOT,
                    "Background clean stopped at %d files / %d MB; the rest waits for you to ask.",
                    SOFT_MAX_FILES,
                    SOFT_MAX_BYTES / (1024L * 1024L),
                ),
            )
        }
        return Verdict(Action.PROCEED, files, bytes, "")
    }
}
