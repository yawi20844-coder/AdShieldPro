package com.adshield.pro.core.util

import java.text.Normalizer
import java.util.Locale

/**
 * Text primitives that must not change meaning with the device locale.
 *
 * The bug this prevents: `"VISA".lowercase()` is "vısa" under the Turkish locale (dotless ı),
 * which breaks brand matching for a user in Türkiye — a silent, locale-dependent detection
 * failure. Every comparison in the intelligence core goes through these functions.
 */
object LocaleSafeText {

    /** Lowercase without locale rules. Use for every comparison key. */
    fun lower(value: String): String = value.lowercase(Locale.ROOT)

    /** Uppercase without locale rules. */
    fun upper(value: String): String = value.uppercase(Locale.ROOT)

    /**
     * Fold to ASCII skeleton: locale-safe lowercase, compatibility decomposition, combining marks
     * removed. Keeps only what carries identity, so "ＰａｙＰａｌ" and "PayPal" compare equal.
     */
    fun skeleton(value: String): String {
        val lowered = lower(value)
        val decomposed = Normalizer.normalize(lowered, Normalizer.Form.NFKD)
        val sb = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            sb.append(ch)
        }
        return sb.toString()
    }

    /** True when the text is pure ASCII (the normal case for real DNS names). */
    fun isAscii(value: String): Boolean = value.all { it.code < 128 }

    /** Escapes control characters so hostile input cannot forge log or UI lines. */
    fun escapeControl(value: String): String = buildString(value.length) {
        for (ch in value) {
            when {
                ch == '\n' -> append("\\n")
                ch == '\r' -> append("\\r")
                ch == '\t' -> append("\\t")
                ch.code < 0x20 || ch.code == 0x7f -> append("\\u%04x".format(Locale.ROOT, ch.code))
                else -> append(ch)
            }
        }
    }
}
