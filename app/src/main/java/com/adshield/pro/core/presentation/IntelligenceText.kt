package com.adshield.pro.core.presentation

import com.adshield.pro.core.evidence.ClaimType
import com.adshield.pro.core.evidence.ConfidenceBand
import com.adshield.pro.core.evidence.Finding
import com.adshield.pro.core.evidence.RecommendedAction
import com.adshield.pro.core.util.LocaleSafeText
import com.adshield.pro.core.util.NumFormat

/**
 * VIEW-MODEL-FREE PRESENTATION LAYER.
 *
 * Every string the new intelligence surface shows is produced here, in plain Kotlin, so that the
 * wording can be tested on the JVM. This matters more than it sounds: the wording *is* the security
 * claim. A screen that renders "87% malicious" from a 0.87 heuristic score is lying to the user,
 * and no amount of Compose polish fixes that. Putting the text here means the honesty rules are
 * asserted by tests, not eyeballed in a screenshot.
 *
 * House rules encoded below:
 *  - Never render a bare percentage without the band and the evidence counts beside it.
 *  - Never render "malicious"/"attacker" from a heuristic; use the finding's own verdict noun.
 *  - Always name the limitation when one exists.
 *  - Categorical claims are labelled as such, because they apply to many unrelated names.
 */
object IntelligenceText {

    /** Compact card model; fields are pre-formatted so Compose does no reasoning. */
    data class Card(
        val title: String,
        val subject: String,
        val severityLabel: String,
        val confidenceLine: String,
        val evidenceLine: String,
        val actionLine: String,
        val limitation: String?,
        val isCategorical: Boolean,
        val tone: Tone,
        /** Raw 0..1 confidence, so the UI can draw a bar from the same number it prints. */
        val confidenceFraction: Float = 0f
    )

    enum class Tone { CRITICAL, HIGH, MEDIUM, LOW, INFO, CLEAN }

    fun toneOf(severity: com.adshield.pro.core.evidence.Severity): Tone = when (severity) {
        com.adshield.pro.core.evidence.Severity.CRITICAL -> Tone.CRITICAL
        com.adshield.pro.core.evidence.Severity.HIGH -> Tone.HIGH
        com.adshield.pro.core.evidence.Severity.MEDIUM -> Tone.MEDIUM
        com.adshield.pro.core.evidence.Severity.LOW -> Tone.LOW
        com.adshield.pro.core.evidence.Severity.INFO -> Tone.INFO
    }

    fun toCard(finding: Finding): Card {
        val confidence = finding.confidence
        val band = ConfidenceBand.fromScore(confidence)
        return Card(
            title = finding.title,
            subject = LocaleSafeText.escapeControl(finding.subject),
            severityLabel = finding.severity.label,
            // The percentage is accompanied by the band and never presented alone.
            confidenceLine = "${NumFormat.percent(confidence)} confidence (${band.label})",
            evidenceLine = buildString {
                append(finding.observedCount).append(" observed · ")
                append(finding.derivedCount).append(" derived · ")
                append(finding.hypothesisCount).append(" hypothesis")
                if (finding.evidence.any { it.polarity == com.adshield.pro.core.evidence.EvidencePolarity.CONTRADICTS }) {
                    append(" · contradicting evidence applied")
                }
            },
            actionLine = actionLabel(finding.recommendedAction),
            limitation = finding.limitations.takeIf { it.isNotBlank() },
            isCategorical = finding.claimType == ClaimType.CATEGORICAL,
            tone = toneOf(finding.severity),
            confidenceFraction = confidence.toFloat().coerceIn(0f, 1f)
        )
    }

    /**
     * Separates "this may be blocked automatically" from "you should decide". The distinction is
     * the whole point of the deterministic gate, so it is spelled out in the UI text.
     */
    fun actionLabel(action: RecommendedAction): String = when (action) {
        RecommendedAction.OBSERVE -> "Observed only — no action proposed"
        RecommendedAction.RECOMMEND_ALLOWLIST -> "Suggested: add to allowlist (needs your approval)"
        RecommendedAction.RECOMMEND_BLOCK -> "Suggested: block this name (needs your approval)"
        RecommendedAction.AUTO_BLOCK -> "Eligible for automatic block under the policy gate"
        RecommendedAction.NOTIFY_USER -> "Notify you"
        RecommendedAction.CREATE_INCIDENT -> "Open an incident record for review"
    }

    /** Header line for the summary tile. Never a "security score" — those are forbidden. */
    fun summaryHeadline(total: Int, highOrCritical: Int, rejectedAnswers: Long): String = when {
        total == 0 && rejectedAnswers == 0L -> "No intelligence findings recorded yet"
        highOrCritical == 0 -> "$total finding(s), none high or critical"
        else -> "$highOrCritical high-or-critical of $total finding(s) — review recommended"
    }

    /**
     * The honest empty state. It states what is *not* being inspected, because a blank screen can
     * otherwise be read as "nothing was found".
     */
    val emptyStateExplanation: String =
        "No findings are shown because the analysis modules have not produced any yet in this " +
            "session. An empty list is not evidence that a device is safe."

    fun rejectedAnswersLine(count: Long): String = when {
        count == 0L -> "Upstream answers: none rejected this session"
        count == 1L -> "Upstream answers: 1 hostile or malformed answer rejected (SERVFAIL returned)"
        else -> "Upstream answers: $count hostile or malformed answers rejected (SERVFAIL returned)"
    }

    /**
     * Trust is the most dangerous thing this platform does, so the UI states the revocation rule
     * next to the count. If the text ever says trust is "permanent" or "learned", this test fails.
     */
    fun trustLine(trusted: Int, revoked: Int, candidates: Int): String = buildString {
        append("$trusted name(s) trusted · $revoked revoked · $candidates building history. ")
        append("Any adverse signal revokes trust immediately; entries expire after 7 days.")
    }

    /** Label used wherever a categorical judgement is shown. */
    fun categoricalLabel(): String =
        "Categorical match — describes a class of names, so it is never acted on automatically."
}
