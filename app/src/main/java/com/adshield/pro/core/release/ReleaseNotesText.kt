package com.adshield.pro.core.release

/**
 * Turns release notes into plain text that is safe to display (R23-F01).
 *
 * The notes come from a remote repository. Nothing displays them today, which means any panel added
 * later would be the first code to touch that text — and the obvious implementation (drop the body into
 * a WebView or a markdown renderer) would hand a repository write, or a compromised account, a way to
 * render arbitrary markup inside a privacy app.
 *
 * So the rules are deliberately dull:
 *  - **Entities are decoded first, then tags are stripped in a bounded loop.** The other order
 *    resurrects markup: `&lt;script&gt;` becomes a tag after decoding.
 *  - **Element content goes with the element** for `script`, `style` and comments, so the code does not
 *    end up as visible text.
 *  - **Links keep their text and lose their target**; images are dropped; nothing is linkified.
 *  - **Nothing is silently dropped at the end.** A note that sanitises to nothing, or one that hits the
 *    length cap, says so.
 *
 * Output is a list of plain lines. There is no HTML, no markdown and no renderer.
 */
object ReleaseNotesText {

    data class Notes(
        val title: String,
        val lines: List<String>,
        val truncated: Boolean,
        val removedElements: Int
    ) {
        val isEmpty: Boolean get() = lines.isEmpty()
    }

    const val MAX_CHARS = 4_000
    const val MAX_LINES = 40
    const val MAX_LINE_CHARS = 100
    const val MAX_TITLE_CHARS = 120
    const val FALLBACK = "No release notes were provided for this version."
    const val TRUNCATED_MARK = "… (the notes were shortened)"

    private val NAMED_ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " "
    )

    private val BLOCK_ELEMENTS = Regex("(?is)<(script|style|head|template)\\b[^>]*>.*?</\\1\\s*>")
    private val COMMENT = Regex("(?s)<!--.*?-->")
    private val IMAGE = Regex("(?is)<img\\b[^>]*>")
    private val BREAK = Regex("(?i)<(br|/p|/div|/li|/h[1-6]|/tr)\\s*/?>")
    private val LIST_ITEM = Regex("(?i)<li\\b[^>]*>")
    private val TAG = Regex("(?s)<[^>]*>")
    private val STRAY_TAG_START = Regex("(?s)<[a-zA-Z!/][^<>]*$")
    private val NUMERIC = Regex("&#(x?)([0-9a-fA-F]{1,6});")
    private val ENTITY = Regex("&([a-zA-Z]{2,6});")

    fun render(raw: String?, title: String? = null, prerelease: Boolean = false): Notes {
        var text = raw ?: ""
        var removed = 0

        // 1. Decode entities first, so encoded markup cannot survive as text that later looks like a tag.
        text = decodeEntities(text)

        // 2. Element blocks, repeatedly, bounded.
        repeat(4) {
            val next = BLOCK_ELEMENTS.replace(text) { removed++; " " }
            if (next == text) return@repeat
            text = next
        }
        val noComments = COMMENT.replace(text) { removed++; "" }
        text = noComments
        text = IMAGE.replace(text) { removed++; "" }

        // 3. Keep line structure, then remove the remaining tags.
        text = LIST_ITEM.replace(text, "- ")
        text = BREAK.replace(text, "\n")
        text = STRAY_TAG_START.replace(text, "")
        text = TAG.replace(text, "")

        // 4. Normalise: tabs to spaces, control characters out, hashes off headings, trim.
        val normalised = StringBuilder()
        for (ch in text) {
            when {
                ch == '\n' -> normalised.append('\n')
                ch == '\t' -> normalised.append(' ')
                ch.isISOControl() -> Unit
                else -> normalised.append(ch)
            }
        }

        var lines = normalised.toString()
            .split('\n')
            .map { line -> line.trimEnd().trimStart().removePrefix("#").removePrefix("#").removePrefix("#").trim() }
            .map { line -> if (line.startsWith("- ")) "- " + line.substring(2).trim() else line }
            .let { collapseBlankRuns(it) }
            .dropWhile { it.isEmpty() }
            .dropLastWhile { it.isEmpty() }

        // 5. Wrap long lines rather than cutting words.
        lines = lines.flatMap { wrap(it) }

        var truncated = false
        if (lines.size > MAX_LINES) {
            lines = lines.take(MAX_LINES)
            truncated = true
        }
        val joined = lines.joinToString("\n")
        if (joined.length > MAX_CHARS) {
            val cut = joined.substring(0, MAX_CHARS)
            val lastBreak = cut.lastIndexOf('\n')
            val kept = if (lastBreak > 0) cut.substring(0, lastBreak) else cut
            lines = kept.split('\n')
            truncated = true
        }
        if (truncated) lines = lines + TRUNCATED_MARK

        val cleanTitle = cleanTitle(title) + if (prerelease) " (pre-release)" else ""
        if (lines.isEmpty()) {
            return Notes(cleanTitle, listOf(FALLBACK), truncated = false, removedElements = removed)
        }
        return Notes(cleanTitle, lines, truncated, removed)
    }

    private fun cleanTitle(title: String?): String {
        val t = (title ?: "").let { decodeEntities(it) }
            .replace(TAG, "")
            .replace("\n", " ")
            .trim()
        return if (t.length > MAX_TITLE_CHARS) t.take(MAX_TITLE_CHARS).trimEnd() else t
    }

    private fun decodeEntities(text: String): String {
        var out = NUMERIC.replace(text) { m ->
            val hex = m.groupValues[1] == "x"
            val code = m.groupValues[2].toIntOrNull(if (hex) 16 else 10) ?: return@replace m.value
            if (code <= 0x20 || code == 0x7f || code > 0x10FFFF) m.value else String(Character.toChars(code))
        }
        out = ENTITY.replace(out) { m -> NAMED_ENTITIES[m.groupValues[1].lowercase()] ?: m.value }
        return out
    }

    private fun collapseBlankRuns(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        var blanks = 0
        for (line in lines) {
            if (line.isBlank()) {
                blanks++
                if (blanks == 1) out.add("")
            } else {
                blanks = 0
                out.add(line)
            }
        }
        return out
    }

    private fun wrap(line: String): List<String> {
        if (line.length <= MAX_LINE_CHARS) return listOf(line)
        val out = ArrayList<String>()
        var rest = line
        while (rest.length > MAX_LINE_CHARS) {
            val slice = rest.substring(0, MAX_LINE_CHARS)
            val at = slice.lastIndexOf(' ')
            val cut = if (at > MAX_LINE_CHARS / 2) at else MAX_LINE_CHARS
            out.add(rest.substring(0, cut).trimEnd())
            rest = rest.substring(cut).trimStart()
        }
        if (rest.isNotEmpty()) out.add(rest)
        return out
    }

    /** For the about screen: one line rather than a panel. */
    fun summary(notes: Notes): String =
        if (notes.isEmpty) FALLBACK else "${notes.title.ifBlank { "This release" }}: ${notes.lines.first()}"
}
