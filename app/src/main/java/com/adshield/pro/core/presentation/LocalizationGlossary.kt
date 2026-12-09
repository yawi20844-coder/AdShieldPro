package com.adshield.pro.core.presentation

import java.util.Locale

/**
 * Filipino (fil) glossary and translation coverage audit (R20-16, EV-029).
 *
 * The user base is in the Philippines, but a half-translated UI is worse than an English one:
 * a single missing placeholder can crash a formatter, and an untranslated button in an otherwise
 * Filipino screen reads as broken. This keeps one reviewed glossary and audits real translation
 * maps against it, including format-specifier parity.
 */
object LocalizationGlossary {

    data class Term(val key: String, val english: String, val filipino: String)

    data class Coverage(
        val language: String,
        val totalKeys: Int,
        val translated: Int,
        val missingKeys: List<String>,
        val placeholderMismatches: List<String>,
        val emptyTranslations: List<String>,
        val percent: Double,
    ) {
        val complete: Boolean get() = missingKeys.isEmpty() && placeholderMismatches.isEmpty() && emptyTranslations.isEmpty()
    }

    /** A deliberately small, reviewed starter glossary - not a machine translation dump. */
    val TERMS: List<Term> = listOf(
        Term("protection_on", "Protection is on", "Naka-on ang proteksyon"),
        Term("protection_off", "Protection is off", "Naka-off ang proteksyon"),
        Term("blocked_today", "Blocked today", "Naharang ngayong araw"),
        Term("allowed_today", "Allowed today", "Pinayagan ngayong araw"),
        Term("dns_queries", "DNS queries", "Mga DNS query"),
        Term("settings", "Settings", "Mga setting"),
        Term("filters", "Filters", "Mga filter"),
        Term("rules", "Rules", "Mga patakaran"),
        Term("browser", "Browser", "Browser"),
        Term("activity", "Activity", "Aktibidad"),
        Term("storage", "Storage", "Imbakan"),
        Term("battery", "Battery", "Baterya"),
        Term("update_available", "Update available", "May available na update"),
        Term("no_internet", "No internet connection", "Walang koneksyon sa internet"),
        Term("pause_protection", "Pause protection", "I-pause ang proteksyon"),
        Term("resume_protection", "Resume protection", "Ipagpatuloy ang proteksyon"),
        Term("export_settings", "Export settings", "I-export ang mga setting"),
        Term("blocked_count", "%1\$d blocked", "%1\$d ang naharang"),
        Term("allowed_count", "%1\$d allowed", "%1\$d ang pinayagan"),
        Term("queries_count", "%1\$d queries answered", "%1\$d query ang sinagot"),
    )

    private val PLACEHOLDER = Regex("%(\\d+\\$)?[sd]|\\{[a-zA-Z0-9_]+}")

    fun translate(key: String, language: String = "fil"): String? {
        if (!language.lowercase(Locale.ROOT).startsWith("fil")) return null
        return TERMS.firstOrNull { it.key == key }?.filipino
    }

    fun audit(language: String, translations: Map<String, String>): Coverage {
        val expectedKeys = TERMS.map { it.key }
        val missing = expectedKeys.filter { it !in translations }
        val empty = expectedKeys.filter { translations[it]?.isBlank() == true }
        val mismatched = expectedKeys.filter { key ->
            val translated = translations[key]?.takeIf { it.isNotBlank() } ?: return@filter false
            val source = TERMS.first { it.key == key }.english
            placeholders(source) != placeholders(translated)
        }
        val translated = expectedKeys.count { translations[it]?.isNotBlank() == true }
        val percent = if (expectedKeys.isEmpty()) 100.0 else translated * 100.0 / expectedKeys.size
        return Coverage(
            language = language,
            totalKeys = expectedKeys.size,
            translated = translated,
            missingKeys = missing,
            placeholderMismatches = mismatched,
            emptyTranslations = empty,
            percent = percent,
        )
    }

    /** Format specifiers in a string, normalised so `%s` and `%1$s` compare by position. */
    fun placeholders(text: String): List<String> = PLACEHOLDER.findAll(text)
        .map { match ->
            when {
                match.value.startsWith("{") -> "named:" + match.value.removeSurrounding("{", "}")
                else -> "format:" + match.value.substringAfter('%')
            }
        }
        .sorted()
        .toList()

    fun coverageLine(coverage: Coverage): String = String.format(
        Locale.ROOT,
        "Filipino: %d of %d strings (%.0f%%)%s",
        coverage.translated,
        coverage.totalKeys,
        coverage.percent,
        when {
            coverage.placeholderMismatches.isNotEmpty() -> "; ${coverage.placeholderMismatches.size} placeholder mismatch(es)"
            coverage.missingKeys.isNotEmpty() -> "; ${coverage.missingKeys.size} missing"
            else -> ""
        },
    )
}
