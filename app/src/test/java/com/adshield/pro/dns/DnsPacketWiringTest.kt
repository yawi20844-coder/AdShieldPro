package com.adshield.pro.dns

import com.adshield.pro.engine.dns.IpPacketFraming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end wire-format tests for the VPN DNS responder.
 *
 * These exist because the responder builds raw IP/UDP/TCP packets by hand: if a checksum, length
 * or address field is wrong the client silently discards every answer and DNS appears "broken"
 * while the app reports healthy. Every assertion here fails against a subtly wrong header.
 */
class DnsPacketWiringTest {

    private fun ipv4(s: String) = s.split('.').map { it.toInt().toByte() }.toByteArray()
    private fun ipv6(s: String): ByteArray {
        val out = ByteArray(16)
        val halves = s.split("::")
        require(halves.size <= 2) { "at most one '::' allowed" }
        val head = if (halves[0].isEmpty()) emptyList() else halves[0].split(':')
        val tail = if (halves.size == 2) {
            if (halves[1].isEmpty()) emptyList() else halves[1].split(':')
        } else emptyList()
        val groups = if (halves.size == 2) {
            head + List(8 - head.size - tail.size) { "0" } + tail
        } else head
        require(groups.size == 8) { "IPv6 literal must expand to 8 groups" }
        groups.forEachIndexed { i, g ->
            val v = g.toInt(16)
            out[i * 2] = ((v ushr 8) and 0xFF).toByte()
            out[i * 2 + 1] = (v and 0xFF).toByte()
        }
        return out
    }

    private fun onesComplementSum(data: ByteArray, from: Int, to: Int): Int {
        var sum = 0L
        var i = from
        while (i + 1 < to) {
            sum += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < to) sum += (data[i].toInt() and 0xFF) shl 8
        while (sum shr 16 != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.toInt() and 0xFFFF
    }

    private fun udpRequest(src: String, dst: String, v6: Boolean, payload: ByteArray) =
        IpPacketFraming.ParsedTransportPacket.UdpPacket(
            ipVersion = if (v6) 6 else 4,
            sourceAddress = if (v6) ipv6(src) else ipv4(src),
            destinationAddress = if (v6) ipv6(dst) else ipv4(dst),
            sourcePort = 42817,
            destinationPort = 53,
            payload = payload
        )

    // A realistic blocked-domain answer: 11-byte question, no answers.
    private val dnsAnswer = byteArrayOf(
        0xAB.toByte(), 0xCD.toByte(), 0x81.toByte(), 0x80.toByte(),
        0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x03, 'a'.code.toByte(), 'd'.code.toByte(), 's'.code.toByte(),
        0x03, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
        0x00, 0x00, 0x01, 0x00, 0x01
    )

    @Test
    fun ipv4_udp_response_has_zero_transport_checksum_after_the_pseudo_header() {
        val response = IpPacketFraming.buildUdpResponsePacket(
            udpRequest("10.111.222.33", "10.111.222.34", v6 = false, payload = dnsAnswer),
            dnsAnswer
        )
        assertEquals("IPv4 total length", 20 + 8 + dnsAnswer.size, response.size)
        val udpOffset = 20
        val udpLen = ((response[udpOffset + 4].toInt() and 0xFF) shl 8) or (response[udpOffset + 5].toInt() and 0xFF)
        assertEquals("udp length", 8 + dnsAnswer.size, udpLen)

        // Verify the sender's checksum exactly the way a kernel would: rebuild the pseudo header
        // and require the ones-complement sum over pseudo+UDP+checksum to be 0xFFFF.
        val pseudo = ByteArray(12 + udpLen)
        System.arraycopy(response, 12, pseudo, 0, 4)   // src ip  = responder
        System.arraycopy(response, 16, pseudo, 4, 4)  // dst ip  = client
        pseudo[8] = 0
        pseudo[9] = IpPacketFraming.PROTOCOL_UDP.toByte()
        pseudo[10] = ((udpLen ushr 8) and 0xFF).toByte()
        pseudo[11] = (udpLen and 0xFF).toByte()
        System.arraycopy(response, udpOffset, pseudo, 12, udpLen)
        assertEquals("IPv4 UDP checksum must verify", 0xFFFF, onesComplementSum(pseudo, 0, pseudo.size))
    }

    @Test
    fun ipv4_header_checksum_verifies() {
        val response = IpPacketFraming.buildUdpResponsePacket(
            udpRequest("10.111.222.33", "10.111.222.34", v6 = false, payload = dnsAnswer),
            dnsAnswer
        )
        assertEquals("IPv4 header checksum must verify", 0xFFFF, onesComplementSum(response, 0, 20))
    }

    @Test
    fun ipv6_udp_response_transport_checksum_verifies() {
        val response = IpPacketFraming.buildUdpResponsePacket(
            udpRequest("fd00:1:2:3::11", "fd00:1:2:3::1", v6 = true, payload = dnsAnswer),
            dnsAnswer
        )
        val udpOffset = 40
        val udpLen = ((response[udpOffset + 4].toInt() and 0xFF) shl 8) or (response[udpOffset + 5].toInt() and 0xFF)
        assertEquals("udp length", 8 + dnsAnswer.size, udpLen)

        val pseudo = ByteArray(40 + udpLen)
        System.arraycopy(response, 8, pseudo, 0, 16)
        System.arraycopy(response, 24, pseudo, 16, 16)
        val len = udpLen.toLong()
        pseudo[32] = ((len ushr 24) and 0xFF).toByte()
        pseudo[33] = ((len ushr 16) and 0xFF).toByte()
        pseudo[34] = ((len ushr 8) and 0xFF).toByte()
        pseudo[35] = (len and 0xFF).toByte()
        pseudo[39] = IpPacketFraming.PROTOCOL_UDP.toByte()
        System.arraycopy(response, udpOffset, pseudo, 40, udpLen)
        assertEquals("IPv6 UDP checksum must verify", 0xFFFF, onesComplementSum(pseudo, 0, pseudo.size))
    }

    @Test
    fun response_addresses_and_ports_are_swapped() {
        val response = IpPacketFraming.buildUdpResponsePacket(
            udpRequest("10.111.222.33", "10.111.222.34", v6 = false, payload = dnsAnswer),
            dnsAnswer
        )
        // Sources become destinations: responder 10.111.222.34 -> client 10.111.222.33
        assertEquals("10.111.222.34", (0..3).joinToString(".") { (response[12 + it].toInt() and 0xFF).toString() })
        assertEquals("10.111.222.33", (0..3).joinToString(".") { (response[16 + it].toInt() and 0xFF).toString() })
        val srcPort = ((response[20].toInt() and 0xFF) shl 8) or (response[21].toInt() and 0xFF)
        val dstPort = ((response[22].toInt() and 0xFF) shl 8) or (response[23].toInt() and 0xFF)
        assertEquals("src port", 53, srcPort)
        assertEquals("dst port", 42817, dstPort)
        assertTrue("payload round-trips", dnsAnswer.contentEquals(response.copyOfRange(28, response.size)))
    }

    // ---- Answer-set TTL extraction ----------------------------------------------------------
    // The previous implementation read only the FIRST answer record's TTL. A CNAME with a long
    // TTL in front of an A record with a short TTL was therefore cached for the long lifetime,
    // serving stale addresses. These tests pin the fix in DnsPacketCodec.

    private fun header(
        txId: Int,
        flags: Int,
        qd: Int,
        an: Int,
        ar: Int = 0
    ) = byteArrayOf(
        (txId ushr 8).toByte(), (txId and 0xFF).toByte(),
        (flags ushr 8).toByte(), (flags and 0xFF).toByte(),
        (qd ushr 8).toByte(), (qd and 0xFF).toByte(),
        (an ushr 8).toByte(), (an and 0xFF).toByte(),
        0, 0,
        (ar ushr 8).toByte(), (ar and 0xFF).toByte()
    )

    private fun u32(v: Long) = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte()
    )

    private fun qname(vararg labels: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (l in labels) { out.write(l.length); out.write(l.toByteArray()) }
        out.write(0)
        return out.toByteArray()
    }

    /** Compressed label pointer to offset 12. */
    private fun ptr12() = byteArrayOf(0xC0.toByte(), 0x0C)

    @Test
    fun ttlIsTheMinimumAcrossTheAnswerSet_notTheFirstRecord() {
        val out = java.io.ByteArrayOutputStream()
        out.write(header(0x1234, 0x8180, qd = 1, an = 2))
        out.write(qname("www", "example", "com"))
        out.write(byteArrayOf(0, 1, 0, 1))                       // QTYPE A, QCLASS IN
        // Answer 1: CNAME with TTL 6000 (the long, tempting value)
        out.write(ptr12())
        out.write(byteArrayOf(0, 5, 0, 1))                       // TYPE CNAME
        out.write(u32(6000))
        val rdata = qname("cdn", "example", "net")
        out.write(byteArrayOf(0, rdata.size.toByte()))
        out.write(rdata)
        // Answer 2: A record with TTL 30 (the real lifetime of the data)
        out.write(ptr12())
        out.write(byteArrayOf(0, 1, 0, 1))                       // TYPE A
        out.write(u32(30))
        out.write(byteArrayOf(0, 4))
        out.write(ipv4("93.184.216.34"))

        val packet = out.toByteArray()
        val minTtl = com.adshield.pro.engine.dns.DnsPacketCodec.extractMinAnswerTtlSeconds(packet)
        assertEquals("minimum across the answer set", 30, minTtl)
        // And the legacy wrapper must not report the first record's 6000 either.
        assertEquals("wrapper respects the minimum", 30, com.adshield.pro.engine.dns.DnsPacketCodec.extractResponseTtlSeconds(packet))
    }

    @Test
    fun ttlExtractionIgnoresTheOptPseudoRecord() {
        val out = java.io.ByteArrayOutputStream()
        out.write(header(0x4321, 0x8180, qd = 1, an = 1, ar = 1))
        out.write(qname("a", "example", "com"))
        out.write(byteArrayOf(0, 1, 0, 1))
        out.write(ptr12()); out.write(byteArrayOf(0, 1, 0, 1)); out.write(u32(120))
        out.write(byteArrayOf(0, 4)); out.write(ipv4("1.2.3.4"))
        // OPT record: root name, TYPE 41, class = UDP payload size, TTL 0 (must be ignored)
        out.write(0x00)
        out.write(byteArrayOf(0, 41, 0x10, 0x00)); out.write(u32(0))
        out.write(byteArrayOf(0, 0))
        val ttl = com.adshield.pro.engine.dns.DnsPacketCodec.extractMinAnswerTtlSeconds(out.toByteArray())
        assertEquals("OPT pseudo-record must not drag the TTL to 0", 120, ttl)
    }

    @Test
    fun ttlExtractionReturnsNullForAnEmptyAnswerSet() {
        val out = java.io.ByteArrayOutputStream()
        out.write(header(0x1111, 0x8183, qd = 1, an = 0))  // NXDOMAIN, no answers
        out.write(qname("nope", "example", "com"))
        out.write(byteArrayOf(0, 1, 0, 1))
        assertEquals(null, com.adshield.pro.engine.dns.DnsPacketCodec.extractMinAnswerTtlSeconds(out.toByteArray()))
    }

    @Test
    fun hostileTruncatedAnswerSetDoesNotThrow() {
        // A record claims 500 bytes of RDATA but the packet ends: must return null, never throw.
        val out = java.io.ByteArrayOutputStream()
        out.write(header(0x2222, 0x8180, qd = 1, an = 1))
        out.write(qname("x", "example", "com"))
        out.write(byteArrayOf(0, 1, 0, 1))
        out.write(ptr12()); out.write(byteArrayOf(0, 1, 0, 1)); out.write(u32(60))
        out.write(byteArrayOf(0x01, 0xF4.toByte()))           // rdlength = 500
        out.write(ipv4("1.2.3.4"))                          // but only 4 bytes present
        assertEquals(null, com.adshield.pro.engine.dns.DnsPacketCodec.extractMinAnswerTtlSeconds(out.toByteArray()))
    }

    // ---- QNAME 0x20 anti-spoofing -----------------------------------------------------------

    /** Reads a length-prefixed QNAME starting at [start], returning the dotted name exactly as sent. */
    private fun decodeQname(packet: ByteArray, start: Int): String {
        val sb = StringBuilder()
        var pos = start
        while (pos < packet.size) {
            val len = packet[pos].toInt() and 0xFF
            if (len == 0) break
            if (sb.isNotEmpty()) sb.append('.')
            for (i in 1..len) sb.append((packet[pos + i].toInt() and 0xFF).toChar())
            pos += 1 + len
        }
        return sb.toString()
    }

    private fun buildQuery(txId: Int, labels: List<String>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(header(txId, 0x0100, qd = 1, an = 0))
        out.write(qname(*labels.toTypedArray()))
        out.write(byteArrayOf(0, 1, 0, 1))
        return out.toByteArray()
    }

    @Test
    fun qnameCaseRandomisationUpperCasesOnlyLettersAndPreservesTheQueryShape() {
        val original = buildQuery(0x0BEE, listOf("www", "ex4mple", "com"))
        // Uppercase every letter at odd positions: deterministic pattern.
        val result = com.adshield.pro.engine.dns.DnsPacketCodec.randomiseQnameCase(original) { it % 2 == 1 }!!
        assertEquals("transaction id untouched", 0x0B, result.randomisedQuery[0].toInt() and 0xFF)
        assertEquals("rdlength region untouched (same size)", original.size, result.randomisedQuery.size)
        // Digits and the dot separators must never be case-mutated. The injected predicate sees
        // the index of each letter within the whole QNAME, so odd letters uppercase:
        // w(0)w(1)w(2) . e(3)x(4)4m(5)p(6)l(7)e(8) . c(9)o(10)m(11)
        assertEquals("wWw.Ex4MpLe.CoM", result.expectedCasePattern)
        // Decode the wire QNAME label-by-label (labels are length-prefixed) and prove the bytes on
        // the wire are exactly the pattern we will demand the upstream echo back.
        assertEquals("the actual wire bytes match the pattern", "wWw.Ex4MpLe.CoM", decodeQname(result.randomisedQuery, 12))
        assertTrue(
            "the mangled query must still parse as the same domain",
            com.adshield.pro.engine.dns.DnsPacketCodec.parseQuery(result.randomisedQuery)!!.questionDomain == "www.ex4mple.com"
        )
    }

    @Test
    fun aSpoofedAnswerWithTheWrongLetterCaseIsDetected() {
        val original = buildQuery(0x0BEE, listOf("ads", "example", "com"))
        val randomised = com.adshield.pro.engine.dns.DnsPacketCodec.randomiseQnameCase(original) { true }!!
        // Attacker echoes the name in the original all-lowercase form (the pre-0x20 behaviour).
        val spoof = ByteArray(original.size)
        System.arraycopy(original, 0, spoof, 0, original.size)
        spoof[2] = (spoof[2].toInt() or 0x80).toByte()   // mark as a response
        assertTrue(
            "a lowercased answer must be rejected as a case mismatch",
            !com.adshield.pro.engine.dns.DnsPacketCodec.answerEchoesQnameCase(spoof, randomised.expectedCasePattern)
        )
        // The genuine upstream echoes the exact bytes, so it verifies.
        val genuine = ByteArray(randomised.randomisedQuery.size)
        System.arraycopy(randomised.randomisedQuery, 0, genuine, 0, genuine.size)
        genuine[2] = (genuine[2].toInt() or 0x80).toByte()
        assertTrue(
            "a faithful answer must verify",
            com.adshield.pro.engine.dns.DnsPacketCodec.answerEchoesQnameCase(genuine, randomised.expectedCasePattern)
        )
    }

    @Test
    fun randomisationIsSkippedForQueriesItCannotWalk() {
        // Compression pointers are illegal in a query QNAME; refuse rather than corrupt bytes.
        val out = java.io.ByteArrayOutputStream()
        out.write(header(1, 0x0100, qd = 1, an = 0))
        out.write(ptr12())
        out.write(byteArrayOf(0, 1, 0, 1))
        assertEquals(null, com.adshield.pro.engine.dns.DnsPacketCodec.randomiseQnameCase(out.toByteArray()) { true })
        // Too short to contain a question.
        assertEquals(null, com.adshield.pro.engine.dns.DnsPacketCodec.randomiseQnameCase(ByteArray(8)) { true })
    }

    @Test
    fun randomisationNeverTouchesNonLetterLabels() {
        val result = com.adshield.pro.engine.dns.DnsPacketCodec
            .randomiseQnameCase(buildQuery(7, listOf("123", "456"))) { true }!!
        assertTrue("digits must stay digits", result.expectedCasePattern == "123.456")
    }
}
