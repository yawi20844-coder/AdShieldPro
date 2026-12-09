package com.adshield.pro.core.intel

import java.util.Locale

/**
 * Handles "you broke this app" without either ignoring it or unblocking everything (R12-04, Round 12).
 *
 * A single complaint is often a site the user actually wants; three complaints about the same rule
 * within a week is a false positive. The output is a decision with a stated reason, and the demotion
 * is a review item - never a silent unblock of a network-wide rule.
 */
object FalsePositivePolicy {

    enum class Action { IGNORE, FLAG_FOR_REVIEW, DEMOTE_RULE, PAUSE_RULE }

    data class Report(val ruleId: String, val atEpochMs: Long)

    data class Decision(val action: Action, val reportCount: Int, val reason: String)

    const val FLAG_THRESHOLD = 1
    const val DEMOTE_THRESHOLD = 3
    const val PAUSE_THRESHOLD = 5
    const val WINDOW_MS = 7L * 24L * 60L * 60L * 1000L

    fun decide(ruleId: String, reports: List<Report>, nowEpochMs: Long): Decision {
        val recent = reports.filter {
            it.ruleId == ruleId && nowEpochMs - it.atEpochMs <= WINDOW_MS && it.atEpochMs <= nowEpochMs
        }.sortedByDescending { it.atEpochMs }

        val count = recent.size
        return when {
            count >= PAUSE_THRESHOLD -> Decision(
                Action.PAUSE_RULE,
                count,
                String.format(Locale.ROOT, "$count reports in a week: the rule is paused until you review it."),
            )
            count >= DEMOTE_THRESHOLD -> Decision(
                Action.DEMOTE_RULE,
                count,
                String.format(Locale.ROOT, "$count reports in a week: the rule is demoted to your local allowlist for review."),
            )
            count >= FLAG_THRESHOLD -> Decision(
                Action.FLAG_FOR_REVIEW,
                count,
                "Reported once. Kept blocking, and added to the breakage review list.",
            )
            else -> Decision(Action.IGNORE, 0, "No reports for this rule.")
        }
    }
}
