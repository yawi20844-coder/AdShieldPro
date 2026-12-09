package com.adshield.pro.core.presentation

import java.util.Locale

/**
 * Search across settings and tool screens (R20-15, EV-028).
 *
 * AdShield has ten screens and well over a hundred toggles. Android users expect a search field
 * that finds "DNS", "DoH", "battery", "Filipino" without knowing which screen owns them. This is
 * a tiny deterministic index: exact title beats prefix beats keyword beats body text, and every
 * result says which field matched so the UI can highlight it.
 */
class SettingsSearchIndex(entries: List<Entry>) {

    data class Entry(
        val id: String,
        val title: String,
        val screen: String,
        val keywords: List<String> = emptyList(),
        val description: String = "",
    )

    data class Hit(
        val entry: Entry,
        val score: Int,
        val matchedField: String,
    )

    private val entries = entries.toList()
    private val prepared = this.entries.map { entry ->
        Prepared(
            entry = entry,
            title = normalise(entry.title),
            keywords = entry.keywords.map(::normalise),
            description = normalise(entry.description),
        )
    }

    private class Prepared(
        val entry: Entry,
        val title: String,
        val keywords: List<String>,
        val description: String,
    )

    fun search(query: String, limit: Int = 10): List<Hit> {
        val tokens = tokens(query)
        if (tokens.isEmpty()) return emptyList()
        val phrase = normalise(query)

        val hits = prepared.mapNotNull { candidate ->
            var total = 0
            var field = ""
            for (token in tokens) {
                val (score, matched) = scoreToken(candidate, token)
                if (score == 0) return@mapNotNull null
                total += score
                if (matched.isNotEmpty() && field.isEmpty()) field = matched
            }
            if (candidate.title == phrase) {
                total += 100
                field = "title"
            }
            Hit(candidate.entry, total, field)
        }

        return hits
            .sortedWith(
                compareByDescending<Hit> { it.score }
                    .thenBy { it.entry.title }
                    .thenBy { it.entry.id },
            )
            .take(limit.coerceAtLeast(1))
    }

    /** "Did you mean" suggestions when the query found nothing. */
    fun suggest(query: String, limit: Int = 3): List<String> {
        val token = normalise(query)
        if (token.isBlank()) return emptyList()
        return entries
            .map { entry ->
                val candidates = listOf(normalise(entry.title)) + normalise(entry.title).split(' ')
                entry.title to candidates.minOf { editDistance(token, it) }
            }
            .filter { it.second <= 2 }
            .distinctBy { it.first }
            .sortedWith(compareBy({ it.second }, { it.first }))
            .map { it.first }
            .take(limit.coerceAtLeast(1))
    }

    private fun scoreToken(candidate: Prepared, token: String): Pair<Int, String> {
        if (candidate.title == token) return 100 to "title"
        if (candidate.title.startsWith(token)) return 80 to "title"
        if (candidate.title.split(' ').any { it.startsWith(token) }) return 70 to "title"
        if (candidate.keywords.any { it == token }) return 60 to "keyword"
        if (candidate.keywords.any { it.startsWith(token) }) return 50 to "keyword"
        if (candidate.title.contains(token)) return 40 to "title"
        if (candidate.keywords.any { it.contains(token) }) return 30 to "keyword"
        if (candidate.description.contains(token)) return 20 to "description"
        return 0 to ""
    }

    private fun tokens(query: String): List<String> =
        normalise(query).split(' ', ',', '.', '-', '_', '/')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    private fun normalise(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()

    /** Bounded Levenshtein distance (band 2); only used for suggestions, never for ranking. */
    private fun editDistance(a: String, b: String): Int {
        if (kotlin.math.abs(a.length - b.length) > 2) return 3
        val previous = IntArray(b.length + 1) { it }
        val current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            var rowMin = current[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
                if (current[j] < rowMin) rowMin = current[j]
            }
            if (rowMin > 2) return 3
            System.arraycopy(current, 0, previous, 0, current.size)
        }
        return previous[b.length]
    }
}
