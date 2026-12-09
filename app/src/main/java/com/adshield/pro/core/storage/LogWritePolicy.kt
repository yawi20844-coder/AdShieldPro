package com.adshield.pro.core.storage

/**
 * Decides which DNS queries become *stored log rows* (finding F-03).
 *
 * Today the only bound on the query log is age: a retention window of 1–90 days. Age is the wrong
 * unit for the actual risk. A quiet phone writes a few hundred rows a day; a busy one writing
 * 3,000 rows an hour is still "7 days" of retention but tens of megabytes of SQLite, thousands of
 * inserts per hour, an ever-growing journal to prune, and Room observers that re-query the table
 * while the user is scrolling the activity screen. The cost is paid in battery and UI smoothness by
 * every user, to record the same name for the twentieth time.
 *
 * What this policy bounds, precisely:
 *
 *  - **Writes**, not facts. The daily/all-time counters and per-app tallies are updated by their own
 *    code path and are *not* affected. Only the row-per-query log is sampled, and everything skipped
 *    is counted so the UI can say so honestly.
 *  - **Repetition first, volume second.** The same `(domain, blocked)` pair inside
 *    [dedupeWindowMs] is folded into the row already stored. A page load that asks for the same
 *    analytics host forty times is one row, not forty.
 *  - **Priority rows keep a generous ceiling of their own.** Blocked and security-relevant queries
 *    are the reason the log exists, so they are never sampled away at ordinary rates — but a
 *    distinct-name storm (DGA, dictionary attack, misconfigured app) can still exhaust storage, so
 *    they have a separate, much higher cap.
 *  - **Allowed queries yield first.** Beyond the cap, allowed queries are dropped rather than
 *    blocked ones: an allowed row answers "what else did this app talk to", a blocked row answers
 *    "what did the product do for me".
 *
 * Clock and identity come from the caller, so every rule below is deterministic and unit-testable
 * on a bare JVM.
 */
class LogWritePolicy(
    private val allowedRowsPerMinute: Int = DEFAULT_ALLOWED_ROWS_PER_MINUTE,
    private val priorityRowsPerMinute: Int = DEFAULT_PRIORITY_ROWS_PER_MINUTE,
    private val dedupeWindowMs: Long = DEFAULT_DEDUPE_WINDOW_MS,
    private val maxTrackedKeys: Int = DEFAULT_MAX_TRACKED_KEYS
) {

    init {
        require(allowedRowsPerMinute > 0) { "allowedRowsPerMinute must be positive" }
        require(priorityRowsPerMinute > 0) { "priorityRowsPerMinute must be positive" }
        require(dedupeWindowMs > 0L) { "dedupeWindowMs must be positive" }
        require(maxTrackedKeys > 0) { "maxTrackedKeys must be positive" }
    }

    enum class Verdict {
        /** Write the row. */
        PERSIST,

        /** A row for this domain inside the dedupe window already exists; do not write another. */
        FOLDED_REPEAT,

        /** The per-minute ceiling for this class of row is reached; the query is counted, not stored. */
        SUPPRESSED_RATE
    }

    data class Decision(
        val verdict: Verdict,
        val priority: Boolean,
        /** True when this decision means the stored log no longer contains every query. */
        val logIsIncomplete: Boolean,
        val reason: String
    )

    /** Snapshot for the activity screen's footnote. Never claims a total it did not count. */
    data class Counters(
        val persisted: Long,
        val foldedRepeats: Long,
        val suppressed: Long
    ) {
        val isComplete: Boolean get() = foldedRepeats == 0L && suppressed == 0L

        fun footnote(): String = when {
            isComplete -> "Showing every query."
            suppressed > 0L ->
                "Showing every blocked query plus a sample of allowed ones. " +
                    "$suppressed allowed queries in busy periods were counted but not listed; " +
                    "$foldedRepeats repeats were folded."
            else ->
                "Repeated queries for the same name are folded into one row " +
                    "($foldedRepeats folded so far). Totals and per-app counts are exact."
        }
    }

    private data class SeenRow(val lastPersistedMs: Long, val priority: Boolean)

    private val seen = LinkedHashMap<String, SeenRow>()
    private var windowStartedMs = Long.MIN_VALUE
    private var allowedInWindow = 0
    private var priorityInWindow = 0
    private var persisted = 0L
    private var foldedRepeats = 0L
    private var suppressed = 0L

    /**
     * @param domain normalised query name (may be empty when it could not be parsed)
     * @param blocked whether the rule engine blocked this query
     * @param securityRelevant whether a detector flagged the name (threat/phishing/crypto-mining,
     *        CNAME cloaking, anomaly lead) — such rows are never allowed to be sampled away
     *        silently; they are treated as priority rows.
     * @param nowMs wall clock supplied by the caller
     */
    fun decide(
        domain: String,
        blocked: Boolean,
        securityRelevant: Boolean,
        nowMs: Long
    ): Decision {
        val priority = blocked || securityRelevant
        rollWindowIfNeeded(nowMs)

        val key = (if (blocked) "B|" else "A|") + domain
        if (domain.isNotEmpty()) {
            val previous = seen[key]
            if (previous != null && nowMs - previous.lastPersistedMs < dedupeWindowMs) {
                foldedRepeats++
                return Decision(
                    Verdict.FOLDED_REPEAT,
                    priority,
                    logIsIncomplete = true,
                    reason = "repeat of '$domain' within ${dedupeWindowMs / 1000}s folded into the stored row"
                )
            }
        }

        if (priority) {
            if (priorityInWindow >= priorityRowsPerMinute) {
                suppressed++
                return Decision(
                    Verdict.SUPPRESSED_RATE,
                    priority = true,
                    logIsIncomplete = true,
                    reason = "priority ceiling $priorityRowsPerMinute/min reached; row counted, not stored"
                )
            }
            priorityInWindow++
        } else {
            if (allowedInWindow >= allowedRowsPerMinute) {
                suppressed++
                return Decision(
                    Verdict.SUPPRESSED_RATE,
                    priority = false,
                    logIsIncomplete = true,
                    reason = "allowed-row ceiling $allowedRowsPerMinute/min reached; row counted, not stored"
                )
            }
            allowedInWindow++
        }

        if (domain.isNotEmpty()) {
            seen[key] = SeenRow(nowMs, priority)
            if (seen.size > maxTrackedKeys) {
                // Bound memory on hostile name volumes: forget the oldest entry we no longer need.
                val oldest = seen.entries.minByOrNull { it.value.lastPersistedMs }
                if (oldest != null) seen.remove(oldest.key)
            }
        }
        persisted++
        return Decision(Verdict.PERSIST, priority, logIsIncomplete = foldedRepeats > 0L || suppressed > 0L, reason = "stored")
    }

    fun counters(): Counters = Counters(persisted, foldedRepeats, suppressed)

    /** Clears per-window and dedupe state; cumulative counters are kept so the UI footnote stays honest. */
    fun resetWindow() {
        seen.clear()
        windowStartedMs = Long.MIN_VALUE
        allowedInWindow = 0
        priorityInWindow = 0
    }

    /** Clears everything, including counters — only for a user-initiated statistics wipe. */
    fun resetAll() {
        resetWindow()
        persisted = 0L
        foldedRepeats = 0L
        suppressed = 0L
    }

    private fun rollWindowIfNeeded(nowMs: Long) {
        if (windowStartedMs == Long.MIN_VALUE) {
            windowStartedMs = nowMs
            return
        }
        if (nowMs - windowStartedMs >= 60_000L || nowMs < windowStartedMs) {
            windowStartedMs = nowMs
            allowedInWindow = 0
            priorityInWindow = 0
        }
    }

    companion object {
        /** Four allowed rows every two seconds is far above the observed average and far below a burst. */
        const val DEFAULT_ALLOWED_ROWS_PER_MINUTE = 120

        /**
         * Higher ceiling for blocked/security rows. Chosen so an ordinary ad-heavy page (dozens of
         * blocked names) is recorded completely, while a distinct-name storm still cannot fill the
         * disk: 600 rows/minute is under 1 MB/hour of text at typical row size.
         */
        const val DEFAULT_PRIORITY_ROWS_PER_MINUTE = 600

        const val DEFAULT_DEDUPE_WINDOW_MS = 30_000L
        const val DEFAULT_MAX_TRACKED_KEYS = 4_096
    }
}
