package com.adshield.pro.core.backup

/**
 * What a configuration restore is allowed to write, decided BEFORE anything is destroyed.
 *
 * The previous implementation decoded the backup, cleared the custom-rule table, and only then
 * started writing. Three ways that lost user data:
 *
 *  1. **Invalid rules vanished silently.** `mapNotNull { ...getOrNull() }` turned a corrupted or
 *     newer-format rule into nothing. The user restored 40 rules, got 3, and the success message
 *     said "Restored configuration backup (3 custom rules)" without mentioning the 37 discarded.
 *  2. **Swap, not merge.** Site exceptions and excluded apps were only ever ADDED
 *     (`toggle...(true)`), so restoring an old backup left every exception added since then in
 *     place. The restore did not produce the state the file described.
 *  3. **No version gate.** A file from a future version decoded happily and was applied with
 *     whatever fields happened to exist.
 *
 * This type carries the decision; parsing lives in RestorePlanner, which needs kotlinx.serialization.
 * Keeping the decision type free of that dependency means the rules can be unit-tested on a bare JVM.
 */
data class RestorePlan(
    /** True only when the backup may be applied. */
    val applicable: Boolean,
    /** Why it cannot be applied, when [applicable] is false. */
    val fatalReason: String? = null,
    val protectionMode: String? = null,
    /** Rules the engine accepted, in file order. */
    val validRules: List<RuleInput> = emptyList(),
    /** False for legacy/settings-only files that did not contain customRules: preserve existing rules. */
    val replaceCustomRules: Boolean = true,
    /** Human-readable descriptions of rules that will be dropped, with their index. */
    val rejectedRules: List<String> = emptyList(),
    val browserSiteExceptions: Set<String> = emptySet(),
    val excludedAppPackages: Set<String> = emptySet(),
    /** Everything the user must be told. Never silently empty when something was dropped. */
    val notes: List<String> = emptyList()
) {
    data class RuleInput(
        val rawPattern: String,
        val ruleType: String? = null,
        val matchType: String? = null,
        val comment: String? = null,
        val isEnabled: Boolean = true
    )
}
