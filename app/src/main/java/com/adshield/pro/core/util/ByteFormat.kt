package com.adshield.pro.core.util

import java.security.MessageDigest

/**
 * Dependency-free hashing and byte formatting helpers shared by the OMNISHIELD X
 * intelligence core.
 *
 * Every function here is pure JVM/Kotlin (no Android, no third-party libraries) so the
 * entire engine can be unit-tested on a plain JVM and reused without a change in the
 * Android app. Hashing is only used for integrity/evidence purposes — not as a security
 * boundary — so SHA-256 and SHA-1 are used strictly as fingerprints.
 */
object ByteFormat {

    private const val HEX = "0123456789abcdef"

    fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4])
            sb.append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    fun fromHex(hex: String): ByteArray? {
        val clean = hex.trim()
        if (clean.length % 2 != 0) return null
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun sha256Hex(bytes: ByteArray): String =
        toHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    fun sha1Hex(bytes: ByteArray): String =
        toHex(MessageDigest.getInstance("SHA-1").digest(bytes))

    fun sha1Hex(text: String): String = sha1Hex(text.toByteArray(Charsets.UTF_8))

    /** First [n] hex characters of a SHA-256 digest; used for compact evidence IDs. */
    fun shortFingerprint(text: String, n: Int = 16): String =
        sha256Hex(text).take(n.coerceIn(6, 64))

    fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }
}

/** Small guard so untrusted text never reaches logs or UI unbounded. */
object TextSafety {

    private val CONTROL_CHARS = Regex("[\\u0000-\\u001F\\u007F]")

    fun sanitize(input: String, maxLen: Int = 512): String {
        val stripped = CONTROL_CHARS.replace(input, " ")
        return if (stripped.length <= maxLen) stripped else stripped.take(maxLen) + "…"
    }

    fun isSafePrintable(input: String): Boolean =
        input.none { it.code < 0x20 || it.code == 0x7F }
}
