package com.adshield.pro.core.presentation

import java.util.Locale

/**
 * Picks the CLDR plural category a language actually uses (R11-01, Round 11).
 *
 * English has two forms; Russian has three, Arabic six, Japanese one. Formatting "3 ads" in English
 * and "3 рекламы" in Russian from one "%d ads" pattern produces wrong grammar in languages this app
 * intends to support. The rule is a small table, not a translation service.
 */
object PluralCategory {

    enum class Category { ZERO, ONE, TWO, FEW, MANY, OTHER }

    /** Languages whose rule differs from the English default. */
    fun forCount(count: Long, languageTag: String): Category {
        val n = count.coerceAtLeast(0L)
        val language = languageTag.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
        return when (language) {
            "ja", "zh", "ko", "th", "vi", "id", "ms" -> Category.OTHER
            "fr", "pt" -> if (n == 0L || n == 1L) Category.ONE else Category.OTHER
            "ru", "uk", "sr", "hr", "cs", "sk", "pl" -> russianLike(n)
            "ar" -> arabic(n)
            "he" -> when (n) {
                1L -> Category.ONE
                2L -> Category.TWO
                else -> Category.OTHER
            }
            // English, Filipino, Spanish, German, Italian, Dutch and friends.
            else -> if (n == 1L) Category.ONE else Category.OTHER
        }
    }

    private fun russianLike(n: Long): Category {
        val mod10 = n % 10
        val mod100 = n % 100
        return when {
            mod10 == 1L && mod100 != 11L -> Category.ONE
            mod10 in 2L..4L && mod100 !in 12L..14L -> Category.FEW
            else -> Category.MANY
        }
    }

    private fun arabic(n: Long): Category {
        val mod100 = n % 100
        return when {
            n == 0L -> Category.ZERO
            n == 1L -> Category.ONE
            n == 2L -> Category.TWO
            mod100 in 3L..10L -> Category.FEW
            mod100 in 11L..99L -> Category.MANY
            else -> Category.OTHER
        }
    }

    /** True when the language needs more than one form, so a single literal is a bug. */
    fun requiresMultipleForms(languageTag: String): Boolean =
        forCount(2, languageTag) != forCount(1, languageTag)
}
