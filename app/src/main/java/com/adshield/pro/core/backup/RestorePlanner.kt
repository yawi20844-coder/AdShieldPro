package com.adshield.pro.core.backup

/**
 * Turns a decoded backup into a [RestorePlan] — the rules that decide whether a restore is safe.
 *
 * Deliberately free of kotlinx.serialization so it can be executed and tested on a bare JVM: the
 * input is described with small primitive lists rather than JSON types. The repository parses the
 * file and calls this; no data is destroyed until [plan] returns `applicable = true`.
 */
object RestorePlanner {

    /** Highest backup version this build understands. */
    const val SUPPORTED_VERSION = 2

    /** Raw material for the decision, exactly as the file described it. */
    data class Incoming(
        val version: Int?,
        /** One entry per rule object in the file; null marks an entry that was not an object. */
        val rules: List<RestorePlan.RuleInput?>,
        /** True when the file contained a customRules array at all. */
        val rulesArrayPresent: Boolean,
        val protectionMode: String?,
        val browserSiteExceptions: Set<String> = emptySet(),
        val excludedAppPackages: Set<String> = emptySet()
    )

    /**
     * @param incoming parsed file contents
     * @param validateRule returns false when the rule engine rejects the rule
     * @param presentProtectionModes the enum names this build knows
     */
    fun plan(
        incoming: Incoming,
        validateRule: (RestorePlan.RuleInput) -> Boolean,
        presentProtectionModes: Set<String>
    ): RestorePlan {
        val version = incoming.version ?: 1
        if (version !in 1..SUPPORTED_VERSION) {
            return RestorePlan(
                applicable = false,
                fatalReason = if (version > SUPPORTED_VERSION) {
                    "Backup version $version is newer than this build supports " +
                        "($SUPPORTED_VERSION). Update the app, then restore. Nothing was changed."
                } else {
                    "Backup version $version is invalid; expected 1 through $SUPPORTED_VERSION. " +
                        "Nothing was changed."
                }
            )
        }

        val mode = incoming.protectionMode
        if (mode == null || mode !in presentProtectionModes) {
            return RestorePlan(
                applicable = false,
                fatalReason = "Backup has no usable protection mode (got '${mode ?: "none"}'). " +
                    "Nothing was changed."
            )
        }

        val notes = mutableListOf<String>()
        val valid = mutableListOf<RestorePlan.RuleInput>()
        val rejected = mutableListOf<String>()
        incoming.rules.forEachIndexed { index, rule ->
            if (rule == null) {
                rejected += "entry #${index + 1}: not a rule object"
            } else if (validateRule(rule)) {
                valid += rule
            } else {
                rejected += "entry #${index + 1} '${rule.rawPattern.take(60)}': rejected by the rule engine"
            }
        }

        if (rejected.isNotEmpty()) {
            notes += "${rejected.size} of ${incoming.rules.size} rules in this backup could not be " +
                "restored and will NOT be added (the rest will)."
        }

        // Every rule failed: refuse the whole operation rather than wipe a working rule set and
        // replace it with nothing.
        if (incoming.rulesArrayPresent && incoming.rules.isNotEmpty() && valid.isEmpty()) {
            return RestorePlan(
                applicable = false,
                fatalReason = "Every rule in this backup was rejected (${rejected.size}). " +
                    "Your existing rules were not touched.",
                rejectedRules = rejected,
                notes = notes
            )
        }

        notes += if (incoming.rulesArrayPresent) {
            "This restore REPLACES your custom rules and exception lists with the file's " +
                "contents (${valid.size} rules, ${incoming.browserSiteExceptions.size} site " +
                "exceptions, ${incoming.excludedAppPackages.size} excluded apps)."
        } else {
            "This file contains settings but no customRules array. Your existing custom rules " +
                "will be preserved; its exception lists and settings will be restored."
        }

        return RestorePlan(
            applicable = true,
            protectionMode = mode,
            validRules = valid,
            replaceCustomRules = incoming.rulesArrayPresent,
            rejectedRules = rejected,
            browserSiteExceptions = incoming.browserSiteExceptions,
            excludedAppPackages = incoming.excludedAppPackages,
            notes = notes
        )
    }
}
