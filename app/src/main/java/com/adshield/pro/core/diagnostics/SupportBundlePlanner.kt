package com.adshield.pro.core.diagnostics

/**
 * Plans what a user-initiated support bundle may contain (R10-F01).
 *
 * The app has no support bundle today. Adding one is not a neutral act for a DNS-filtering VPN: the
 * evidence that would make a report useful — which queries failed, which rules matched, what the
 * settings are — is exactly the data the product exists to keep on the device. A "just attach your
 * logs" button would undo that in one tap.
 *
 * So the bundle is planned, not assembled ad hoc:
 *
 *  - **Sensitivity is a property of the section, and a caller can only raise it.** A candidate that
 *    claims to be public while living in the query-log section is still treated as user data. The
 *    planner takes the stricter of the two labels, so a mistake cannot downgrade protection.
 *  - **User data is opt-in and always redacted.** With [Policy.includeUserData] false, those items
 *    are excluded with a reason. With it true they are included, but never with
 *    [Redaction.NONE]: domains become fingerprints, other user data becomes aggregates. There is no
 *    configuration that produces a raw domain.
 *  - **Security-relevant evidence is a separate opt-in**, because a receipt can re-identify a device
 *    even when the domain is hashed.
 *  - **A budget is a budget.** Items that do not fit are excluded and named, never silently
 *    truncated, and an included required section is reported as incomplete rather than assumed.
 *
 * Pure and deterministic: the plan is a function of the candidates and the policy, with stable
 * ordering, so the preview shown to the user and the file exported are the same thing.
 */
object SupportBundlePlanner {

    enum class Section(val defaultSensitivity: Sensitivity) {
        BUILD_INFO(Sensitivity.PUBLIC),
        HEALTH_SNAPSHOT(Sensitivity.PUBLIC),
        COUNTERS(Sensitivity.PUBLIC),
        ERROR_DIGEST(Sensitivity.INTERNAL),
        WORKER_HISTORY(Sensitivity.INTERNAL),
        SETTINGS_SUMMARY(Sensitivity.INTERNAL),
        MEMORY_SNAPSHOT(Sensitivity.INTERNAL),
        RULE_TRACE(Sensitivity.USER_DATA),
        QUERY_SAMPLE(Sensitivity.USER_DATA),
        EVIDENCE_RECEIPT(Sensitivity.SECURITY_RELEVANT)
    }

    /** Ordered from least to most sensitive; [strictest] relies on this order. */
    enum class Sensitivity {
        PUBLIC, INTERNAL, USER_DATA, SECURITY_RELEVANT;

        companion object {
            fun strictest(a: Sensitivity, b: Sensitivity): Sensitivity =
                if (a.ordinal >= b.ordinal) a else b
        }
    }

    enum class Redaction {
        /** Only for sections that carry no user data. */
        NONE,

        /** Domains replaced by a salted fingerprint; never reversible on the receiving side alone. */
        DOMAIN_FINGERPRINT,

        /** Only counts and durations cross the boundary. */
        AGGREGATE_ONLY
    }

    /**
     * @param declaredSensitivity what the caller believes the item is; the planner raises it to the
     *        section's default when that is stricter, and never lowers it.
     */
    data class Candidate(
        val id: String,
        val section: Section,
        val bytes: Long,
        val declaredSensitivity: Sensitivity = Sensitivity.PUBLIC
    ) {
        init {
            require(id.isNotBlank()) { "candidate id must not be blank" }
            require(bytes >= 0L) { "bytes must not be negative" }
        }

        val sensitivity: Sensitivity
            get() = Sensitivity.strictest(declaredSensitivity, section.defaultSensitivity)
    }

    data class Policy(
        /** Hard cap for the whole bundle, including the manifest reserve. */
        val maxBytes: Long,
        /** Bytes set aside for the manifest and envelope before any item is considered. */
        val reservedBytes: Long = 0L,
        /** User data is never included unless this is true. */
        val includeUserData: Boolean = false,
        /** Evidence receipts are never included unless this is true. */
        val includeSecurityRelevant: Boolean = false,
        /** Sections the bundle must contain to be considered complete. */
        val requiredSections: Set<Section> = setOf(Section.BUILD_INFO)
    ) {
        init {
            require(maxBytes > 0L) { "maxBytes must be positive" }
            require(reservedBytes >= 0L) { "reservedBytes must not be negative" }
            require(reservedBytes < maxBytes) { "reservedBytes must leave room for content" }
        }

        /** Room available for items once the manifest reserve is honoured. */
        val contentBudget: Long get() = maxBytes - reservedBytes
    }

    data class Included(
        val id: String,
        val section: Section,
        val bytes: Long,
        val redaction: Redaction
    )

    data class Excluded(
        val id: String,
        val section: Section,
        val reason: Reason,
        val explanation: String
    ) {
        enum class Reason { USER_DATA_NOT_ALLOWED, SECURITY_RELEVANT_NOT_ALLOWED, BUDGET, DUPLICATE_ID }
    }

    data class Plan(
        val included: List<Included>,
        val excluded: List<Excluded>,
        val totalBytes: Long,
        val budgetBytes: Long,
        /** True when no item was dropped for budget and every required section is present. */
        val complete: Boolean,
        val notes: List<String>
    ) {
        val isEmpty: Boolean get() = included.isEmpty()

        /** True when every included item carries a redaction (no raw user data can pass). */
        fun allUserDataRedacted(): Boolean =
            included.none { it.section.defaultSensitivity == Sensitivity.USER_DATA && it.redaction == Redaction.NONE }
    }

    fun plan(candidates: List<Candidate>, policy: Policy): Plan {
        val notes = ArrayList<String>()
        val excluded = ArrayList<Excluded>()
        val included = ArrayList<Included>()

        if (candidates.isEmpty()) {
            return Plan(
                included = emptyList(),
                excluded = emptyList(),
                totalBytes = 0L,
                budgetBytes = policy.contentBudget,
                complete = false,
                notes = listOf("no diagnostic items were supplied, so the bundle would be empty")
            )
        }

        val seenIds = HashSet<String>()
        var remaining = policy.contentBudget
        val ordered = candidates.sortedWith(compareBy({ sectionOrder(it.section) }, { it.id }))

        for (candidate in ordered) {
            if (!seenIds.add(candidate.id)) {
                excluded.add(
                    Excluded(
                        candidate.id,
                        candidate.section,
                        Excluded.Reason.DUPLICATE_ID,
                        "duplicate item id; the first occurrence was used"
                    )
                )
                continue
            }

            when (candidate.sensitivity) {
                Sensitivity.USER_DATA -> if (!policy.includeUserData) {
                    excluded.add(
                        Excluded(
                            candidate.id,
                            candidate.section,
                            Excluded.Reason.USER_DATA_NOT_ALLOWED,
                            "contains user data and the policy does not allow it in a bundle"
                        )
                    )
                    continue
                }

                Sensitivity.SECURITY_RELEVANT -> if (!policy.includeSecurityRelevant) {
                    excluded.add(
                        Excluded(
                            candidate.id,
                            candidate.section,
                            Excluded.Reason.SECURITY_RELEVANT_NOT_ALLOWED,
                            "evidence can re-identify a device even when redacted, so it needs an explicit opt-in"
                        )
                    )
                    continue
                }

                Sensitivity.PUBLIC, Sensitivity.INTERNAL -> Unit
            }

            if (candidate.bytes > remaining) {
                excluded.add(
                    Excluded(
                        candidate.id,
                        candidate.section,
                        Excluded.Reason.BUDGET,
                        "needs ${candidate.bytes} bytes but only $remaining of the ${policy.contentBudget}-byte content budget remain"
                    )
                )
                continue
            }

            included.add(
                Included(
                    id = candidate.id,
                    section = candidate.section,
                    bytes = candidate.bytes,
                    redaction = redactionFor(candidate)
                )
            )
            remaining -= candidate.bytes
        }

        val budgetDrops = excluded.count { it.reason == Excluded.Reason.BUDGET }
        val presentSections = included.map { it.section }.toSet()
        val missingRequired = policy.requiredSections - presentSections
        val complete = budgetDrops == 0 && missingRequired.isEmpty()

        if (budgetDrops > 0) {
            notes.add("$budgetDrops item(s) did not fit the ${policy.contentBudget}-byte content budget; they are listed as excluded, not truncated")
        }
        if (missingRequired.isNotEmpty()) {
            notes.add(
                "required section(s) missing: " +
                    missingRequired.sortedBy { sectionOrder(it) }.joinToString(", ") { it.name.lowercase() }
            )
        }
        if (!policy.includeUserData && excluded.any { it.reason == Excluded.Reason.USER_DATA_NOT_ALLOWED }) {
            notes.add("user data was left out: this bundle contains counts and states only")
        }
        if (!policy.includeSecurityRelevant && excluded.any { it.reason == Excluded.Reason.SECURITY_RELEVANT_NOT_ALLOWED }) {
            notes.add("evidence receipts were left out: they need an explicit opt-in")
        }

        val totalBytes = included.sumOf { it.bytes }
        check(totalBytes <= policy.contentBudget) { "planner exceeded its own budget" }

        return Plan(
            included = included,
            excluded = excluded,
            totalBytes = totalBytes,
            budgetBytes = policy.contentBudget,
            complete = complete,
            notes = notes
        )
    }

    /**
     * A sentence the user can read before sharing. Section names and counts only — never an item id,
     * which could encode a hostname, and never a value.
     */
    fun summaryForUser(plan: Plan): String {
        val sections = plan.included.map { it.section }.distinct().size
        val head = if (plan.isEmpty) {
            "This bundle would contain no diagnostic items."
        } else {
            "This bundle contains $sections section(s), ${plan.totalBytes} of ${plan.budgetBytes} bytes."
        }
        val withheld = plan.excluded.count { it.reason != Excluded.Reason.DUPLICATE_ID }
        val tail = if (withheld == 0) {
            "Nothing was withheld."
        } else {
            "$withheld item(s) were left out; the preview lists each one and why."
        }
        val completeness = if (plan.complete) "" else " The bundle is incomplete and will say so."
        return "$head $tail$completeness"
    }

    private fun redactionFor(candidate: Candidate): Redaction = when (candidate.sensitivity) {
        Sensitivity.PUBLIC, Sensitivity.INTERNAL -> Redaction.NONE
        Sensitivity.USER_DATA ->
            if (candidate.section == Section.QUERY_SAMPLE) Redaction.DOMAIN_FINGERPRINT else Redaction.AGGREGATE_ONLY
        Sensitivity.SECURITY_RELEVANT -> Redaction.AGGREGATE_ONLY
    }

    private fun sectionOrder(section: Section): Int = when (section) {
        Section.BUILD_INFO -> 0
        Section.HEALTH_SNAPSHOT -> 1
        Section.COUNTERS -> 2
        Section.ERROR_DIGEST -> 3
        Section.WORKER_HISTORY -> 4
        Section.SETTINGS_SUMMARY -> 5
        Section.MEMORY_SNAPSHOT -> 6
        Section.RULE_TRACE -> 7
        Section.QUERY_SAMPLE -> 8
        Section.EVIDENCE_RECEIPT -> 9
    }
}
