package com.adshield.pro.core.eval

import java.util.Locale

/**
 * Decides what a failed background run should do next (R8-03, Round 8).
 *
 * `Result.retry()` on every failure turns a deleted list URL or a permanent 404 into an endless
 * loop that wakes the device forever. Transient problems deserve a retry; permanent ones do not.
 */
object WorkRetryPolicy {

    enum class Action { RETRY, ABANDON }

    data class Outcome(val action: Action, val reason: String, val attempt: Int)

    const val MAX_ATTEMPTS = 4

    /**
     * @param message the failure text, as produced by the sync layer
     * @param runAttemptCount WorkManager's attempt counter (0 on the first run)
     */
    fun decide(message: String, runAttemptCount: Int, httpCode: Int? = null): Outcome {
        val attempt = runAttemptCount.coerceAtLeast(0)
        if (attempt >= MAX_ATTEMPTS) {
            return Outcome(Action.ABANDON, "Stopped after ${attempt + 1} attempts; the next scheduled run will try again.", attempt)
        }
        val lower = message.lowercase()
        val permanent = httpCode in 400..499 && httpCode != 408 && httpCode != 429
        val looksPermanent = permanent ||
            lower.contains("insecure") ||
            lower.contains("zero valid") ||
            lower.contains("collapsed") ||
            lower.contains("error page") ||
            lower.contains("safety") ||
            lower.contains("not a valid")
        if (looksPermanent) {
            return Outcome(
                Action.ABANDON,
                "Not retrying: ${message.take(120)}. The next scheduled run will try again.",
                attempt,
            )
        }
        return Outcome(
            Action.RETRY,
            String.format(Locale.ROOT, "Retrying later (attempt %d of %d): %s", attempt + 1, MAX_ATTEMPTS, message.take(120)),
            attempt,
        )
    }
}
