package com.adshield.pro.dns

import com.adshield.pro.engine.dns.DnsPacketCodec
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A forwarder that serves a cache hit with the answer's ORIGINAL TTL restarts the client's TTL clock
 * on every hit. A name looked up more often than its TTL expires then never expires downstream: a
 * host that has been moved keeps resolving to its old address for as long as traffic continues, and
 * the resolver's own cache cap (at most 30 minutes) is invisible to the client, which has already
 * been promised up to a week.
 *
 * These tests pin the wire-level behaviour of `ageResponseTtls`, the function that fixes it.
 */
class CachedTtlAgeingTest {

    private fun u16(v: Int) = byteArrayOf(((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte())
    private fun u32(v: Long) = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte()
    )
    private fun labels(vararg parts: String): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) { out.write(p.length); out.write(p.toByteArray(Charsets.US_ASCII)) }
        out.write(0)
        return out.toByteArray()
    }

    private fun header(txId: Int, anCount: Int, nsCount: Int = 0, arCount: Int = 0, rcode: Int = 0): ByteArray =
        u16(txId) + u16(0x8180 or rcode) + u16(1) + u16(anCount) + u16(nsCount) + u16(arCount)

    private fun question(name: String, qType: Int = 1): ByteArray =
        labels(*name.split(".").toTypedArray()) + u16(qType) + u16(1)

    /** One resource record whose owner is a compression pointer to the question at offset 12. */
    private fun record(type: Int, ttl: Long, rdata: ByteArray = ByteArray(4)): ByteArray =
        u16(0xC00C) + u16(type) + u16(1) + u32(ttl) + u16(rdata.size) + rdata

    /** Reads the 32-bit TTL of a record whose bytes begin at [recordStart]. */
    private fun readTtlAt(packet: ByteArray, recordStart: Int): Long {
        var ttl = 0L
        for (i in 0 until 4) ttl = (ttl shl 8) or (packet[recordStart + 6 + i].toLong() and 0xFF)
        return ttl
    }

    /** Offset of the first answer record: header + question name + QTYPE + QCLASS. */
    private fun firstRecordOffset(nameLen: Int): Int = 12 + nameLen + 4

    private fun answerWithTtls(name: String, vararg ttls: Long): ByteArray {
        var bytes = header(0x1234, ttls.size) + question(name)
        for (t in ttls) bytes += record(1, t, byteArrayOf(1, 2, 3, 4))
        return bytes
    }

    // ---- the defect ----------------------------------------------------------

    @Test
    fun aCacheHitIsServedWithTheRemainingTtlNotTheOriginalOne() {
        val original = answerWithTtls("ads.example.com", 300)
        val aged = DnsPacketCodec.ageResponseTtls(original, elapsedSeconds = 100)

        assertTrue("a changed packet must be a copy, never an in-place edit", original !== aged)
        assertEquals("300s answer 100s later must be served as 200s", 200L, readTtlAt(aged, firstRecordOffset(17)))
        assertEquals(
            "the stored bytes must not be mutated: the next hit needs the full remaining lifetime",
            300L,
            readTtlAt(original, firstRecordOffset(17))
        )
    }

    @Test
    fun zeroElapsedLeavesThePacketByteIdentical() {
        val original = answerWithTtls("ads.example.com", 300)
        val aged = DnsPacketCodec.ageResponseTtls(original, elapsedSeconds = 0)
        assertTrue("nothing to age must not allocate or copy", original === aged)
    }

    @Test
    fun alreadyExpiredRecordsAreFlooredAtZeroNeverWrapped() {
        // An unsigned subtraction here would produce 4294967295 (a week-long TTL) instead of 0.
        val original = answerWithTtls("ads.example.com", 30)
        val aged = DnsPacketCodec.ageResponseTtls(original, elapsedSeconds = 600)
        assertEquals("an expired record must be 0, not a wrapped 2^32-1", 0L, readTtlAt(aged, firstRecordOffset(17)))
    }

    @Test
    fun everyRecordInTheAnswerSectionIsAgedNotJustTheFirst() {
        val original = answerWithTtls("ads.example.com", 300, 60, 900)
        val aged = DnsPacketCodec.ageResponseTtls(original, elapsedSeconds = 45)
        // Walk to each record's TTL field and check all three.
        val qEnd = firstRecordOffset(17)
        assertEquals(255L, readTtlAt(aged, qEnd))
        val second = qEnd + 2 + 10 + 4
        assertEquals(15L, readTtlAt(aged, second))
        val third = second + 2 + 10 + 4
        assertEquals(855L, readTtlAt(aged, third))
    }

    // ---- records that must NOT be aged --------------------------------------

    @Test
    fun optPseudoRecordTtlIsLeftAloneBecauseItCarriesTheExtendedRcode() {
        // Header: 0 answers, 0 authority, 1 additional (OPT). An OPT "TTL" of 0x01000000 encodes
        // extended RCODE 1 (FORMERR). Ageing it to 0 would silently turn a failure into NOERROR.
        val questionPart = question("ads.example.com")
        val optTtl = 0x01000000L
        val opt = u16(0) + u16(41) + u16(1232) + u32(optTtl) + u16(0)
        val packet = header(0x1234, 0, 0, 1) + questionPart + opt

        val aged = DnsPacketCodec.ageResponseTtls(packet, elapsedSeconds = 500)
        assertTrue("with no answer/authority section there is nothing to age", packet === aged)
        assertEquals(
            "OPT metadata must never be rewritten",
            optTtl,
            readTtlAt(packet, 12 + questionPart.size)
        )
    }

    @Test
    fun negativeAnswersAgeTheSoaInTheAuthoritySection() {
        // NXDOMAIN with one SOA in authority: the negative-cache lifetime lives there (RFC 2308),
        // and the answer section is empty, so this is the only TTL that means anything.
        val questionPart = question("gone.example.com")
        val soaRdata = ByteArray(22)
        val packet = header(0x1234, 0, 1, 0, rcode = 3) + questionPart + record(6, 120, soaRdata)

        val aged = DnsPacketCodec.ageResponseTtls(packet, elapsedSeconds = 20)
        assertEquals(
            "the SOA TTL is the negative-cache lifetime and must be aged",
            100L,
            readTtlAt(aged, 12 + questionPart.size)
        )
        assertTrue("the NXDOMAIN RCODE must survive ageing", aged[3].toInt() and 0x0F == 3)
    }

    // ---- hostile input -------------------------------------------------------

    @Test
    fun malformedOrHostilePacketsAreReturnedUnchangedRatherThanPartiallyPatched() {
        val valid = answerWithTtls("ads.example.com", 300)

        val runt = valid.copyOf(11)
        assertTrue("a runt is not a packet", runt === DnsPacketCodec.ageResponseTtls(runt, 10))

        // Header claims far more answers than the bytes hold.
        val lying = valid.copyOf()
        lying[6] = 0x0F; lying[7] = 0xFF.toByte()
        assertTrue("a packet whose counts lie must be returned as-is", lying === DnsPacketCodec.ageResponseTtls(lying, 10))

        // Truncated mid-record: the RDLENGTH overruns the packet.
        val cut = valid.copyOf(valid.size - 2)
        assertTrue("a record truncated mid-RDLENGTH must not be patched", cut === DnsPacketCodec.ageResponseTtls(cut, 10))

        // An implausible record count must be refused instead of walked.
        val absurd = valid.copyOf()
        absurd[6] = 0x0F; absurd[7] = 0xFF.toByte()
        assertEquals(
            "a crafted count must not be walked",
            0x0FFF,
            ((absurd[6].toInt() and 0xFF) shl 8) or (absurd[7].toInt() and 0xFF)
        )
        assertTrue("a crafted count must be refused, not walked", absurd === DnsPacketCodec.ageResponseTtls(absurd, 10))
    }

    @Test
    fun compressedOwnerNamesAreHandledByWalkingTheResponseNotTheQuery() {
        // Owner name is a pointer to offset 12 (0xC00C), so its "extent" is 2 bytes. A naive
        // implementation that assumes a full literal name would read the TTL four bytes late.
        val original = answerWithTtls("a.example.com", 300)
        val aged = DnsPacketCodec.ageResponseTtls(original, elapsedSeconds = 250)
        assertFalse("ageing must actually happen", aged === original)
        assertEquals(50L, readTtlAt(aged, firstRecordOffset(15)))
    }
}
