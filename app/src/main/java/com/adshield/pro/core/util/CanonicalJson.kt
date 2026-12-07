package com.adshield.pro.core.util

/**
 * A tiny deterministic JSON writer used for signed/attested report bodies.
 *
 * Why not kotlinx.serialization: evidence reports, SBOMs and audit bundles must be
 * *byte-for-byte reproducible* so their signatures and hashes can be re-verified later.
 * Reflection-based or map-iteration-order dependent encoders are not guaranteed to be
 * stable across versions, and the intelligence core is deliberately dependency-free so
 * it can be unit-tested off-device. This writer emits keys in the exact order requested
 * by the caller, escapes minimally but correctly, and never writes NaN/Infinity (which
 * are not valid JSON).
 */
object CanonicalJson {

    fun obj(vararg pairs: Pair<String, String>): String = buildString {
        append('{')
        pairs.forEachIndexed { index, (key, rawValue) ->
            if (index > 0) append(',')
            append(quote(key)).append(':').append(rawValue)
        }
        append('}')
    }

    fun arr(values: List<String>): String =
        values.joinToString(prefix = "[", postfix = "]", separator = ",") { it }

    fun str(value: String?): String = if (value == null) "null" else quote(value)

    fun num(value: Long): String = value.toString()

    fun num(value: Int): String = value.toString()

    fun num(value: Double): String =
        if (value.isNaN() || value.isInfinite()) "null" else {
            // Deterministic, locale-independent representation.
            val rounded = kotlin.math.round(value * 10000.0) / 10000.0
            if (rounded == kotlin.math.floor(rounded) && kotlin.math.abs(rounded) < 1e15) {
                rounded.toLong().toString() + ".0"
            } else {
                rounded.toString()
            }
        }

    fun bool(value: Boolean): String = if (value) "true" else "false"

    fun quote(value: String): String = buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (ch.code < 0x20) {
                    append("\\u")
                    append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    fun strArray(values: List<String>): String = arr(values.map { quote(it) })
}
