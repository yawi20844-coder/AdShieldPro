package com.adshield.pro.core.intel

/**
 * Confusable-character mapping for IDN homograph detection.
 *
 * Limited to the confusables that actually cost users money in practice: Cyrillic and
 * Greek letters that render as Latin, plus a handful of punctuation look-alikes. The map is
 * intentionally small and auditable rather than a full Unicode TR39 table, because a wrong
 * mapping creates false positives against legitimate internationalized domains — and the
 * engine reports this as a *limitation* instead of hiding it.
 */
object Homoglyph {

    /** Maps confusable code points to their Latin skeleton. */
    val CONFUSABLES: Map<Char, String> = mapOf(
        // Cyrillic -> Latin
        'а' to "a", 'е' to "e", 'о' to "o", 'р' to "p", 'с' to "c", 'у' to "y",
        'х' to "x", 'і' to "i", 'ј' to "j", 'ѕ' to "s", 'ԁ' to "d", 'һ' to "h",
        'к' to "k", 'м' to "m", 'н' to "h", 'т' to "t", 'в' to "b", 'г' to "r",
        'п' to "n", 'ц' to "u", 'ѡ' to "w", 'ӏ' to "l", 'ї' to "i", 'ү' to "y",
        'А' to "a", 'В' to "b", 'Е' to "e", 'К' to "k", 'М' to "m", 'Н' to "h",
        'О' to "o", 'Р' to "p", 'С' to "c", 'Т' to "t", 'У' to "y", 'Х' to "x",
        // Greek -> Latin
        'α' to "a", 'β' to "b", 'γ' to "y", 'ε' to "e", 'η' to "n", 'ι' to "i",
        'κ' to "k", 'ν' to "v", 'ο' to "o", 'ρ' to "p", 'σ' to "o", 'τ' to "t",
        'υ' to "u", 'χ' to "x", 'ω' to "w", 'ϲ' to "c", 'ϳ' to "j",
        'Α' to "a", 'Β' to "b", 'Ε' to "e", 'Ζ' to "z", 'Η' to "h", 'Ι' to "i",
        'Κ' to "k", 'Μ' to "m", 'Ν' to "n", 'Ο' to "o", 'Ρ' to "p", 'Τ' to "t",
        'Υ' to "y", 'Χ' to "x",
        // Common Latin extensions / punctuation look-alikes
        'ı' to "i", 'ȷ' to "j", 'ɡ' to "g", 'ʏ' to "y", 'ᴏ' to "o", 'ᴜ' to "u",
        'ᴠ' to "v", 'ᴡ' to "w", 'ᴢ' to "z", 'ᴍ' to "m",
        // Digits used as letters
        '0' to "o", '1' to "l", '3' to "e", '4' to "a", '5' to "s", '7' to "t",
        // Punctuation
        '‐' to "-", '‑' to "-", '–' to "-", '—' to "-", '·' to ".", '。' to ".",
        'ǀ' to "i", 'ꞵ' to "b", 'ᴋ' to "k",
        // Cyrillic letters with no canonical decomposition. NFKD expands 'й'/'ё' into a
        // base letter plus a combining mark, but it leaves 'р'/'у' untouched, so these must
        // be folded explicitly before normalization or mixed-script names slip through.
        'р' to "p", 'у' to "y", 'и' to "u", 'л' to "n", 'д' to "d", 'ф' to "f",
        'ч' to "ch", 'ш' to "w", 'щ' to "w", 'з' to "3", 'б' to "b", 'ж' to "x",
        'Р' to "p", 'У' to "y", 'Д' to "d", 'Ф' to "f", 'Л' to "n", 'З' to "3"
    )

    /**
     * Folds single-codepoint confusables only (no NFKD, no digit folding). Used to compare a
     * registrable name to a brand without touching dots or hyphens.
     */
    fun foldConfusables(text: String): String = buildString(text.length) {
        for (ch in text.lowercase()) {
            append(CONFUSABLES[ch] ?: ch.toString())
        }
    }

    /**
     * The skeleton of a name after canonicalization and confusable folding, with
     * digit-letter substitutions applied ONLY when the token also contains letters
     * (so "4chan" and "1password" are not folded into "achan"/"lpassword").
     */
    fun skeleton(name: String): String {
        // Pass 1: fold single-codepoint confusables first. Doing this before NFKD is what
        // makes multi-character names such as "pаypаl" -> "paypal" work; NFKD alone leaves
        // Cyrillic 'р'/'у' intact (they have no canonical decomposition).
        //
        // Digits are excluded here. CONFUSABLES also contains 0->o, 1->l, 3->e, 4->a, 5->s, 7->t,
        // and folding those in this pass made the guarded digit pass below unreachable dead code:
        // "4chan" became "achan" before the guard ever looked at it. Letter folds are
        // unambiguous (a Cyrillic 'a' IS an 'a' skeleton); digit folds are ambiguous, because the
        // digit may simply be the brand's real name.
        val prefolded = buildString(name.length) {
            for (ch in name.lowercase()) {
                val mapped = if (ch.isDigit()) null else CONFUSABLES[ch]
                append(if (mapped != null) mapped else ch.toString())
            }
        }
        val canonical = java.text.Normalizer.normalize(prefolded, java.text.Normalizer.Form.NFKD)
        val stripped = canonical.filter { it.code < 0x0300 }
        val folded = stripped
        // Digit-as-letter folding applies only to a token that BEGINS with a letter.
        //
        // That is the line between the two shapes this function has to tell apart:
        //   "g00gle"   - interior digits standing in for letters (digits are homoglyphs)
        //   "4chan", "1password", "1337hax0r" - a leading digit is part of the word itself
        //     (leet-speak / "for"), so folding it renames the brand instead of unmasking a forgery.
        // The old guard counted letters AFTER pass 1 had already substituted 0->o, 1->l, 3->e,
        // 4->a, 5->s, 7->t, so the count described the substitutes, not the input: "4chan" reached
        // it as "achan", passed the "mostly letters" test, and was reported as the skeleton of a
        // name it does not resemble. The digit pass below was unreachable dead code for the same
        // reason. Guarding on the first character fixes both, and needs no magic threshold.
        val source = name.trimStart().lowercase()
        val beginsWithLetter = source.isNotEmpty() && source[0].isLetter()
        if (beginsWithLetter) {
            return folded.map { ch ->
                when (ch) {
                    '0' -> 'o'
                    '1' -> 'l'
                    '3' -> 'e'
                    '4' -> 'a'
                    '5' -> 's'
                    '7' -> 't'
                    else -> ch
                }
            }.joinToString("")
        }
        return folded
    }

    /** True when the host contains characters outside basic ASCII letters/digits/dot/hyphen. */
    /**
     * Text-only skeleton for typo-distance comparison. Digits are NOT folded to letters here:
     * "paypa1" must stay one edit away from "paypal", not become "paypal" (distance 0) and then
     * look like a hyphenation match. Homoglyph detection still folds digits via [skeleton].
     */
    fun skeletonText(name: String): String {
        val prefolded = buildString(name.length) {
            for (ch in name.lowercase()) {
                val mapped = CONFUSABLES[ch]
                // Only fold non-digit confusables for text comparison.
                append(if (mapped != null && !ch.isDigit()) mapped else ch.toString())
            }
        }
        return java.text.Normalizer.normalize(prefolded, java.text.Normalizer.Form.NFKD)
            .filter { it.code < 0x0300 }
    }

    fun containsNonAscii(host: String): Boolean = host.any { it.code > 0x7F }

    fun containsMixedScript(host: String): Boolean {
        var hasLatin = false
        var hasCyrillic = false
        var hasGreek = false
        for (ch in host) {
            when (Character.UnicodeBlock.of(ch)) {
                Character.UnicodeBlock.BASIC_LATIN,
                Character.UnicodeBlock.LATIN_1_SUPPLEMENT,
                Character.UnicodeBlock.LATIN_EXTENDED_A,
                Character.UnicodeBlock.LATIN_EXTENDED_B -> if (ch.isLetter()) hasLatin = true
                Character.UnicodeBlock.CYRILLIC,
                Character.UnicodeBlock.CYRILLIC_SUPPLEMENTARY -> hasCyrillic = true
                Character.UnicodeBlock.GREEK,
                Character.UnicodeBlock.GREEK_EXTENDED -> hasGreek = true
                else -> Unit
            }
        }
        return hasLatin && (hasCyrillic || hasGreek)
    }

    /**
     * Decode an xn-- label to its Unicode form for display and analysis. Uses the JDK IDN
     * implementation; returns the input unchanged when it cannot be decoded (never throw).
     */
    fun decodeIdnLabel(host: String): String = runCatching {
        java.net.IDN.toUnicode(host)
    }.getOrDefault(host)
}
