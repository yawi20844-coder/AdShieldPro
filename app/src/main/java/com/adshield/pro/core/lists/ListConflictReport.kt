package com.adshield.pro.core.lists

/**
 * Compares the bundled lists with the user's own rules (R5-08, Round 5).
 *
 * Users are allowed to override anything - that is the point of custom rules - but the effect
 * should be visible. This finds the three cases that matter: a user allow that beats a bundled
 * block, an exact duplicate of a bundled block, and a user block that a bundled allow already
 * neutralises.
 */
object ListConflictReport {

    data class Finding(
        val domain: String,
        val kind: String,
        val message: String,
    )

    data class Report(val findings: List<Finding>) {
        val userWins: List<Finding> get() = findings.filter { it.kind == "user_allow_wins" }
        val duplicates: List<Finding> get() = findings.filter { it.kind == "duplicate" }
        val ineffective: List<Finding> get() = findings.filter { it.kind == "shadowed_by_allow" }
        val summary: String
            get() = when {
                findings.isEmpty() -> "No conflicts between your rules and the bundled lists."
                else -> "${userWins.size} override(s), ${duplicates.size} duplicate(s), ${ineffective.size} ineffective rule(s)."
            }
    }

    /**
     * @param bundledBlocks domains blocked by bundled lists
     * @param bundledAllows domains explicitly allowed by bundled safety lists
     * @param userBlocks domains the user blocks
     * @param userAllows domains the user allows
     */
    fun analyse(
        bundledBlocks: Set<String>,
        bundledAllows: Set<String>,
        userBlocks: Set<String>,
        userAllows: Set<String>,
    ): Report {
        val normalise = { set: Set<String> -> set.map { it.trim().trimEnd('.').lowercase() }.filter { it.isNotEmpty() }.toSet() }
        val blocks = normalise(bundledBlocks)
        val allows = normalise(bundledAllows)
        val uBlocks = normalise(userBlocks)
        val uAllows = normalise(userAllows)

        val findings = ArrayList<Finding>()
        for (domain in uAllows) {
            if (domain in blocks) {
                findings += Finding(domain, "user_allow_wins", "$domain stays allowed because your rule beats the bundled block.")
            }
        }
        for (domain in uBlocks) {
            if (domain in blocks) {
                findings += Finding(domain, "duplicate", "$domain is already blocked by a bundled list.")
            } else if (domain in allows) {
                findings += Finding(domain, "shadowed_by_allow", "$domain is allowed by a playback-safety list, so your block does nothing.")
            }
        }
        return Report(findings.sortedWith(compareBy({ it.kind }, { it.domain })))
    }
}
