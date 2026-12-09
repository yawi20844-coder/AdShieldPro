package com.adshield.pro.data.repository

import com.adshield.pro.domain.model.CustomRule
import com.adshield.pro.engine.filter.FilterRuleEngine

/**
 * Pure validation boundary for user-supplied rule imports and configuration restores.
 *
 * Keeping these checks outside the Room/DataStore transaction makes them directly testable and
 * ensures a malformed backup or an over-limit import is rejected before any persistent mutation.
 */
internal object ConfigurationImportValidator {

    const val MAX_BACKUP_JSON_CHARS = 8_000_000
    const val MAX_IMPORT_CHARS = 8_000_000
    const val MAX_CUSTOM_RULES = 10_000

    fun validateRestoredRules(
        rules: List<CustomRule>,
        filterEngine: FilterRuleEngine
    ): Result<List<CustomRule>> = runCatching {
        require(rules.size <= MAX_CUSTOM_RULES) {
            "Configuration backup contains too many custom rules"
        }

        val validated = rules.map { rule ->
            require(rule.id >= 0L) { "Configuration backup contains an invalid custom-rule ID" }
            require(rule.createdAtEpochMs >= 0L) {
                "Configuration backup contains an invalid rule timestamp"
            }
            filterEngine.validateAndParseRuleInput(
                rawInput = rule.rawPattern,
                explicitType = rule.ruleType,
                explicitMatchType = rule.matchType,
                comment = rule.comment
            ).getOrThrow().copy(
                id = rule.id,
                createdAtEpochMs = rule.createdAtEpochMs,
                isEnabled = rule.isEnabled
            )
        }

        val positiveIds = validated.mapNotNull { it.id.takeIf { id -> id > 0L } }
        require(positiveIds.size == positiveIds.toSet().size) {
            "Configuration backup contains duplicate custom-rule IDs"
        }
        validated
    }

    /**
     * Parses an Adblock/domain text import. Comments and unsupported/malformed lines are ignored,
     * but the complete batch fails before insertion if it would exceed the custom-rule limit.
     */
    fun parseTextImport(
        content: String,
        existingRuleCount: Int,
        filterEngine: FilterRuleEngine
    ): Result<List<CustomRule>> = runCatching {
        require(content.length <= MAX_IMPORT_CHARS) {
            "Rule import is too large (maximum $MAX_IMPORT_CHARS characters)."
        }
        require(existingRuleCount in 0..MAX_CUSTOM_RULES) { "Invalid existing custom-rule count" }

        val parsedRules = ArrayList<CustomRule>()
        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val parsed = filterEngine.validateAndParseRuleInput(line).getOrNull() ?: continue
            require(existingRuleCount + parsedRules.size < MAX_CUSTOM_RULES) {
                "Custom rule limit reached ($MAX_CUSTOM_RULES). No rules were imported."
            }
            parsedRules += parsed
        }
        parsedRules
    }
}
