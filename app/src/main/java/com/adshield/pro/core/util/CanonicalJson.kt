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

    /**
     * Deterministic, locale-independent, VALID JSON number for a Double.
     *
     * Three defects were fixed here, all of which harmed signed payloads:
     *
     * 1. Rounding to 4 decimals turned a small non-zero value into a literal zero
     *    (1e-9 -> "0.0"), so a receipt could attest to evidence weight 0 that was never 0.
     * 2. The same rounding made distinct values collide (0.86752 and 0.867549 hashed and
     *    signed identically), so a signed record could not distinguish two different
     *    confidences - exactly the property a receipt exists to provide.
     * 3. `toString()` on a large value emits exponent notation ("1.0E20"), which is not
     *    legal JSON. A third party verifying an exported bundle with any conforming parser
     *    would reject the document or read a different number than we signed.
     *
     * Doubles are now emitted at full precision, in plain decimal form, with no exponent and
     * a guaranteed fractional part. NaN/Infinity stay as `null` because they are not numbers
     * JSON can express, and silently substituting a finite value would be worse.
     */
    fun num(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return "null"
        if (value == 0.0) return "0.0" // also normalises -0.0
        // Shortest representation that round-trips to the same Double (JDK 19+ semantics,
        // available here as Double.toString with exponent notation removed). This keeps a
        // confidence readable ("0.8675") while remaining exact: parsing it back yields the
        // identical bit pattern. BigDecimal's full expansion was accurate but produced 63
        // characters for 0.8675, which is unusable in a report a human is meant to read.
        val text = java.math.BigDecimal(value.toString()).toPlainString()
        return if (text.contains('.')) text else "$text.0"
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
