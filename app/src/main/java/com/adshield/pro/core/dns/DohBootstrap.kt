package com.adshield.pro.core.dns

import com.adshield.pro.core.intel.DomainUtils
import com.adshield.pro.engine.dns.DnsPacketCodec
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Pure DNS-wire operations used to bootstrap encrypted DNS endpoints without a system lookup.
 *
 * Both A and AAAA are supported: an AAAA-only custom DoH endpoint must not be unreachable, and
 * an IPv4-only network must not fail merely because its server returned no AAAA records. Responses
 * are validated by the same anti-spoofing contract as ordinary upstream answers.
 */
object DohBootstrap {
    fun buildQuery(hostname: String, transactionId: Int, qType: Int): ByteArray {
        require(qType == DnsPacketCodec.TYPE_A || qType == DnsPacketCodec.TYPE_AAAA) { "Bootstrap type must be A or AAAA" }
        if (!DomainUtils.isValidHostname(hostname)) throw IOException("Invalid DoH hostname: $hostname")
        val out = ByteArrayOutputStream(64 + hostname.length)
        writeU16(out, transactionId and 0xFFFF)
        writeU16(out, 0x0100) // RD=1
        writeU16(out, 1)
        writeU16(out, 0)
        writeU16(out, 0)
        writeU16(out, 0)
        for (label in hostname.split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            if (bytes.isEmpty() || bytes.size > 63 || bytes.any { (it.toInt() and 0xFF) !in 0x21..0x7E }) {
                throw IOException("Invalid label in DoH hostname: $hostname")
            }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        writeU16(out, qType)
        writeU16(out, DnsPacketCodec.CLASS_IN)
        return out.toByteArray()
    }

    /** Returns validated A/AAAA addresses, or throws rather than accepting a forged answer. */
    fun extractAddresses(rawQuery: ByteArray, response: ByteArray, expectedType: Int): List<String> {
        val query = DnsPacketCodec.parseQuery(rawQuery)
            ?: throw IOException("Malformed bootstrap DNS query")
        require(query.qType == expectedType)
        val result = DnsResponseValidator.validate(
            response = response,
            expectedTxId = query.transactionId,
            questionName = query.questionDomain,
            questionType = query.qType,
            questionClass = query.qClass
        )
        if (!result.accepted || result.rcode != 0) {
            throw IOException("Bootstrap DNS response rejected: ${result.details}")
        }
        return result.answers
            .filter { it.type == expectedType }
            .map { it.data }
            .filter { expectedType == DnsPacketCodec.TYPE_A && DomainUtils.isIpv4Literal(it) ||
                expectedType == DnsPacketCodec.TYPE_AAAA && it.contains(':') && DomainUtils.isIpLiteral(it) }
            .distinct()
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }
}
