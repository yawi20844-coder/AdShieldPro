package com.adshield.pro.core.search

/**
 * A query grammar for rules (R22-F01).
 *
 * Today the rules screen filters with a substring match over the pattern and the comment, computed
 * inline in the composer, plus a separate type control. There is no way to ask for one app, one source,
 * or anything from the last week, and every new facet means another inline condition in the screen.
 *
 * This is the grammar, kept small enough to explain in one line: whitespace-separated clauses, all of
 * them ANDed; `type:`, `app:`, `domain:`, `source:`, `since:`; a bare word searches the pattern, the
 * comment and the app; a leading `-` negates one clause; double quotes group a value that contains
 * spaces.
 *
 * Three deliberate refusals:
 *  - **No regular expressions.** A user-supplied pattern run over the whole rule table is a
 *    denial-of-service surface; matching is a literal substring after case folding.
 *  - **No globbing.** `*` is a character that occurs in real patterns.
 *  - **No silent fallbacks.** An unknown field, an empty value or an unterminated quote is an error
 *    that names the problem, because a filter that quietly ignores a clause shows the wrong rows.
 *
 * Negation has one subtlety that is easy to get wrong: a negative clause never matches a row that does
 * not have the field at all. `-app:chrome` should not match a rule with no app.
 *
 * Pure; no Android types, no clock (the caller supplies `nowMs`).
 */
object RuleQuery {

    enum class Field { TEXT, TYPE, APP, DOMAIN, SOURCE, SINCE }

    enum class RuleType { ALLOW, BLOCK, COSMETIC, CUSTOM }

    enum class Unit { HOURS, DAYS, WEEKS }

    data class Clause(val field: Field, val value: String, val negated: Boolean = false, val sinceMs: Long? = null)

    data class Query(val clauses: List<Clause>, val text: String) {
        val isEmpty: Boolean get() = clauses.isEmpty()

        /** Renders the chips the UI shows, so the user sees how the text was understood. */
        fun describe(): String =
            if (clauses.isEmpty()) {
                "everything"
            } else {
                clauses.joinToString(" and ") { c ->
                    val sign = if (c.negated) "not " else ""
                    when (c.field) {
                        Field.TEXT -> "$sign\"${c.value}\""
                        Field.SINCE -> "${sign}since ${c.value}"
                        else -> "$sign${c.field.name.lowercase()}:${c.value}"
                    }
                }
            }

        fun toText(): String = clauses.joinToString(" ") { c ->
            val sign = if (c.negated) "-" else ""
            when (c.field) {
                Field.TEXT -> if (' ' in c.value) "$sign\"${c.value}\"" else "$sign${c.value}"
                Field.SINCE -> "${sign}since:${c.value}"
                else -> "$sign${c.field.name.lowercase()}:${if (' ' in c.value) "\"${c.value}\"" else c.value}"
            }
        }
    }

    sealed interface Result {
        data class Ok(val query: Query) : Result
        data class Error(val message: String) : Result
    }

    /** A row as the matcher sees it; deliberately not the database model. */
    data class Row(
        val type: RuleType,
        val pattern: String,
        val comment: String = "",
        val app: String? = null,
        val source: String? = null,
        val createdAtMs: Long = 0L
    )

    const val MAX_INPUT = 512
    const val MAX_CLAUSES = 8
    const val MAX_VALUE = 128

    val FIELDS: List<String> = listOf("type", "app", "domain", "source", "since")

    fun parse(input: String, nowMs: Long = 0L): Result {
        if (input.length > MAX_INPUT) return Result.Error("the query is longer than $MAX_INPUT characters")

        val tokens = tokenise(input) ?: return Result.Error("a quoted value is not closed")
        if (tokens.size > MAX_CLAUSES) return Result.Error("more than $MAX_CLAUSES clauses")

        val clauses = ArrayList<Clause>()
        for (raw in tokens) {
            if (raw.isEmpty() || raw == "-") continue
            var body = raw
            var negated = false
            if (body.startsWith("-") && body.length > 1) {
                negated = true
                body = body.substring(1)
            }

            val colon = body.indexOf(':')
            if (colon <= 0) {
                // Bare text.
                if (body.length > MAX_VALUE) return Result.Error("a value is longer than $MAX_VALUE characters")
                clauses.add(Clause(Field.TEXT, fold(body), negated))
                continue
            }

            val fieldName = body.substring(0, colon).lowercase()
            var value = body.substring(colon + 1)
            if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length - 1)
            }
            val field = when (fieldName) {
                "type" -> Field.TYPE
                "app" -> Field.APP
                "domain" -> Field.DOMAIN
                "source" -> Field.SOURCE
                "since" -> Field.SINCE
                else -> return Result.Error("unknown field \"$fieldName\"")
            }
            if (value.isBlank()) return Result.Error("$fieldName: has no value")
            if (value.length > MAX_VALUE) return Result.Error("a value is longer than $MAX_VALUE characters")
            if (value.any { it.isISOControl() }) return Result.Error("a value contains a control character")

            if (field == Field.TYPE) {
                val type = runCatching { RuleType.valueOf(value.uppercase()) }.getOrNull()
                    ?: return Result.Error("unknown type \"$value\"")
                clauses.add(Clause(field, type.name, negated))
            } else if (field == Field.SINCE) {
                val span = duration(value) ?: return Result.Error("since: needs a value like 7d, 12h or 2w")
                clauses.add(Clause(field, fold(value), negated, sinceMs = nowMs - span))
            } else {
                clauses.add(Clause(field, fold(value), negated))
            }
        }
        return Result.Ok(Query(clauses, input))
    }

    fun matches(query: Query, row: Row): Boolean = query.clauses.all { clauseMatches(it, row) }

    private fun clauseMatches(c: Clause, row: Row): Boolean {
        val holds = when (c.field) {
            Field.TEXT -> contains(row.pattern, c.value) || contains(row.comment, c.value) ||
                (row.app != null && contains(row.app, c.value))
            Field.TYPE -> row.type.name.equals(c.value, ignoreCase = true)
            Field.APP -> row.app?.let { contains(it, c.value) } ?: false
            Field.DOMAIN -> contains(row.pattern, c.value) || contains(row.comment, c.value)
            Field.SOURCE -> row.source?.let { contains(it, c.value) } ?: false
            Field.SINCE -> c.sinceMs != null && row.createdAtMs >= c.sinceMs
        }
        return if (c.negated) {
            // A negative clause is satisfied only when the field exists and does not hold.
            val exists = when (c.field) {
                Field.APP -> row.app != null
                Field.SOURCE -> row.source != null
                else -> true
            }
            exists && !holds
        } else {
            holds
        }
    }

    private fun contains(haystack: String, needle: String): Boolean =
        haystack.lowercase().contains(needle)

    private fun fold(value: String): String = value.trim().lowercase()

    /** Durations: `12h`, `7d`, `2w`. Anything else is an error. */
    fun duration(value: String): Long? {
        val v = value.trim().lowercase()
        if (v.length < 2) return null
        val unit = v.last()
        val number = v.dropLast(1).toLongOrNull() ?: return null
        if (number <= 0) return null
        return when (unit) {
            'h' -> number * 3_600_000L
            'd' -> number * 86_400_000L
            'w' -> number * 7 * 86_400_000L
            else -> null
        }
    }

    /** Splits on whitespace, keeping double-quoted groups together. Returns null on an unclosed quote. */
    private fun tokenise(input: String): List<String>? {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var inQuotes = false
        for (ch in input) {
            when {
                ch == '"' -> {
                    inQuotes = !inQuotes
                    current.append(ch)
                }
                ch.isWhitespace() && !inQuotes -> {
                    if (current.isNotEmpty()) {
                        out.add(current.toString())
                        current.clear()
                    }
                }
                else -> current.append(ch)
            }
        }
        if (inQuotes) return null
        if (current.isNotEmpty()) out.add(current.toString())
        return out
    }
}
