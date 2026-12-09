package com.adshield.pro.core.browser

import java.util.Locale

/**
 * Catches lookalike domains before the address bar shows them as normal (R6-01, Round 6).
 *
 * `xn--80ak6aa92e.com` renders as `аррӏе.com` - Cyrillic letters that read as "apple". Android's
 * WebView will happily show that to the user as a secure page. This decodes punycode, detects mixed
 * scripts inside one label, and measures whether the result is visually close to a name the user
 * trusts.
 *
 * Pure logic, no Android types, so every rule is unit-testable.
 */
object HomographDetector {

    enum class Risk { NONE, MIXED_SCRIPT, CONFUSABLE }

    data class Verdict(
        val risk: Risk,
        val displayHost: String,
        val reason: String,
    ) {
        val isConcerning: Boolean get() = risk != Risk.NONE
    }

    /** Latin letters that Cyrillic and Greek codepoints are routinely used to imitate. */
    private val CONFUSABLE_TO_LATIN = mapOf(
        '\u0430' to 'a', '\u0435' to 'e', '\u043E' to 'o', '\u0440' to 'p',
        '\u0441' to 'c', '\u0443' to 'y', '\u0445' to 'x', '\u0456' to 'i',
        '\u0455' to 's', '\u0501' to 'd', '\u04BB' to 'h', '\u0458' to 'j', '\u04CF' to 'l',
        '\u0261' to 'g', '\u03BF' to 'o', '\u03B1' to 'a', '\u03BD' to 'v',
        '\u03C1' to 'p', '\u03B9' to 'i', '\u03BA' to 'k',
    )

    /**
     * @param host the host as the URL carries it, punycode and all
     * @param trustedHosts hosts the user would recognise; a confusable match against these is
     *        escalated to [Risk.CONFUSABLE]
     */
    fun inspect(host: String, trustedHosts: Set<String> = emptySet()): Verdict {
        val cleaned = host.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return Verdict(Risk.NONE, "", "")

        val decodedLabels = cleaned.split('.').map { label ->
            if (label.startsWith("xn--")) punycodeDecode(label.removePrefix("xn--")) ?: label else label
        }
        val decodedHost = decodedLabels.joinToString(".")
        val hasMixedLabel = decodedLabels.any { label -> scriptsIn(label).size > 1 }
        val hasNonAscii = decodedLabels.any { label -> label.any { it.code > 0x7F } }

        if (!hasNonAscii) return Verdict(Risk.NONE, cleaned, "")

        if (hasMixedLabel) {
            return Verdict(
                Risk.MIXED_SCRIPT,
                decodedHost,
                "This address mixes alphabets that look alike: $decodedHost, not ${cleaned}.",
            )
        }

        val skeleton = decodeLatinSkeleton(decodedHost)
        val matched = trustedHosts
            .map { it.trim().trimEnd('.').lowercase(Locale.ROOT) }
            .firstOrNull { it.isNotEmpty() && decodeLatinSkeleton(it) == skeleton }
        if (matched != null && matched != cleaned) {
            return Verdict(
                Risk.CONFUSABLE,
                decodedHost,
                "This address only looks like $matched: it is $decodedHost from a different alphabet.",
            )
        }

        return Verdict(Risk.NONE, decodedHost, "")
    }

    /** Maps the confusable characters back to the Latin letter they imitate. */
    fun decodeLatinSkeleton(host: String): String = buildString {
        for (char in host.lowercase(Locale.ROOT)) {
            append(CONFUSABLE_TO_LATIN[char] ?: char)
        }
    }

    private enum class Script { LATIN, CYRILLIC, GREEK, OTHER }

    private fun scriptOf(char: Char): Script = when {
        char.code < 0x80 -> if (char.isLetter()) Script.LATIN else Script.OTHER
        char in '\u0400'..'\u04FF' -> Script.CYRILLIC
        char in '\u0370'..'\u03FF' -> Script.GREEK
        char in '\u1F00'..'\u1FFF' -> Script.GREEK
        else -> Script.OTHER
    }

    private fun scriptsIn(label: String): Set<Script> =
        label.map(::scriptOf).filter { it == Script.LATIN || it == Script.CYRILLIC || it == Script.GREEK }.toSet()

    // --- RFC 3492 decoding, kept here so the check never depends on a network library ---

    private fun punycodeDecode(input: String): String? {
        if (input.isEmpty()) return null
        val output = StringBuilder()
        var cursor: Int
        // Basic code points (if any) come before the last '-'; everything after it, or the whole
        // label when there is no '-', is the encoded extended part.
        val delimiter = input.lastIndexOf('-')
        if (delimiter >= 0) {
            for (index in 0 until delimiter) {
                val char = input[index]
                if (char.code >= 0x80) return null
                output.append(char)
            }
            cursor = delimiter + 1
        } else {
            cursor = 0
        }

        var n = 128
        var i = 0
        var bias = 72
        while (cursor < input.length) {
            val oldI = i
            var weight = 1
            var k = 36
            while (true) {
                if (cursor >= input.length) return null
                val digit = digitValue(input[cursor++]) ?: return null
                i += digit * weight
                if (i < 0) return null // overflow guard
                val threshold = when {
                    k <= bias -> 1
                    k >= bias + 26 -> 26
                    else -> k - bias
                }
                if (digit < threshold) break
                weight *= 36 - threshold
                if (weight < 0) return null
                k += 36
            }
            val outLength = output.length + 1
            bias = adapt(i - oldI, outLength, oldI == 0)
            n += i / outLength
            if (n > 0x10FFFF) return null
            i %= outLength
            output.insert(i, Character.toChars(n)[0])
            i++
        }
        return output.toString()
    }

    private fun digitValue(char: Char): Int? = when (char) {
        in 'a'..'z' -> char - 'a'
        in 'A'..'Z' -> char - 'A'
        in '0'..'9' -> char - '0' + 26
        else -> null
    }

    private fun adapt(delta: Int, numPoints: Int, firstTime: Boolean): Int {
        var value = if (firstTime) delta / 700 else delta / 2
        value += value / numPoints
        var k = 0
        while (value > 455) { // (36 - 1) * 26 / 2
            value /= 35
            k += 36
        }
        return k + (36 * value) / (value + 38)
    }
}
