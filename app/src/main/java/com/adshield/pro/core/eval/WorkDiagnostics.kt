package com.adshield.pro.core.eval

import java.util.Locale

/**
 * A short, honest record of what background work did (R8-05, Round 8).
 *
 * When a user says "it stopped updating", the only evidence used to be a log line. This keeps the
 * last few run outcomes in memory - counts and reasons, no domains - and turns them into the two
 * sentences a support reply needs.
 */
class WorkDiagnostics(private val capacity: Int = DEFAULT_CAPACITY) {

    enum class Outcome { SUCCESS, DEFERRED, RETRIED, ABANDONED }

    data class Run(
        val name: String,
        val outcome: Outcome,
        val detail: String,
        val atEpochMs: Long,
    )

    private val runs = ArrayDeque<Run>()

    fun record(name: String, outcome: Outcome, detail: String, atEpochMs: Long = System.currentTimeMillis()) {
        runs.addLast(Run(name, outcome, detail.take(160), atEpochMs))
        while (runs.size > capacity) runs.removeFirst()
    }

    fun latest(): Run? = runs.lastOrNull()

    fun recent(limit: Int = 5): List<Run> = runs.toList().takeLast(limit.coerceAtLeast(0)).reversed()

    fun summary(): String {
        if (runs.isEmpty()) return "Background work has not run yet."
        val last = runs.last()
        val failures = runs.count { it.outcome == Outcome.RETRIED || it.outcome == Outcome.ABANDONED }
        return String.format(
            Locale.ROOT,
            "%d run(s) recorded, %d needing attention. Last: %s %s%s.",
            runs.size,
            failures,
            last.name,
            last.outcome.name.lowercase(),
            if (last.detail.isBlank()) "" else " (${last.detail})",
        )
    }

    fun clear() = runs.clear()

    companion object {
        const val DEFAULT_CAPACITY = 12
    }
}

/**
 * The process-wide record both workers write to. Memory only, bounded to twelve entries, dropped
 * when the process dies - it exists to answer "did background work run?" during one session, not
 * to become a log.
 */
object BackgroundWorkLog {
    val diagnostics = WorkDiagnostics()
}
