package com.adshield.pro.core.presentation

/**
 * Truncates text without splitting a character (R11-06, Round 11).
 *
 * `take(n)` cuts in the middle of a surrogate pair, a combining accent, or a flag emoji, and the
 * result renders as a box or a wrong letter. For a URL shown to a user or a name read aloud, that is
 * a visible defect. This walks code points and keeps combining marks with their base.
 */
object GraphemeText {

    const val ELLIPSIS = "\u2026"

    fun truncate(value: String, maxCodePoints: Int, ellipsis: String = ELLIPSIS): String {
        if (maxCodePoints <= 0) return ""
        var count = 0
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            if (count == maxCodePoints) {
                return value.substring(0, index).trimEnd() + ellipsis
            }
            count++
            index += Character.charCount(codePoint)
        }
        return value
    }

    /** Truncates by visible width in code points, keeping combining marks attached. */
    fun fit(value: String, maxCodePoints: Int): String {
        if (maxCodePoints <= 0) return ""
        val builder = StringBuilder()
        var count = 0
        var index = 0
        while (index < value.length) {
            val codePoint = value.charCountAt(index)
            if (count >= maxCodePoints) break
            builder.append(value, index, index + codePoint)
            index += codePoint
            count++
            // Keep any combining marks that follow, without counting them as characters.
            while (index < value.length) {
                val next = value.codePointAt(index)
                if (!isCombining(next)) break
                builder.appendCodePoint(next)
                index += Character.charCount(next)
            }
        }
        return if (index < value.length) builder.toString() + ELLIPSIS else builder.toString()
    }

    fun length(value: String): Int = value.codePointCount(0, value.length)

    private fun String.charCountAt(index: Int): Int = Character.charCount(codePointAt(index))

    private fun isCombining(codePoint: Int): Boolean {
        val type = Character.getType(codePoint)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt()
    }
}
