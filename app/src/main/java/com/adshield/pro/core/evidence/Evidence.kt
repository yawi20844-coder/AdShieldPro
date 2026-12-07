package com.adshield.pro.core.evidence

import com.adshield.pro.core.util.ByteFormat
import com.adshield.pro.core.util.CanonicalJson

/**
 * Evidence model for OMNISHIELD X.
 *
 * Product rule encoded here: the platform must never assert a conclusion it cannot
 * justify with named evidence. Every detector output is a [Finding], every Finding is
 * backed by zero or more [EvidenceRecord]s, and every EvidenceRecord states whether it is
 * an OBSERVED fact, a DERIVED inference or a HYPOTHESIS. This directly implements the
 * requirement to "clearly distinguish observed facts, inferred relationships and
 * hypotheses" and it is what the UI renders instead of unexplained risk numbers.
 */
enum class EvidenceKind(val label: String) {
    OBSERVED("Observed fact"),
    DERIVED("Derived inference"),
    HYPOTHESIS("Hypothesis")
}

enum class EvidencePolarity {
    SUPPORTS,
    CONTRADICTS,
    NEUTRAL
}

/**
 * Reliability prior per evidence source. These are deliberately conservative: a
 * hostname heuristic is not as trustworthy as a curated feed, and a single unresolved
 * blog claim is worth almost nothing. The numbers are priors, not measured accuracy, and
 * are documented as such in docs/INTELLIGENCE_ARCHITECTURE.md.
 */
enum class EvidenceSource(val id: String, val reliability: Double) {
    BUNDLED_CURATED_FEED("bundled-curated-feed", 0.90),
    SIGNED_THREAT_FEED("signed-threat-feed", 0.85),
    USER_MAINTAINED_LIST("user-maintained-list", 0.80),
    DNS_OBSERVATION("dns-observation", 0.75),
    APK_STATIC_ANALYSIS("apk-static-analysis", 0.75),
    APK_SIGNATURE_CHECK("apk-signature-check", 0.85),
    CRYPTO_AUDIT("crypto-audit", 0.85),
    NETWORK_PROBE("network-probe", 0.65),
    HOSTNAME_HEURISTIC("hostname-heuristic", 0.55),
    URL_STRUCTURE_HEURISTIC("url-structure-heuristic", 0.55),
    CNAME_RELATIONSHIP("cname-relationship", 0.60),
    HISTORICAL_PATTERN("historical-pattern", 0.50),
    DEVICE_TELEMETRY("device-telemetry", 0.70),
    AGENT_CROSS_CHECK("agent-cross-check", 0.60),
    USER_REPORT("user-report", 0.30)
}

data class EvidenceRecord(
    val kind: EvidenceKind,
    val source: EvidenceSource,
    val summary: String,
    val detail: String,
    val polarity: EvidencePolarity = EvidencePolarity.SUPPORTS,
    /** Signal strength in 0..1 before reliability weighting. */
    val weight: Double = 0.5,
    val observedAtMs: Long,
    /** Stable identity of what the evidence is about (domain, package, finding id). */
    val subject: String = ""
) {
    val id: String
        get() = ByteFormat.shortFingerprint(
            "${kind.name}|${source.id}|$subject|$summary|$observedAtMs"
        )

    fun toJson(): String = CanonicalJson.obj(
        "id" to CanonicalJson.str(id),
        "kind" to CanonicalJson.str(kind.name),
        "source" to CanonicalJson.str(source.id),
        "sourceReliability" to CanonicalJson.num(source.reliability),
        "polarity" to CanonicalJson.str(polarity.name),
        "weight" to CanonicalJson.num(weight),
        "observedAtMs" to CanonicalJson.num(observedAtMs),
        "subject" to CanonicalJson.str(subject),
        "summary" to CanonicalJson.str(summary),
        "detail" to CanonicalJson.str(detail)
    )
}

/**
 * Deterministic evidence aggregation.
 *
 * Independent supporting signals combine with a noisy-OR, so three weak heuristics never
 * silently add up past what a single strong signal would give, and adding evidence has
 * diminishing returns. Contradicting evidence is aggregated the same way and then
 * applied as a multiplicative discount. The final value is capped below 1.0 because no
 * purely local detector can be certain.
 */
object EvidenceMath {

    const val MAX_COMBINED_CONFIDENCE = 0.99

    /**
     * Half-life of evidence strength, per source family.
     *
     * Why this exists: a six-month-old curated-feed hit and one observed five minutes ago were
     * previously weighted identically, which overstates confidence in stale intelligence. Decay is
     * applied to the *strength* of a record, never to its existence — an old record still appears
     * in the explanation, it just counts for less.
     *
     * Half-lives are documented priors, not measured parameters. Observation-style records decay
     * fast (a DNS observation describes a moment); curated feeds decay slowly (a domain stays
     * listed for a long time); structural facts (an algorithm is deprecated) do not decay at all.
     */
    fun halfLifeDays(source: EvidenceSource): Double = when (source) {
        EvidenceSource.BUNDLED_CURATED_FEED,
        EvidenceSource.SIGNED_THREAT_FEED -> 180.0
        EvidenceSource.USER_MAINTAINED_LIST -> 365.0
        EvidenceSource.DNS_OBSERVATION,
        EvidenceSource.NETWORK_PROBE,
        EvidenceSource.DEVICE_TELEMETRY -> 3.0
        EvidenceSource.APK_STATIC_ANALYSIS -> 3650.0
        EvidenceSource.APK_SIGNATURE_CHECK -> 3650.0
        EvidenceSource.CRYPTO_AUDIT -> 3650.0
        EvidenceSource.HOSTNAME_HEURISTIC,
        EvidenceSource.URL_STRUCTURE_HEURISTIC,
        EvidenceSource.CNAME_RELATIONSHIP,
        EvidenceSource.AGENT_CROSS_CHECK,
        EvidenceSource.HISTORICAL_PATTERN,
        EvidenceSource.USER_REPORT -> 30.0
    }

    /** How far into the future an observation may be dated before it stops being trusted. */
    const val MAX_FUTURE_SKEW_MS = 5L * 60_000L

    /**
     * Freshness multiplier in (0,1]: 1.0 at the moment of observation, 0.5 after one half-life.
     *
     * Future-dated observations are treated as maximally STALE, not maximally fresh. A wrong
     * device clock - routine on Android after a battery pull or a failed NTP sync - timestamps
     * new evidence in the future, and the old `coerceAtLeast(0L)` read that as age zero. Measured:
     * evidence dated ten years ahead scored freshness 1.0 and full confidence, so a device with a
     * forward clock would permanently exempt everything it observed from decay. An observation
     * that claims to come from the future is not more credible than one from now; it is a
     * timestamp we cannot interpret, so it must not earn trust.
     *
     * A small allowance covers ordinary clock jitter between the resolver and the analysis pass
     * (the same tick can be observed by two components a few milliseconds apart).
     */
    fun freshness(record: EvidenceRecord, nowMs: Long): Double {
        val rawAge = nowMs - record.observedAtMs
        if (rawAge < -MAX_FUTURE_SKEW_MS) return 0.0
        val ageMs = rawAge.coerceAtLeast(0L)
        if (ageMs == 0L) return 1.0
        val halfLifeMs = halfLifeDays(record.source) * 86_400_000.0
        return Math.pow(0.5, ageMs / halfLifeMs)
    }

    fun supportMass(records: List<EvidenceRecord>, nowMs: Long = Long.MIN_VALUE): Double =
        massOf(records, EvidencePolarity.SUPPORTS, nowMs)

    fun contradictMass(records: List<EvidenceRecord>, nowMs: Long = Long.MIN_VALUE): Double =
        massOf(records, EvidencePolarity.CONTRADICTS, nowMs)

    private fun massOf(records: List<EvidenceRecord>, polarity: EvidencePolarity, nowMs: Long): Double {
        var remaining = 1.0
        for (r in records) {
            if (r.polarity != polarity) continue
            val base = (r.source.reliability * r.weight.coerceIn(0.0, 1.0))
            // nowMs = Long.MIN_VALUE means "no clock supplied": keep the historical behaviour.
            val decayed = if (nowMs == Long.MIN_VALUE) base else base * freshness(r, nowMs)
            val strength = decayed.coerceIn(0.0, 0.95)
            remaining *= (1.0 - strength)
        }
        return 1.0 - remaining
    }

    fun combinedConfidence(records: List<EvidenceRecord>, nowMs: Long = Long.MIN_VALUE): Double {
        if (records.isEmpty()) return 0.0
        val support = supportMass(records, nowMs)
        val contradiction = contradictMass(records, nowMs)
        val adjusted = support * (1.0 - contradiction)
        return adjusted.coerceIn(0.0, MAX_COMBINED_CONFIDENCE)
    }

    fun band(confidence: Double): ConfidenceBand = ConfidenceBand.fromScore(confidence)
}

enum class ConfidenceBand(val label: String, val guidance: String) {
    UNKNOWN("Unknown", "No usable evidence. Do not act on this."),
    INFORMATIONAL("Informational", "Weak signal. Informational only; never auto-block on this alone."),
    LOW("Low", "Possible signal. Recommend monitoring or user review."),
    MEDIUM("Medium", "Credible signal. Suggest action, require confirmation for policy changes."),
    HIGH("High", "Strong multi-source evidence. Eligible for automatic policy action under deterministic rules."),
    CRITICAL("Critical", "Very strong evidence from high-reliability sources. Highest priority; still audited.");

    companion object {
        fun fromScore(score: Double): ConfidenceBand = when {
            score <= 0.0 -> UNKNOWN
            score < 0.30 -> INFORMATIONAL
            score < 0.55 -> LOW
            score < 0.75 -> MEDIUM
            score < 0.90 -> HIGH
            else -> CRITICAL
        }
    }
}

/**
 * A finding is the atomic, user-facing output of any intelligence engine: what was
 * detected, how sure we are, why, and under which policy it may be acted upon.
 */
enum class ClaimType(val label: String) {
    /** Asserts something about one named subject. */
    SPECIFIC("Subject-specific claim"),
    /** Describes a category the subject belongs to; true of many unrelated subjects. */
    CATEGORICAL("Categorical claim (never sufficient alone)")
}

data class Finding(
    val id: String,
    val engineId: String,
    val title: String,
    val subject: String,
    val severity: Severity,
    val evidence: List<EvidenceRecord>,
    val recommendedAction: RecommendedAction,
    val detectedAtMs: Long,
    val limitations: String = "",
    /**
     * What the finding asserts. SPECIFIC is a judgement about a named subject.
     * CATEGORICAL only describes a shape ("this is a dynamic-DNS name") which may be true of
     * thousands of unrelated sites, so it must never authorize an action on its own.
     */
    val claimType: ClaimType = ClaimType.SPECIFIC,
    /** Clock used for evidence decay. Defaults to detection time so historical findings are stable. */
    val evaluatedAtMs: Long = detectedAtMs
) {
    val confidence: Double get() = EvidenceMath.combinedConfidence(evidence, evaluatedAtMs)
    val band: ConfidenceBand get() = EvidenceMath.band(confidence)

    val observedCount: Int get() = evidence.count { it.kind == EvidenceKind.OBSERVED }
    val derivedCount: Int get() = evidence.count { it.kind == EvidenceKind.DERIVED }
    val hypothesisCount: Int get() = evidence.count { it.kind == EvidenceKind.HYPOTHESIS }

    fun explanation(): String = buildString {
        append("Detected by ").append(engineId).append(". ")
        append("Confidence ").append((confidence * 100).toInt()).append("% (")
        append(band.label).append("). ")
        append("Evidence: ").append(observedCount).append(" observed, ")
        append(derivedCount).append(" derived, ")
        append(hypothesisCount).append(" hypothesis. ")
        if (evidence.any { it.polarity == EvidencePolarity.CONTRADICTS }) {
            append("Contradicting evidence was applied as a discount. ")
        }
        if (limitations.isNotBlank()) append("Limitation: ").append(limitations)
    }
}

enum class Severity(val rank: Int, val label: String) {
    INFO(0, "Info"),
    LOW(1, "Low"),
    MEDIUM(2, "Medium"),
    HIGH(3, "High"),
    CRITICAL(4, "Critical")
}

/**
 * What the platform is allowed to do about a finding. Only [AUTO_BLOCK] may be applied
 * without a user tap, and only when a deterministic policy explicitly allows it.
 */
enum class RecommendedAction(val label: String) {
    OBSERVE("Observe only"),
    RECOMMEND_ALLOWLIST("Suggest allowlist entry"),
    RECOMMEND_BLOCK("Suggest block rule"),
    AUTO_BLOCK("Automatic block (policy-gated)"),
    NOTIFY_USER("Notify user"),
    CREATE_INCIDENT("Open incident record")
}

/**
 * Calibration helper for engines that produce a raw numeric risk score (0..100) from a
 * weighted feature model. Instead of pretending the raw number is a probability, scores
 * are mapped through a monotonic bucket table that was fitted on labelled historical
 * outcomes. Uncalibrated output is labelled as such rather than misrepresented.
 */
data class CalibrationTable(
    val buckets: List<Bucket>
) {
    data class Bucket(val maxRawScore: Double, val calibratedProbability: Double)

    init {
        require(buckets.isNotEmpty()) { "Calibration table must have at least one bucket" }
        require(buckets.zipWithNext().all { (a, b) -> b.calibratedProbability >= a.calibratedProbability }) {
            "Calibration buckets must be monotonic"
        }
    }

    fun calibrate(rawScore: Double): Double {
        if (rawScore <= buckets.first().maxRawScore) return buckets.first().calibratedProbability
        for ((i, b) in buckets.withIndex()) {
            if (rawScore <= b.maxRawScore) {
                val prev = if (i == 0) buckets.first() else buckets[i - 1]
                val span = (b.maxRawScore - prev.maxRawScore).takeIf { it > 0.0 } ?: return b.calibratedProbability
                val t = (rawScore - prev.maxRawScore) / span
                return prev.calibratedProbability + t * (b.calibratedProbability - prev.calibratedProbability)
            }
        }
        return buckets.last().calibratedProbability
    }
}

object CalibrationTables {
    /**
     * Conservative prior used before enough local data exists to fit a table. The mapped
     * probability is intentionally lower than the raw score for mid-range scores, so a
     * "50/100" heuristic never presents itself as a coin-flip certainty.
     */
    val CONSERVATIVE_DEFAULT = CalibrationTable(
        listOf(
            CalibrationTable.Bucket(0.0, 0.0),
            CalibrationTable.Bucket(10.0, 0.02),
            CalibrationTable.Bucket(25.0, 0.08),
            CalibrationTable.Bucket(40.0, 0.17),
            CalibrationTable.Bucket(55.0, 0.32),
            CalibrationTable.Bucket(70.0, 0.52),
            CalibrationTable.Bucket(85.0, 0.74),
            CalibrationTable.Bucket(100.0, 0.92)
        )
    )
}
