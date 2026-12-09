package com.adshield.pro.core.dns

import java.util.Locale

/**
 * Builds the cold-start probe packet (R5-01, Round 5).
 *
 * The tunnel used to claim "protected" the moment the TUN interface existed. Proving that the
 * chosen resolver actually answers requires a real question, and it should be a question that
 * reveals nothing about the user. This builds a minimal, well-formed query for the *resolver's own
 * name* rather than a third-party site, so the probe cannot be used to fingerprint what the user
 * visits.
 *
 * Pure byte assembly - no Android types - so the encoding is unit-testable.
 */
object ProbeQuery {

    /** A record type: the smallest useful answer, and what every resolver must support. */
    const val TYPE_A = 1
    const val CLASS_IN = 1

    /**
     * @param name ASCII host name to ask about
     * @param transactionId 0..65535; callers pass a random value
     * @return the wire query, or null when the name is not encodable (empty label, too long)
     */
    fun build(name: String, transactionId: Int, qType: Int = TYPE_A): ByteArray? {
        val normalised = name.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (normalised.isEmpty()) return null

        val labels = normalised.split('.')
        if (labels.any { it.isEmpty() || it.length > 63 }) return null
        if (labels.any { label -> label.any { !it.isLetterOrDigit() && it != '-' } }) return null

        val qnameLength = labels.sumOf { it.length + 1 } + 1
        if (qnameLength > 255) return null

        val out = ByteArray(12 + qnameLength + 4)
        // Header: ID, flags = RD (recursion desired), QDCOUNT = 1, everything else zero.
        out[0] = ((transactionId ushr 8) and 0xFF).toByte()
        out[1] = (transactionId and 0xFF).toByte()
        out[2] = 0x01
        out[3] = 0x00
        out[4] = 0x00
        out[5] = 0x01
        out[6] = 0x00; out[7] = 0x00
        out[8] = 0x00; out[9] = 0x00
        out[10] = 0x00; out[11] = 0x00

        var cursor = 12
        for (label in labels) {
            out[cursor++] = label.length.toByte()
            for (char in label) out[cursor++] = char.code.toByte()
        }
        out[cursor++] = 0 // root label
        out[cursor++] = ((qType ushr 8) and 0xFF).toByte()
        out[cursor++] = (qType and 0xFF).toByte()
        out[cursor++] = 0
        out[cursor] = CLASS_IN.toByte()
        return out
    }

    /**
     * A name that belongs to the resolver itself, so the probe discloses nothing about the user.
     * Falls back to the IPv4's provider name when a custom configuration leaves the host blank.
     */
    fun probeNameFor(dotHost: String, dohHost: String): String {
        val candidate = dotHost.trim().ifBlank { dohHost.trim() }
        return candidate.trimEnd('.').ifBlank { "one.one.one.one" }
    }

    /** Extracts the host from an https URL without pulling in a URL parser. */
    fun hostOf(url: String): String {
        val afterScheme = url.substringAfter("://", url)
        return afterScheme.substringBefore('/').substringBefore(':').trim().trimEnd('.')
    }
}
