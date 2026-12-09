package com.adshield.pro.core.presentation

import java.util.Locale

/**
 * Formats a counted noun using the language's own plural forms (R11-02, Round 11).
 *
 * Callers pass the forms they have; the fallback chain is deliberate - a missing "few" for Russian
 * falls back to "many", then "other", and never to an empty string, because a blank label is worse
 * than slightly wrong grammar.
 */
object PluralFormat {

    data class Forms(
        val zero: String? = null,
        val one: String? = null,
        val two: String? = null,
        val few: String? = null,
        val many: String? = null,
        val other: String,
    )

    /** Convenience for the two-form case the codebase mostly uses. */
    fun of(one: String, other: String): Forms = Forms(one = one, other = other)

    fun format(count: Long, languageTag: String, forms: Forms): String {
        val safe = count.coerceAtLeast(0L)
        if (safe == 0L) forms.zero?.let { return it }
        val category = PluralCategory.forCount(safe, languageTag)
        val template = when (category) {
            PluralCategory.Category.ZERO -> forms.zero ?: forms.other
            PluralCategory.Category.ONE -> forms.one ?: forms.other
            PluralCategory.Category.TWO -> forms.two ?: forms.many ?: forms.other
            PluralCategory.Category.FEW -> forms.few ?: forms.many ?: forms.other
            PluralCategory.Category.MANY -> forms.many ?: forms.other
            PluralCategory.Category.OTHER -> forms.other
        }
        return template.replace("%d", String.format(Locale.ROOT, "%d", safe))
    }

    /** "1 ad blocked" / "1284 ads blocked", correct grammar per language. */
    fun blockedAds(count: Long, languageTag: String): String = format(
        count,
        languageTag,
        Forms(
            zero = "No ads blocked yet",
            one = "%d ad blocked",
            few = "%d ads blocked",
            many = "%d ads blocked",
            other = "%d ads blocked",
        ),
    )
}
