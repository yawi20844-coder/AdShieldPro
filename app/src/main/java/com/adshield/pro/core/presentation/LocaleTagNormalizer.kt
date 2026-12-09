package com.adshield.pro.core.presentation

import java.util.Locale

/**
 * Turns whatever the platform reports into a tag the app can reason about (R11-03, Round 11).
 *
 * Android hands back `en_US`, `fil_PH`, `b+sr+Latn`, or an empty string depending on the API level
 * and the OEM. Every one of those is a support ticket if it reaches a comparison. This canonicalises
 * it, rejects nonsense, and describes how well the app speaks it - without claiming a language the
 * app has no strings for.
 */
object LocaleTagNormalizer {

    /** Languages with hand-checked strings in this app. */
    val FULLY_SUPPORTED = setOf("en", "fil")

    /** Languages where the layout is known to work but strings are not reviewed. */
    val PARTIALLY_SUPPORTED = setOf("es", "de", "fr", "pt", "id", "ja", "ko", "zh", "hi", "ar", "ru")

    enum class Support { FULL, PARTIAL, FALLBACK }

    data class Normalized(val tag: String, val language: String, val support: Support, val description: String)

    fun normalize(raw: String?): Normalized {
        val cleaned = (raw ?: "")
            .trim()
            .removePrefix("b+")
            .replace('+', '-')
            .replace('_', '-')
            .replace(" ", "")
        if (cleaned.isEmpty() || !cleaned[0].isLetter()) {
            return Normalized("en", "en", Support.FALLBACK, "System language unavailable; using English.")
        }
        val parts = cleaned.split('-').filter { it.isNotEmpty() }
        val language = parts.first().lowercase(Locale.ROOT).let { if (it.length <= 3) it else it.take(3) }
        if (language.any { !it.isLetter() } || language.length !in 2..3) {
            return Normalized("en", "en", Support.FALLBACK, "Unrecognised language tag; using English.")
        }
        val canonical = buildList {
            add(language)
            parts.drop(1).forEach { part ->
                when {
                    part.length == 4 && part.all { it.isLetter() } ->
                        add(part[0].uppercaseChar() + part.substring(1).lowercase(Locale.ROOT))
                    part.length == 2 && part.all { it.isLetter() } -> add(part.uppercase(Locale.ROOT))
                    part.length == 3 && part.all { it.isDigit() } -> add(part)
                    part.length >= 4 -> add(part.lowercase(Locale.ROOT))
                }
            }
        }.joinToString("-")

        val support = when (language) {
            in FULLY_SUPPORTED -> Support.FULL
            in PARTIALLY_SUPPORTED -> Support.PARTIAL
            else -> Support.FALLBACK
        }
        val description = when (support) {
            Support.FULL -> "Fully translated."
            Support.PARTIAL -> "Layout supported; some text stays in English."
            Support.FALLBACK -> "Not translated; the app shows English."
        }
        return Normalized(canonical, language, support, description)
    }

    /** The tag to use, falling back to English when the language is not spoken at all. */
    fun effectiveTag(raw: String?): String {
        val normalized = normalize(raw)
        return if (normalized.support == Support.FALLBACK) "en" else normalized.tag
    }
}
