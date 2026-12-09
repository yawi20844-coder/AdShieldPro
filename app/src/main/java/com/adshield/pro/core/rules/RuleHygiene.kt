package com.adshield.pro.core.rules

import com.adshield.pro.engine.filter.FilterRuleEngine

/**
 * Audits a rule set for hygiene and says — carefully — what is safe to remove (R11-F01).
 *
 * The app can already *describe* conflicts (`RuleConflictReport`), which leaves the user with a list
 * of problems and no way to act on any of them. Acting requires answering a narrower question:
 * *would deleting this rule change any decision?* That question has a provable answer in two cases
 * and only a suggestive one everywhere else, so this audit keeps them apart:
 *
 *  - **Safe** — the rule is an exact duplicate of a retained copy, or it is a block rule wholly
 *    covered by an allow rule. The engine puts custom allow above custom block regardless of
 *    priority, and there is an existing regression test for that, so such a block rule cannot fire.
 *  - **Not safe** — everything else. A wildcard that has never fired may still be the only thing
 *    keeping an ad network out; a single-label wildcard is dangerous but deleting it silently weakens
 *    protection; a collision with the safety allowlist is a bug to fix, not a rule to drop.
 *
 * Absence of evidence is reported as absence of evidence: a rule with no recorded hits is flagged as
 * "never fired", never as "useless", and a rule whose hit data is unknown is not flagged at all.
 *
 * Pure and deterministic; no Android, no I/O, no clock.
 */
object RuleHygiene {

    enum class Action { ALLOW, BLOCK }

    enum class Match { EXACT, SUBDOMAIN, WILDCARD }

    enum class Severity { CRITICAL, HIGH, MEDIUM, LOW, INFO }

    /** How recently a rule matched; coarse on purpose so a counter cannot become a timeline. */
    enum class LastHit { NEVER, WITHIN_HOUR, WITHIN_DAY, WITHIN_WEEK, WITHIN_MONTH, OLDER, UNKNOWN }

    enum class Finding {
        /** Same action, match type and pattern as another rule. */
        DUPLICATE,

        /** A block rule the engine can never reach because an allow rule covers its whole pattern. */
        SHADOWED_BY_ALLOW,

        /** A block wildcard whose pattern addresses a single label or nothing at all. */
        OVERBROAD_WILDCARD,

        /** A block rule that covers a domain the app guarantees to keep working. */
        SAFETY_ALLOW_COLLISION,

        /** No recorded hit and no unknown-field excuse for it. */
        NEVER_FIRED
    }

    data class Rule(
        val id: String,
        /** Normalised, lowercase; wildcards keep their `*`. */
        val pattern: String,
        val action: Action,
        val match: Match,
        /** Declared priority; recorded for explanation, never used to decide safety. */
        val priority: Int = if (action == Action.ALLOW) 100 else 90,
        val hits: Long = 0L,
        val lastHit: LastHit = LastHit.UNKNOWN
    ) {
        init {
            require(id.isNotBlank()) { "rule id must not be blank" }
            require(pattern.isNotBlank()) { "rule pattern must not be blank" }
            require(hits >= 0L) { "hits must not be negative" }
        }
    }

    data class Insight(
        val ruleId: String,
        val pattern: String,
        val finding: Finding,
        val severity: Severity,
        val explanation: String,
        /** True only when deleting the rule cannot change any decision. */
        val safeToRemove: Boolean
    )

    data class Report(
        val insights: List<Insight>,
        val analysedRules: Int,
        /** Rules beyond the audit cap, reported rather than ignored. */
        val skippedRules: Int,
        val notes: List<String>
    ) {
        val complete: Boolean get() = skippedRules == 0

        fun countOf(finding: Finding): Int = insights.count { it.finding == finding }

        fun safeToRemove(): List<String> = insights.filter { it.safeToRemove }.map { it.ruleId }.distinct()

        /** A sentence for a person, with the caveat that safe removal is a small, proven set. */
        fun summaryForUser(): String {
            if (analysedRules == 0) return "No rules were audited."
            val safe = safeToRemove().size
            val review = insights.count { !it.safeToRemove }
            val head = "Audited $analysedRules rule(s): $safe can be removed without changing any decision, " +
                "$review need review."
            val caveat = " A rule that has never fired is not necessarily useless; hit data is local and may be incomplete."
            val truncation = if (complete) "" else " $skippedRules rule(s) were not audited."
            return head + caveat + truncation
        }
    }

    /** Bounded so a pathological rule set cannot make the audit itself the problem. */
    const val MAX_AUDITED_RULES = 5_000

    fun audit(
        rules: List<Rule>,
        safetyAllow: Set<String> = emptySet(),
        maxRules: Int = MAX_AUDITED_RULES
    ): Report {
        require(maxRules > 0) { "maxRules must be positive" }
        require(rules.map { it.id }.toSet().size == rules.size) { "rule ids must be unique" }

        val notes = ArrayList<String>()
        val ordered = rules.sortedBy { it.id }
        val audited = if (ordered.size > maxRules) ordered.take(maxRules) else ordered
        val skipped = ordered.size - audited.size
        if (skipped > 0) {
            notes.add("$skipped rule(s) were not audited because the audit is capped at $maxRules rules")
        }

        val insights = ArrayList<Insight>()
        val duplicateIds = HashSet<String>()

        // --- Duplicates: keep the most-used copy (ties broken by id) so hit history survives.
        audited.groupBy { Triple(it.action, it.match, it.pattern) }.forEach { (key, group) ->
            if (group.size < 2) return@forEach
            val retained = group.sortedWith(
                compareByDescending<Rule> { it.hits }.thenBy { it.id }
            ).first()
            group.filter { it.id != retained.id }.forEach { lost ->
                duplicateIds.add(lost.id)
                insights.add(
                    Insight(
                        ruleId = lost.id,
                        pattern = lost.pattern,
                        finding = Finding.DUPLICATE,
                        severity = Severity.LOW,
                        explanation = "same ${key.first.name.lowercase()} ${key.second.name.lowercase()} " +
                            "pattern as rule ${retained.id}, which has more recorded hits and is kept",
                        safeToRemove = true
                    )
                )
            }
        }

        val allows = audited.filter { it.action == Action.ALLOW }
        val safetyDomains = safetyAllow.map { it.lowercase().trimEnd('.') }.filter { it.isNotEmpty() }.toSet()

        for (rule in audited) {
            // A duplicate is reported once; piling further findings onto a rule that is already
            // redundant would inflate the review count without adding information.
            if (rule.id in duplicateIds) continue

            // --- Shadowed: the allow layer is evaluated first, so a covered block rule cannot fire.
            if (rule.action == Action.BLOCK) {
                val cover = allows.firstOrNull { coversAll(it, rule) }
                if (cover != null) {
                    insights.add(
                        Insight(
                            rule.id,
                            rule.pattern,
                            Finding.SHADOWED_BY_ALLOW,
                            Severity.HIGH,
                            "allow rule ${cover.id} covers every domain this block rule could match, and custom " +
                                "allow is evaluated before custom block, so this rule cannot fire",
                            safeToRemove = true
                        )
                    )
                    continue
                }
            }

            // --- Overbroad wildcard: one label (or none) means an entire TLD or everything.
            if (rule.action == Action.BLOCK && rule.match == Match.WILDCARD && wildcardLabels(rule.pattern) <= 1) {
                insights.add(
                    Insight(
                        rule.id,
                        rule.pattern,
                        Finding.OVERBROAD_WILDCARD,
                        Severity.CRITICAL,
                        "this block wildcard addresses ${if (wildcardLabels(rule.pattern) == 0) "no label at all" else "a single label"}, " +
                            "so it blocks an entire top-level domain; narrow it to the site you meant",
                        safeToRemove = false
                    )
                )
                continue
            }

            // --- Safety collision: custom block beats the built-in allowlist, so this breaks app flows.
            if (rule.action == Action.BLOCK && safetyDomains.isNotEmpty()) {
                val hit = safetyDomains.firstOrNull { candidate -> matches(rule, candidate) }
                if (hit != null) {
                    insights.add(
                        Insight(
                            rule.id,
                            rule.pattern,
                            Finding.SAFETY_ALLOW_COLLISION,
                            Severity.HIGH,
                            "this rule covers $hit, which the app keeps reachable for sign-in and updates; " +
                                "custom block is evaluated before the built-in safety allowlist, so the guarantee is broken",
                            safeToRemove = false
                        )
                    )
                    continue
                }
            }

            // --- Never fired: only when the absence is known, not when the data is missing.
            if (rule.hits == 0L && rule.lastHit == LastHit.NEVER) {
                insights.add(
                    Insight(
                        rule.id,
                        rule.pattern,
                        Finding.NEVER_FIRED,
                        Severity.INFO,
                        "no match has been recorded since this rule was added; that is not proof it is unnecessary, " +
                            "because a rule only fires when the matching domain is visited",
                        safeToRemove = false
                    )
                )
            }
        }

        if (insights.isEmpty() && audited.isNotEmpty()) {
            notes.add("no hygiene findings: no duplicates, no provably dead rules and no risky wildcards were found")
        }

        return Report(
            insights = insights.sortedWith(compareBy({ it.severity.ordinal }, { it.ruleId })),
            analysedRules = audited.size,
            skippedRules = skipped,
            notes = notes
        )
    }

    /**
     * True when every domain the block rule could match is also matched by the allow rule.
     * Deliberately conservative: an allow wildcard only covers a block whose pattern is literal.
     */
    private fun coversAll(allow: Rule, block: Rule): Boolean {
        if (allow.action != Action.ALLOW) return false
        if (block.pattern.contains('*')) return false
        return when (allow.match) {
            Match.EXACT -> allow.pattern == block.pattern
            Match.SUBDOMAIN -> block.pattern == allow.pattern || block.pattern.endsWith(".${allow.pattern}")
            Match.WILDCARD -> FilterRuleEngine.matchesWildcard(allow.pattern, block.pattern)
        }
    }

    private fun matches(rule: Rule, domain: String): Boolean = when (rule.match) {
        Match.EXACT -> rule.pattern == domain
        Match.SUBDOMAIN -> domain == rule.pattern || domain.endsWith(".${rule.pattern}")
        Match.WILDCARD -> FilterRuleEngine.matchesWildcard(rule.pattern, domain)
    }

    private fun wildcardLabels(pattern: String): Int =
        pattern.replace("*", "").trim('.').split('.').count { it.isNotBlank() }
}
