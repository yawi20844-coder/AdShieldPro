package com.adshield.pro.core.rules

/**
 * EV-006 — Adaptive vendor rules with probation and auto-revert.
 *
 * Heuristic detections (CNAME cloaking, beacon shapes) produce evidence about ad/tracker
 * vendors whose domains are in NO list yet. This engine turns aggregated evidence into
 * vendor-level block rules — with three safety properties that make "new-type ads without
 * breakage" a bounded claim instead of a hope:
 *
 *  1. **Consent gate.** A proposal never blocks anything until the user has consented to
 *     that vendor's rule. The deterministic gate owns the UI flow; this engine refuses
 *     activation without the flag.
 *  2. **Probation.** An activated rule runs in PROBATION first. Only a clean window
 *     (zero breakage signals) promotes it; any anchored resolution failure or user report
 *     triggers **auto-revert**, and the revert is recorded as a labelled sample.
 *  3. **Allowlist precedence.** The user's allowlist always wins: allowlisted domains are
 *     stripped from every proposal and never blocked by [decide], even by an active rule.
 *
 * Rolling back the whole feature is one flag: with [enabled] false, [decide] never blocks.
 *
 * The core is synchronous and thread-free by design; every state transition takes `nowMs`
 * from the caller so behaviour is fully deterministic and testable.
 */
data class AdaptiveConfig(
    /** `adaptiveRulesEnabled` preference. Default OFF: nothing blocks until the user turns it on. */
    val enabled: Boolean = false,
    /** How long a rule must survive cleanly before promotion. */
    val probationTtlMs: Long = 7L * 24 * 60 * 60 * 1000,
    /** How many times a noisy-but-not-fatal probation may be extended before it is reverted. */
    val maxProbationExtensions: Int = 1,
    /** Anchored resolution failures within one probation that mean "this rule breaks things". */
    val breakageFailureThreshold: Int = 2,
    /** Bounded audit trail. */
    val maxHistoryEntries: Int = 500
)

enum class RuleState { PROPOSED, PROBATION, PROMOTED, REVERTED }

data class AdaptiveRule(
    val id: String,
    val vendor: String,
    val domains: Set<String>,
    val provenance: String,
    val createdAtMs: Long,
    val state: RuleState,
    val probationExpiresAtMs: Long? = null,
    val failureCount: Int = 0,
    val userReports: Int = 0,
    val extensions: Int = 0
)

sealed class ProposalResult {
    data class Accepted(val ruleId: String) : ProposalResult()
    data class Rejected(val reason: String) : ProposalResult()
}

sealed class AdaptiveDecision {
    data class Blocked(val ruleId: String, val vendor: String, val provenance: String) : AdaptiveDecision()
    data class Allowed(val reason: String) : AdaptiveDecision()
}

data class HistoryEntry(val atMs: Long, val ruleId: String, val event: String, val detail: String)

class AdaptiveRuleEngine(
    private val config: AdaptiveConfig = AdaptiveConfig(),
    private val allowlistProvider: () -> Set<String> = { emptySet() }
) {
    private val rules = LinkedHashMap<String, AdaptiveRule>()
    private val history = ArrayDeque<HistoryEntry>()
    private var seq = 0

    /** Runtime mirror of the `adaptiveRulesEnabled` preference (rollback = set false). */
    @Volatile
    var enabled: Boolean = config.enabled

    val historySnapshot: List<HistoryEntry> get() = history.toList()

    fun ruleSnapshot(id: String): AdaptiveRule? = rules[id]

    fun ruleSnapshots(): List<AdaptiveRule> = rules.values.toList()

    /**
     * Proposes a vendor-level rule from aggregated heuristic evidence. Allowlisted domains
     * are stripped first (the allowlist wins at proposal time too); a proposal that has
     * nothing left is rejected. Domains already covered by an ACTIVE rule are rejected —
     * adaptive rules never overlap silently.
     */
    fun propose(
        vendor: String,
        domains: Collection<String>,
        provenance: String,
        nowMs: Long
    ): ProposalResult {
        val allow = allowlistProvider().map { normalize(it) }.toSet()
        val cleaned = domains.map { normalize(it) }
            .filter { it.isNotBlank() }
            .toSortedSet()
            .filter { domain -> allow.none { covers(it, domain) } }
            .toSortedSet()
        if (vendor.isBlank()) return reject("", "blank vendor", nowMs)
        if (cleaned.isEmpty()) return reject("", "no domains left after allowlist/normalisation", nowMs)
        // Any non-REVERTED rule already covering a domain makes this proposal a duplicate:
        // repeated analysis runs must not pile up identical PROPOSED rules. A REVERTED rule
        // deliberately does NOT block re-proposal (fresh evidence may rebuild it as a new rule).
        val live = rules.values.filter { it.state != RuleState.REVERTED }
        for (d in cleaned) {
            val owner = live.firstOrNull { d in it.domains }
            if (owner != null) return reject("", "domain '$d' already covered by rule ${owner.id}", nowMs)
        }
        seq++
        val id = "AR-$seq"
        rules[id] = AdaptiveRule(
            id = id,
            vendor = vendor.trim(),
            domains = cleaned,
            provenance = provenance,
            createdAtMs = nowMs,
            state = RuleState.PROPOSED
        )
        log(nowMs, id, "proposed", "vendor=${vendor.trim()} domains=${cleaned.size} provenance=$provenance")
        return ProposalResult.Accepted(id)
    }

    /**
     * Activates a proposed rule. Without explicit consent this is refused and the rule
     * stays PROPOSED: no evidence chain can block anything on its own.
     */
    fun activate(ruleId: String, consent: Boolean, nowMs: Long): Boolean {
        val rule = rules[ruleId] ?: return false
        if (rule.state != RuleState.PROPOSED) return false
        if (!consent) {
            log(nowMs, ruleId, "activation refused", "no user consent")
            return false
        }
        rules[ruleId] = rule.copy(
            state = RuleState.PROBATION,
            probationExpiresAtMs = nowMs + config.probationTtlMs
        )
        log(nowMs, ruleId, "activated", "probation until ${nowMs + config.probationTtlMs}")
        return true
    }

    /** A user report ("it broke X") is authoritative: the rule reverts immediately. */
    fun reportBreakage(ruleId: String, nowMs: Long): Boolean {
        val rule = rules[ruleId] ?: return false
        if (rule.state == RuleState.REVERTED) return false
        rules[ruleId] = rule.copy(state = RuleState.REVERTED, userReports = rule.userReports + 1)
        log(nowMs, ruleId, "reverted", "user breakage report")
        return true
    }

    /**
     * Consent withdrawn or the rule removed from the UI: revert with a distinct audit
     * reason (this is not a breakage report and must never read like one).
     */
    fun revoke(ruleId: String, nowMs: Long, reason: String = "consent withdrawn"): Boolean {
        val rule = rules[ruleId] ?: return false
        if (rule.state == RuleState.REVERTED || rule.state == RuleState.PROPOSED) return false
        rules[ruleId] = rule.copy(state = RuleState.REVERTED)
        log(nowMs, ruleId, "reverted", reason)
        return true
    }

    /**
     * An anchored resolution failure (the caller attributes the failure to the affected
     * site/app). At [AdaptiveConfig.breakageFailureThreshold] within the probation the
     * rule auto-reverts.
     */
    fun reportResolutionFailure(ruleId: String, nowMs: Long): Boolean {
        val rule = rules[ruleId] ?: return false
        if (rule.state == RuleState.REVERTED || rule.state == RuleState.PROPOSED) return false
        val failures = rule.failureCount + 1
        val reverted = failures >= config.breakageFailureThreshold
        rules[ruleId] = rule.copy(
            failureCount = failures,
            state = if (reverted) RuleState.REVERTED else rule.state
        )
        if (reverted) log(nowMs, ruleId, "reverted", "$failures anchored resolution failures")
        else log(nowMs, ruleId, "failure recorded", "$failures/${config.breakageFailureThreshold}")
        return true
    }

    /**
     * Sweeps probation windows: a clean window promotes; a noisy window is extended once
     * and then reverted. Promotion is never automatic on noise — the safety direction is
     * always "less blocking", never "more".
     */
    fun advance(nowMs: Long) {
        for ((id, rule) in rules.toMap()) {
            if (rule.state != RuleState.PROBATION) continue
            val expires = rule.probationExpiresAtMs ?: continue
            if (nowMs < expires) continue
            val clean = rule.failureCount == 0 && rule.userReports == 0
            when {
                clean -> {
                    rules[id] = rule.copy(state = RuleState.PROMOTED, probationExpiresAtMs = null)
                    log(nowMs, id, "promoted", "clean probation window")
                }
                rule.extensions < config.maxProbationExtensions -> {
                    rules[id] = rule.copy(
                        extensions = rule.extensions + 1,
                        probationExpiresAtMs = nowMs + config.probationTtlMs
                    )
                    log(nowMs, id, "probation extended", "signals present but below threshold")
                }
                else -> {
                    rules[id] = rule.copy(state = RuleState.REVERTED, probationExpiresAtMs = null)
                    log(nowMs, id, "reverted", "probation expired with breakage signals")
                }
            }
        }
    }

    /**
     * The blocking decision. Order: feature flag → allowlist → active adaptive rules.
     * A REVERTED rule stops blocking immediately and forever (a later proposal with fresh
     * evidence may cover the same domains as a NEW rule).
     */
    fun decide(domain: String, nowMs: Long): AdaptiveDecision {
        if (!enabled) return AdaptiveDecision.Allowed("adaptive rules disabled")
        val d = normalize(domain)
        if (d.isBlank()) return AdaptiveDecision.Allowed("blank domain")
        if (allowlistProvider().map { normalize(it) }.any { covers(it, d) }) {
            return AdaptiveDecision.Allowed("user allowlist wins")
        }
        advance(nowMs)
        val hit = rules.values.firstOrNull {
            (it.state == RuleState.PROBATION || it.state == RuleState.PROMOTED) && d in it.domains
        }
        return if (hit != null) {
            AdaptiveDecision.Blocked(hit.id, hit.vendor, hit.provenance)
        } else {
            AdaptiveDecision.Allowed("no adaptive rule matches")
        }
    }

    private fun reject(id: String, reason: String, nowMs: Long): ProposalResult {
        log(nowMs, id, "proposal rejected", reason)
        return ProposalResult.Rejected(reason)
    }

    private fun log(atMs: Long, ruleId: String, event: String, detail: String) {
        history.addLast(HistoryEntry(atMs, ruleId, event, detail))
        while (history.size > config.maxHistoryEntries) history.removeFirst()
    }

    private fun normalize(host: String) = host.trim().trimEnd('.').lowercase()

    /** An exception for a site also protects its subdomains, with label-boundary matching. */
    private fun covers(allowed: String, domain: String): Boolean =
        allowed.isNotBlank() && (domain == allowed || domain.endsWith(".$allowed"))
}
