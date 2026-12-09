package com.adshield.pro.core.trust

import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.Finding
import com.adshield.pro.core.evidence.Severity

/**
 * LOCAL LEARNING TRUST COMPILER — "blocking that forgets".
 *
 * The behaviour this creates: a name that keeps resolving cleanly is a name that stops being
 * inspected. Instead of re-running every heuristic against the same ten thousand domains forever,
 * the engine compiles what it has learned into a small, expired, explainable policy table.
 *
 * The design rules exist because auto-whitelisting is the most dangerous feature in a blocker:
 * once a bad name earns trust, the failure is silent and permanent. Therefore:
 *
 *  - Trust is **earned** by consecutive clean observations, never granted by default.
 *  - Trust **expires** (the entry must be re-earned), so a dormant domain cannot stay exempt.
 *  - ANY adverse signal **immediately revokes** trust, regardless of how much history it had.
 *  - Only one adverse signal is required to revoke and many clean ones to grant: the ordering is
 *    deliberately asymmetric, because the costs are asymmetric.
 *  - A revoked name cannot be re-trusted until the adverse evidence ages out.
 *  - Trust never suppresses a *block* decision from a curated feed or user rule. It only reduces
 *    heuristic inspection cost. This is the difference between "we stopped looking so hard" and
 *    "we stopped protecting".
 *
 * Nothing here is machine learning. It is a deterministic, auditable state machine, and it must
 * never be described as AI.
 */
object TrustCompiler {

    /** Consecutive clean observations required before a name is trusted. */
    const val CLEAN_OBSERVATIONS_TO_TRUST = 12

    /** Trust lifetime; after this the name is inspected normally until re-earned. */
    const val TRUST_TTL_MS = 7L * 86_400_000L

    /** After a revocation, adverse history must be this old before re-earning trust. */
    const val REVOCATION_COOLDOWN_MS = 30L * 86_400_000L

    enum class TrustState(val label: String) {
        UNKNOWN("Not yet evaluated"),
        PROBATION("Building history"),
        TRUSTED("Trusted (heuristics relaxed)"),
        REVOKED("Trust revoked")
    }

    data class NameState(
        val name: String,
        val cleanStreak: Int = 0,
        val adverseEvents: Int = 0,
        val state: TrustState = TrustState.UNKNOWN,
        val trustedUntilMs: Long = 0,
        val lastAdverseAtMs: Long = 0,
        val lastSeenAtMs: Long = 0,
        val revocations: Int = 0
    ) {
        val isTrusted: Boolean get() = state == TrustState.TRUSTED
    }

    data class CompiledPolicy(
        val trustedNames: Set<String>,
        val revokedNames: Set<String>,
        val compiledAtMs: Long,
        val evaluated: Int,
        val note: String
    ) {
        /**
         * Whether full heuristic inspection is required. Trusted names skip expensive heuristics
         * only; curated feeds and user rules are applied by the caller before this is consulted.
         */
        fun requiresFullInspection(name: String): Boolean = name !in trustedNames
    }

    /** Deterministic update on a clean observation. */
    fun observeClean(previous: NameState, nowMs: Long): NameState {
        if (previous.state == TrustState.REVOKED) {
            // Cooldown: adverse history must age out before trust can be re-earned.
            if (nowMs - previous.lastAdverseAtMs < REVOCATION_COOLDOWN_MS) {
                return previous.copy(lastSeenAtMs = nowMs)
            }
            return previous.copy(
                state = TrustState.PROBATION,
                cleanStreak = 1,
                lastSeenAtMs = nowMs
            )
        }
        val streak = previous.cleanStreak + 1
        val newlyTrusted = streak >= CLEAN_OBSERVATIONS_TO_TRUST
        return previous.copy(
            cleanStreak = streak,
            state = if (newlyTrusted) TrustState.TRUSTED else TrustState.PROBATION,
            trustedUntilMs = if (newlyTrusted) nowMs + TRUST_TTL_MS else previous.trustedUntilMs,
            lastSeenAtMs = nowMs
        )
    }

    /** Deterministic update on any adverse signal. Revocation is unconditional and immediate. */
    fun observeAdverse(previous: NameState, nowMs: Long): NameState {
        val wasTrusted = previous.isTrusted
        return previous.copy(
            adverseEvents = previous.adverseEvents + 1,
            cleanStreak = 0,
            state = TrustState.REVOKED,
            trustedUntilMs = 0,
            lastAdverseAtMs = nowMs,
            lastSeenAtMs = nowMs,
            revocations = previous.revocations + if (wasTrusted) 1 else 0
        )
    }

    /** Applies TTL expiry. Called before compiling so a stale table cannot keep relaxing scrutiny. */
    fun expire(state: NameState, nowMs: Long): NameState =
        if (state.state == TrustState.TRUSTED && nowMs > state.trustedUntilMs) {
            state.copy(state = TrustState.PROBATION, cleanStreak = 0, trustedUntilMs = 0)
        } else state

    fun compile(states: Collection<NameState>, nowMs: Long): CompiledPolicy {
        val current = states.map { expire(it, nowMs) }
        return CompiledPolicy(
            trustedNames = current.filter { it.isTrusted }.map { it.name }.toSet(),
            revokedNames = current.filter { it.state == TrustState.REVOKED }.map { it.name }.toSet(),
            compiledAtMs = nowMs,
            evaluated = current.size,
            note = "Trust relaxes heuristics only; curated feeds and user rules always apply. " +
                "Entries expire after ${TRUST_TTL_MS / 86_400_000} days and any adverse signal revokes immediately."
        )
    }

    /**
     * Turns a finding into a trust verdict for the *subject* of that finding.
     *
     * A finding that is not adverse (INFO severity with only supporting evidence) counts as a clean
     * observation. Anything at LOW or above, or with contradicting evidence, is adverse.
     */
    fun classify(finding: Finding): Boolean {
        val adverse = finding.severity.rank >= Severity.LOW.rank ||
            finding.evidence.any { record ->
                record.polarity == com.adshield.pro.core.evidence.EvidencePolarity.CONTRADICTS ||
                    (record.kind == EvidenceKind.OBSERVED &&
                        record.weight >= 0.6 &&
                        record.summary.contains("block", ignoreCase = true))
            }
        return !adverse
    }

    /**
     * Safety audit of the table itself: a trusted name may never also be revoked, and no trusted
     * entry may carry adverse history that was not aged out. Returns human-readable violations.
     */
    fun audit(states: Collection<NameState>, nowMs: Long): List<String> {
        val violations = ArrayList<String>()
        for (state in states) {
            if (state.isTrusted && nowMs > state.trustedUntilMs) {
                violations.add("${state.name}: trusted past expiry")
            }
            if (state.isTrusted && state.adverseEvents > 0 && state.cleanStreak < CLEAN_OBSERVATIONS_TO_TRUST) {
                violations.add("${state.name}: trusted without a fresh clean streak")
            }
            if (state.isTrusted && state.cleanStreak < CLEAN_OBSERVATIONS_TO_TRUST) {
                violations.add("${state.name}: trusted below the observation threshold")
            }
        }
        return violations
    }

    /** Supports belief in a probabilistic sense without importing it into control flow. */
    fun trustProbability(state: NameState): Double {
        if (state.isTrusted) return 0.9
        if (state.state == TrustState.REVOKED) return 0.0
        return state.cleanStreak.toDouble() / CLEAN_OBSERVATIONS_TO_TRUST * 0.8
    }

    /** Only exposed so callers can report the effective threshold without duplicating constants. */
    fun describe(): String =
        "Trust requires $CLEAN_OBSERVATIONS_TO_TRUST consecutive clean observations, expires after " +
            "${TRUST_TTL_MS / 86_400_000} days, and is revoked immediately by any adverse signal."
}
