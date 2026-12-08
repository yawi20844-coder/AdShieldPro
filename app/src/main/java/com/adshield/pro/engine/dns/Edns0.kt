package com.adshield.pro.engine.dns

/**
 * EDNS0 (RFC 6891) support: the difference between "DNS works" and "DNS works on the modern
 * internet".
 *
 * Without an OPT record in the additional section, a resolver must assume the client only accepts
 * 512-byte answers. That has two consequences this app was living with:
 *
 *  1. **Truncation on legitimate records.** A DNSSEC-signed answer, a large DKIM/SPF TXT record or
 *     a busy CDN answer exceeds 512 bytes. The upstream sets TC=1, we retry over TCP, and the query
 *     becomes several times slower for no reason. Some resolvers instead return a partial answer.
 *  2. **No DNSSEC data at all.** The DO (DNSSEC OK) bit lives in the OPT record's TTL field. With no
 *     OPT record we could not even *ask* for signatures, which is why the validator has to say
 *     "protocol-layer only, no DNSSEC" — it was structurally unable to see any.
 *
 * This object builds the OPT record and reads back what the upstream advertised. It deliberately
 * does not claim to *validate* signatures: seeing RRSIGs and reading the AD bit is observation, and
 * the UI must label it as such.
 */
object Edns0 {

    /** Default UDP payload size we advertise. 1232 is the widely recommended safe value. */
    const val DEFAULT_UDP_PAYLOAD_SIZE = 1232

    /** Largest payload we are willing to advertise; anything above is pointless and fragment-prone. */
    const val MAX_UDP_PAYLOAD_SIZE = 4096

    const val TYPE_OPT = 41

    /** DO bit: the top bit of the OPT record's TTL field, per RFC 3225. */
    const val DO_BIT = 0x8000

    /** RCODE 0 NOERROR. */
    const val RCODE_NOERROR = 0

    /** RCODE 4 NOTIMP: the classic answer of a resolver that rejects OPT records outright. */
    const val RCODE_NOTIMP = 4

    data class OptRecord(
        val udpPayloadSize: Int,
        val dnssecOk: Boolean,
        /** Extended RCODE high byte (usually 0). */
        val extendedRcode: Int = 0,
        val version: Int = 0
    )

    /**
     * Builds a complete query with an OPT record appended.
     *
     * Returns null when the query cannot be extended (malformed, or already carrying records in
     * the additional section), in which case the caller must send the original bytes rather than
     * risk corrupting a packet.
     *
     * The returned packet: original header with ARCOUNT=1, original question section verbatim, then
     * a single OPT record with an empty name (root), TYPE=41, CLASS=payload size, TTL=DO bit.
     */
    fun addOptToQuery(query: ByteArray, udpPayloadSize: Int = DEFAULT_UDP_PAYLOAD_SIZE, dnssecOk: Boolean = true): ByteArray? {
        if (query.size < 12) return null
        val qdCount = u16(query, 4)
        val anCount = u16(query, 6)
        val nsCount = u16(query, 8)
        val arCount = u16(query, 10)
        // Refuse to touch anything that already has answer/authority/additional records: the offsets
        // become guesswork and a wrong guess corrupts the question.
        if (anCount != 0 || nsCount != 0 || arCount != 0) return null
        if (qdCount < 1) return null

        val questionEnd = questionSectionEnd(query) ?: return null
        val payload = udpPayloadSize.coerceIn(512, MAX_UDP_PAYLOAD_SIZE)

        val out = ByteArray(questionEnd + 11)
        System.arraycopy(query, 0, out, 0, questionEnd)
        // ARCOUNT = 1
        out[10] = 0
        out[11] = 1

        var p = questionEnd
        out[p++] = 0x00                                   // root name
        out[p++] = 0x00; out[p++] = TYPE_OPT.toByte()     // TYPE = OPT
        out[p++] = ((payload ushr 8) and 0xFF).toByte()   // CLASS = advertised UDP payload size
        out[p++] = (payload and 0xFF).toByte()
        val ttl = if (dnssecOk) DO_BIT else 0             // TTL = extended RCODE/version/flags
        out[p++] = ((ttl ushr 24) and 0xFF).toByte()
        out[p++] = ((ttl ushr 16) and 0xFF).toByte()
        out[p++] = ((ttl ushr 8) and 0xFF).toByte()
        out[p++] = (ttl and 0xFF).toByte()
        out[p++] = 0x00; out[p] = 0x00                    // RDLENGTH = 0
        return out
    }

    /** Offset just past the question section, or null if it cannot be walked. */
    private fun questionSectionEnd(query: ByteArray): Int? {
        val qdCount = u16(query, 4)
        var pos = 12
        repeat(qdCount) {
            // Walk labels without delegation: a query must not use compression here, but tolerate it.
            var jumped = false
            while (true) {
                if (pos >= query.size) return null
                val len = query[pos].toInt() and 0xFF
                if (len == 0) { pos += 1; break }
                if (len and 0xC0 == 0xC0) {
                    if (jumped) return null
                    if (pos + 1 >= query.size) return null
                    jumped = true
                    pos += 2
                    break
                }
                if (len and 0xC0 != 0) return null
                pos += 1 + len
            }
            if (pos + 4 > query.size) return null
            pos += 4                                   // QTYPE + QCLASS
        }
        return pos
    }

    /**
     * Reads the OPT record from an answer's additional section.
     *
     * Returns null when the answer carries no OPT record, which is a normal answer from a resolver
     * that simply does not do EDNS — not an error, and not evidence of tampering.
     */
    fun readOpt(response: ByteArray): OptRecord? {
        if (response.size < 12) return null
        val qdCount = u16(response, 4)
        val anCount = u16(response, 6)
        val nsCount = u16(response, 8)
        val arCount = u16(response, 10)
        if (arCount == 0) return null

        val questionBytes = qdCountQuestionBytes(response, 12, qdCount) ?: return null
        var pos = 12 + questionBytes
        // Skip answer and authority records to reach the additional section.
        repeat(anCount + nsCount) {
            pos = skipRecord(response, pos) ?: return null
        }
        repeat(arCount) {
            val name = DnsPacketCodec.readNameAt(response, pos) ?: return null
            var p = name.nextOffset
            if (p + 10 > response.size) return null
            val type = u16(response, p)
            val payload = u16(response, p + 2)
            val ttl = ((response[p + 4].toInt() and 0xFF) shl 24) or
                ((response[p + 5].toInt() and 0xFF) shl 16) or
                ((response[p + 6].toInt() and 0xFF) shl 8) or
                (response[p + 7].toInt() and 0xFF)
            val rdLen = u16(response, p + 8)
            if (type == TYPE_OPT) {
                return OptRecord(
                    udpPayloadSize = payload,
                    dnssecOk = (ttl and DO_BIT) != 0,
                    extendedRcode = (ttl ushr 24) and 0xFF,
                    version = (ttl ushr 16) and 0xFF
                )
            }
            p += 10 + rdLen
            if (p > response.size) return null
            pos = p
        }
        return null
    }

    /**
     * Full RCODE (RFC 6891 §6.1.3): the header's 4 bits are the low nibble; the OPT record's
     * extended-RCODE byte is the high 8 bits.
     *
     * This matters because a BADVERS/BADSIG response carries a non-zero extended RCODE while the
     * header nibble reads 0 — treating it as NOERROR would cache a failure as a successful answer.
     */
    fun fullRcode(response: ByteArray): Int {
        if (response.size < 12) return -1
        val low = (((response[2].toInt() and 0xFF) shl 8) or (response[3].toInt() and 0xFF)) and 0x000F
        val high = readOpt(response)?.extendedRcode ?: 0
        return (high shl 4) or low
    }

    /** True when the answer advertises DNSSEC data (DO bit echoed). */
    fun dnssecAcknowledged(response: ByteArray): Boolean = readOpt(response)?.dnssecOk == true

    /** True when the upstream explicitly refused EDNS (NOTIMP) so the caller should retry plain. */
    fun upstreamRejectedEdns(response: ByteArray): Boolean = fullRcode(response) == RCODE_NOTIMP

    private fun qdCountQuestionBytes(packet: ByteArray, start: Int, qdCount: Int): Int? {
        var pos = start
        repeat(qdCount) {
            val name = DnsPacketCodec.readNameAt(packet, pos) ?: return null
            pos = name.nextOffset + 4
            if (pos > packet.size) return null
        }
        return pos - start
    }

    private fun skipRecord(packet: ByteArray, start: Int): Int? {
        val name = DnsPacketCodec.readNameAt(packet, start) ?: return null
        val p = name.nextOffset
        if (p + 10 > packet.size) return null
        val rdLen = u16(packet, p + 8)
        val end = p + 10 + rdLen
        return if (end <= packet.size) end else null
    }

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
}
