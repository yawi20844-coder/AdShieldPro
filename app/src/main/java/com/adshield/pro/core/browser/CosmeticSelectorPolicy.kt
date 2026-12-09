package com.adshield.pro.core.browser

/**
 * Validates the CSS selectors the in-app browser injects into pages (R16-F01).
 *
 * `BrowserContentBlocker.isSafeCosmeticSelector` is a character blocklist. It does its job — a
 * selector cannot break out of the CSS literal or reach a script context — but it accepts `*`,
 * `body` and `div`, and any of those hides every element on every page the browser opens. It also
 * has no budget, so a long saved list becomes a large injected string on each navigation, and it
 * rejects silently, so the user never learns why their selector vanished.
 *
 * This policy keeps the character rules and adds the missing ones:
 *
 *  - **Specificity.** A selector must target something specific: at least one class, id or attribute.
 *    Bare type selectors, the universal selector and multi-type compounds are rejected as too broad.
 *  - **No selector pseudo-classes.** `:has(…)` can express page-wide conditions, and `:root` is the
 *    document itself; both are rejected outright rather than reasoned about.
 *  - **Budgets.** At most [MAX_CUSTOM_SELECTORS] entries and [MAX_CSS_BYTES] of serialised CSS, with
 *    deterministic truncation and a reported reason.
 *  - **Reasons.** Every rejection carries an enum and a sentence, so the screen can say what happened.
 *
 * Normalisation only collapses whitespace and trims: CSS class names are case-sensitive in standards
 * mode, so lowercasing would silently change what the user wrote.
 *
 * Pure and deterministic; no Android, no I/O.
 */
object CosmeticSelectorPolicy {

    const val MAX_SELECTOR_LENGTH = 256
    const val MAX_CUSTOM_SELECTORS = 50
    const val MAX_CSS_BYTES = 8 * 1024

    /** Appended to the selector list; kept here so the budget counts what is actually injected. */
    const val HIDE_DECLARATION =
        " { display: none !important; visibility: hidden !important; height: 0 !important; " +
            "min-height: 0 !important; pointer-events: none !important; }"

    enum class Reason {
        /** Nothing left after trimming. */
        EMPTY,

        /** Longer than the documented limit. */
        TOO_LONG,

        /** A character or token that could escape the CSS literal. */
        INJECTION,

        /** No class, id or attribute: the selector targets far more than the user meant. */
        TOO_BROAD,

        /** `:has(…)` and `:root` are page-wide by construction. */
        PAGE_WIDE_PSEUDO,

        /** Accepted by the rules but beyond the count or byte budget. */
        OVER_BUDGET
    }

    data class Rejected(val selector: String, val reason: Reason, val explanation: String)

    data class Plan(
        /** Deterministically ordered, normalised selectors that will be injected. */
        val selectors: List<String>,
        val rejected: List<Rejected>,
        /** Bytes of the serialised selector list, excluding [HIDE_DECLARATION]. */
        val selectorBytes: Int,
        /** True when at least one selector was dropped for the budget rather than for correctness. */
        val truncated: Boolean
    ) {
        /** The CSS the injector should build; `null` when there is nothing to inject. */
        fun cssRule(): String? = if (selectors.isEmpty()) null else selectors.joinToString(", ") + HIDE_DECLARATION

        fun bytesIfSerialised(): Int = cssRule()?.toByteArray(Charsets.UTF_8)?.size ?: 0

        fun summaryForUser(): String = when {
            selectors.isEmpty() && rejected.isEmpty() -> "No custom cosmetic selectors are configured."
            rejected.isEmpty() -> "${selectors.size} custom selector(s) will be applied."
            selectors.isEmpty() -> "None of the ${rejected.size} saved selector(s) could be used; each is listed with its reason."
            else -> "${selectors.size} selector(s) will be applied and ${rejected.size} were not used."
        }
    }

    fun plan(
        customSelectors: Set<String>,
        maxSelectors: Int = MAX_CUSTOM_SELECTORS,
        maxBytes: Int = MAX_CSS_BYTES
    ): Plan {
        require(maxSelectors > 0) { "maxSelectors must be positive" }
        require(maxBytes > 0) { "maxBytes must be positive" }

        val rejected = ArrayList<Rejected>()
        val accepted = ArrayList<String>()
        val seen = HashSet<String>()

        // Sorted so the outcome never depends on set iteration order.
        customSelectors.sorted().forEach { raw ->
            val selector = normalise(raw)
            when {
                selector.isEmpty() -> {
                    rejected.add(
                        Rejected(raw, Reason.EMPTY, "the entry is empty or contains only whitespace")
                    )
                }

                selector.length > MAX_SELECTOR_LENGTH -> {
                    rejected.add(
                        Rejected(raw, Reason.TOO_LONG, "it is longer than the $MAX_SELECTOR_LENGTH-character limit")
                    )
                }

                hasInjection(selector) -> {
                    rejected.add(
                        Rejected(raw, Reason.INJECTION, "it contains a character or token that could break out of the injected CSS")
                    )
                }

                isPageWidePseudo(selector) -> {
                    rejected.add(
                        Rejected(
                            raw,
                            Reason.PAGE_WIDE_PSEUDO,
                            "selector pseudo-classes such as :has(…) and :root affect the whole document, so they are not accepted"
                        )
                    )
                }

                !isSpecific(selector) -> {
                    rejected.add(
                        Rejected(
                            raw,
                            Reason.TOO_BROAD,
                            "it targets by tag name alone, which would hide far more than intended; " +
                                "use a class, an id or an attribute"
                        )
                    )
                }

                seen.contains(selector) -> Unit // duplicate after normalisation: one copy is injected
                else -> {
                    seen.add(selector)
                    accepted.add(selector)
                }
            }
        }

        val kept = ArrayList<String>()
        var bytes = 0
        var truncated = false
        for (selector in accepted) {
            val addition = if (kept.isEmpty()) selector.length else selector.length + 2 // ", " separator
            val overCount = kept.size >= maxSelectors
            val overBytes = bytes + addition > maxBytes
            if (overCount || overBytes) {
                truncated = true
                rejected.add(
                    Rejected(
                        selector,
                        Reason.OVER_BUDGET,
                        if (overCount) {
                            "the custom list is limited to $maxSelectors selectors"
                        } else {
                            "the injected CSS is limited to $maxBytes bytes and this entry would exceed it"
                        }
                    )
                )
                continue
            }
            kept.add(selector)
            bytes += addition
        }

        return Plan(
            selectors = kept,
            rejected = rejected.sortedWith(compareBy({ it.reason.ordinal }, { it.selector })),
            selectorBytes = bytes,
            truncated = truncated
        )
    }

    /** Collapse internal whitespace runs and trim; never change case. */
    fun normalise(raw: String): String = raw.trim().replace(Regex("\\s+"), " ")

    /** The anti-injection rules already enforced by `isSafeCosmeticSelector`, kept verbatim. */
    private fun hasInjection(selector: String): Boolean {
        if (selector.any { it == '<' || it == '\'' || it == '"' || it == '{' || it == '}' || it == ';' || it == '\\' || it.code < 0x20 }) {
            return true
        }
        return selector.contains("url(", ignoreCase = true) || selector.contains('@')
    }

    private fun isPageWidePseudo(selector: String): Boolean {
        val lower = selector.lowercase()
        return lower.contains(":has(") || lower.contains(":root")
    }

    /** At least one class, id or attribute marker: the minimum evidence of intent. */
    private fun isSpecific(selector: String): Boolean =
        selector.any { it == '.' || it == '#' || it == '[' }
}
