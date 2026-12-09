package com.adshield.pro.core.rules

/**
 * Decides whether a newly fetched rule snapshot may replace the active one (R05-F03).
 *
 * The failure this prevents is quiet and severe. A list download that is truncated, served from a
 * captive portal, rate-limited into an HTML error page, or partially parsed produces a snapshot with
 * *fewer* rules than before. Applying it does not crash anything: the app keeps working, the UI still
 * says "Protected", and thousands of domains that used to be blocked are now allowed. Every other
 * defect in this app announces itself; this one silently removes protection.
 *
 * So the question is never "did it parse?" but "is this snapshot credible, compared with what we
 * already have?". Five independent signals are checked, cheapest first:
 *
 *  1. **Integrity** — an unverified checksum is never trusted.
 *  2. **Emptiness** — a zero-rule snapshot is never applied, whatever it claims.
 *  3. **Self-consistency** — a declared count that disagrees with the parsed count means the file is
 *     not what it says it is.
 *  4. **Parse quality** — any unparseable line is disclosed as a warning, and once the share exceeds
 *     [HARD_PARSE_FAILURE_RATIO] the snapshot is refused: that is corruption, not a formatting quirk.
 *  5. **Catastrophic shrink** — losing more than [MAX_SHRINK_RATIO] of a previously healthy list is
 *     treated as corruption until proven otherwise, because legitimate upstream shrinks are gradual.
 *
 * When a candidate is refused the app falls back in a fixed order: the previous snapshot, then the
 * bundled default list, and only then "no protection available" — which is reported explicitly rather
 * than dressed up as success. A fallback is always disclosed; nothing here returns a verdict that
 * claims protection it cannot provide.
 *
 * Pure and deterministic: no I/O, no clock, no Android.
 */
object SnapshotHealing {

    /** Above this share the snapshot is refused outright: that is not a formatting quirk. */
    const val HARD_PARSE_FAILURE_RATIO = 0.10

    /** Refuse when a healthy list loses more than this share of its rules. */
    const val MAX_SHRINK_RATIO = 0.50

    /** Shrink protection only applies once the previous list was large enough to be meaningful. */
    const val MIN_RULES_FOR_SHRINK_CHECK = 100

    /** Allowed absolute deviation between declared and parsed counts. */
    const val MAX_DECLARED_COUNT_DEVIATION = 0.01

    data class Candidate(
        /** Source label for reporting, e.g. "stevenblack" or "user-import". Never a URL. */
        val label: String,
        val ruleCount: Int,
        /** Count the file declared, when it declares one. */
        val declaredCount: Int? = null,
        val checksumVerified: Boolean = true,
        val parseFailures: Int = 0,
        val duplicateCount: Int = 0
    )

    data class Baseline(
        val ruleCount: Int,
        val available: Boolean
    )

    enum class Verdict {
        /** Apply the candidate as-is. */
        ACCEPT,

        /** Apply it, but tell the user the snapshot is degraded. */
        ACCEPT_WITH_WARNING,

        /** Do not apply; keep the snapshot already in force. */
        KEEP_PREVIOUS,

        /** Do not apply; use the bundled default list (disclosed). */
        FALLBACK_TO_BUNDLED,

        /** Nothing safe to apply: report that protection is unavailable rather than pretend. */
        REFUSE_NO_PROTECTION
    }

    data class Decision(
        val verdict: Verdict,
        val reasons: List<String>,
        /** True when the resulting protection is weaker than the previous snapshot. */
        val protectionReduced: Boolean
    ) {
        val appliesCandidate: Boolean get() = verdict == Verdict.ACCEPT || verdict == Verdict.ACCEPT_WITH_WARNING
    }

    /**
     * @param candidate the freshly fetched snapshot, or null when nothing usable was produced
     * @param previous the snapshot currently in force
     * @param bundled the list shipped inside the APK
     */
    fun decide(candidate: Candidate?, previous: Baseline, bundled: Baseline): Decision {
        if (candidate == null) {
            return fallback(
                listOf("no candidate snapshot was produced"),
                previous,
                bundled
            )
        }

        val problems = ArrayList<String>()

        if (!candidate.checksumVerified) {
            problems.add("checksum of '${candidate.label}' did not verify; the file is not what it claims to be")
        }
        if (candidate.ruleCount <= 0) {
            problems.add("'${candidate.label}' parsed to zero rules; applying it would remove all protection")
        }
        val declared = candidate.declaredCount
        if (declared != null && declared > 0 && candidate.ruleCount > 0) {
            val deviation = kotlin.math.abs(candidate.ruleCount - declared).toDouble() / declared
            if (deviation > MAX_DECLARED_COUNT_DEVIATION) {
                problems.add(
                    "'${candidate.label}' declared $declared rules but parsed ${candidate.ruleCount}; " +
                        "the file is inconsistent with its own header"
                )
            }
        }
        if (candidate.parseFailures < 0 || candidate.duplicateCount < 0) {
            problems.add("'${candidate.label}' reported negative counters, which cannot be trusted")
        }
        val totalLines = candidate.ruleCount + candidate.parseFailures
        val failureRatio = if (totalLines <= 0) 0.0 else candidate.parseFailures.toDouble() / totalLines
        if (failureRatio > HARD_PARSE_FAILURE_RATIO) {
            problems.add(
                "'${candidate.label}' failed to parse ${candidate.parseFailures} of $totalLines lines " +
                    "(over ${(HARD_PARSE_FAILURE_RATIO * 100).toInt()}%)"
            )
        } else if (candidate.parseFailures > 0) {
            // Degraded but usable. Every skipped line is a rule the user believes is active, so it is
            // always disclosed rather than accepted silently.
            problems.add("'${candidate.label}' has ${candidate.parseFailures} unparseable lines")
        }

        if (previous.available &&
            previous.ruleCount >= MIN_RULES_FOR_SHRINK_CHECK &&
            candidate.ruleCount > 0 &&
            candidate.ruleCount < previous.ruleCount * (1.0 - MAX_SHRINK_RATIO)
        ) {
            problems.add(
                "'${candidate.label}' has ${candidate.ruleCount} rules against ${previous.ruleCount} " +
                    "already in force; a drop of more than ${(MAX_SHRINK_RATIO * 100).toInt()}% is treated as corruption"
            )
        }

        val fatal = problems.any { reason ->
            reason.contains("did not verify") ||
                reason.contains("zero rules") ||
                reason.contains("declared") ||
                reason.contains("negative counters") ||
                reason.contains("failed to parse") ||
                reason.contains("treated as corruption")
        }
        if (fatal) return fallback(problems, previous, bundled)

        val warnings = ArrayList<String>(problems)
        if (candidate.duplicateCount > 0 && candidate.ruleCount > 0 &&
            candidate.duplicateCount.toDouble() / candidate.ruleCount > 0.25
        ) {
            warnings.add("'${candidate.label}' contains ${candidate.duplicateCount} duplicate rules; they were merged")
        }
        return if (warnings.isEmpty()) {
            Decision(Verdict.ACCEPT, listOf("'${candidate.label}' verified: ${candidate.ruleCount} rules"), protectionReduced = false)
        } else {
            Decision(Verdict.ACCEPT_WITH_WARNING, warnings, protectionReduced = false)
        }
    }

    private fun fallback(reasons: List<String>, previous: Baseline, bundled: Baseline): Decision {
        val trailing = ArrayList(reasons)
        return when {
            previous.available -> {
                trailing.add("keeping the ${previous.ruleCount} rules already in force")
                Decision(Verdict.KEEP_PREVIOUS, trailing, protectionReduced = false)
            }
            bundled.available -> {
                trailing.add("falling back to the bundled list (${bundled.ruleCount} rules); this is disclosed to the user")
                Decision(Verdict.FALLBACK_TO_BUNDLED, trailing, protectionReduced = true)
            }
            else -> {
                trailing.add("no previous and no bundled list are available; protection is unavailable and must be reported")
                Decision(Verdict.REFUSE_NO_PROTECTION, trailing, protectionReduced = true)
            }
        }
    }
}
