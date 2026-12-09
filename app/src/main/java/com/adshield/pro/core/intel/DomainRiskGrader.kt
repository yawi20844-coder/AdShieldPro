package com.adshield.pro.core.intel

import java.util.Locale
import kotlin.math.roundToInt

/**
 * A single explainable 0-100 risk grade for one domain (R20-09, EV-022).
 *
 * The app already has several detectors, each with its own score. Users get "blocked" or "not
 * blocked" and no way to see why, which makes every false positive feel arbitrary. The grader
 * combines the signals that already exist into one number **with its reasons attached**, and
 * returns an advisory label. It never blocks anything: the caller decides, and an explicit user
 * allowlisting always wins.
 */
object DomainRiskGrader {

    data class Signals(
        val onAdBlockList: Boolean = false,
        val onThreatList: Boolean = false,
        val category: String? = null,
        /** Age from a local WHOIS/RDAP snapshot, when one exists. Null means unknown. */
        val domainAgeDays: Int? = null,
        /** Levenshtein-style distance to a protected brand, from [TyposquatEngine]. */
        val homoglyphDistance: Int? = null,
        /** Anomaly score 0..1 from [DnsAnomalyDetector]. */
        val anomalyScore: Double? = null,
        /** Coefficient of variation of observed TTLs; fast-flux-ish domains are unstable. */
        val ttlVolatility: Double? = null,
        val userAllowlisted: Boolean = false,
        /** Number of distinct subdomains seen under this domain in the retention window. */
        val subdomainFanout: Int = 0,
    )

    data class Grade(
        val score: Int,
        val band: String,
        val action: String,
        val reasons: List<String>,
        val confidence: String,
    )

    private val HIGH_RISK_CATEGORIES = setOf("malware", "phishing", "crypto", "scam", "adult")

    fun grade(signals: Signals): Grade {
        if (signals.userAllowlisted) {
            return Grade(
                score = 0,
                band = "trusted",
                action = "allow",
                reasons = listOf("You allowlisted this domain; your choice overrides every heuristic."),
                confidence = "certain",
            )
        }

        var score = 0
        val reasons = ArrayList<String>()
        var observed = 0

        if (signals.onThreatList) {
            score += 60
            observed += 1
            reasons += "Appears on a threat/malware list."
        } else {
            reasons += "Not on a known threat list."
        }

        if (signals.onAdBlockList) {
            score += 25
            observed += 1
            reasons += "Appears on an ad/tracker list."
        }

        val category = signals.category?.lowercase(Locale.ROOT)
        if (category != null && category in HIGH_RISK_CATEGORIES) {
            score += 10
            observed += 1
            reasons += "Category \"$category\" is high risk."
        }

        val age = signals.domainAgeDays
        if (age != null) {
            observed += 1
            when {
                age < 0 -> Unit
                age <= 7 -> {
                    score += 18
                    reasons += "Registered ${age.coerceAtLeast(1)} day(s) ago - throwaway domains are common in ad fraud."
                }
                age <= 30 -> {
                    score += 8
                    reasons += "Registered $age days ago."
                }
                else -> reasons += "Registered $age days ago."
            }
        }

        val distance = signals.homoglyphDistance
        if (distance != null) {
            observed += 1
            if (distance in 1..2) {
                score += 20
                reasons += "Name is $distance character(s) away from a protected brand."
            }
        }

        val anomaly = signals.anomalyScore
        if (anomaly != null) {
            observed += 1
            val bounded = anomaly.coerceIn(0.0, 1.0)
            score += (bounded * 15).roundToInt()
            if (bounded >= 0.6) reasons += "Unusual query pattern (${(bounded * 100).roundToInt()}% anomaly score)."
        }

        val volatility = signals.ttlVolatility
        if (volatility != null) {
            observed += 1
            if (volatility >= 1.0) {
                score += 6
                reasons += "Answers change lifetime constantly, which fast-flux domains do."
            }
        }

        if (signals.subdomainFanout >= 200) {
            score += 6
            observed += 1
            reasons += "${signals.subdomainFanout} distinct subdomains seen; typical of tracking CNAMEs."
        }

        val boundedScore = score.coerceIn(0, 100)
        val band = when {
            boundedScore >= 70 -> "high"
            boundedScore >= 40 -> "medium"
            boundedScore >= 15 -> "low"
            else -> "minimal"
        }
        val action = when {
            boundedScore >= 70 -> "block"
            boundedScore >= 40 -> "review"
            else -> "allow"
        }
        val confidence = when {
            observed == 0 -> "low"
            observed >= 3 -> "high"
            observed == 2 -> "medium"
            else -> "low"
        }

        return Grade(boundedScore, band, action, reasons, confidence)
    }
}
