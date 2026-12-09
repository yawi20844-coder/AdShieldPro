package com.adshield.pro.dns

import com.adshield.pro.engine.dns.DnsPacketCodec
import com.adshield.pro.engine.dns.Edns0
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for EDNS0 query extension and answer inspection.
 *
 * Without an OPT record the resolver advertises a 512-byte limit and cannot ask for DNSSEC data at
 * all, so legitimate large answers were truncated (forcing a slow TCP retry) and signatures were
 * invisible to the validator.
 */
class Edns0Test {

    private fun u16(v: Int) = byteArrayOf(((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte())
    private fun u32(v: Long) = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte()
    )
    private fun labels(vararg p: String): ByteArray {
        val o = ByteArrayOutputStream(); for (x in p) { o.write(x.length); o.write(x.toByteArray()) }; o.write(0); return o.toByteArray()
    }
    private fun query(name: String): ByteArray =
        byteArrayOf(0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0) +
            labels(*name.split(".").toTypedArray()) + u16(1) + u16(1)

    // ---- query building ------------------------------------------------------

    @Test
    fun addsAnOptRecordAndSetsArCount() {
        val q = query("example.com")
        val out = Edns0.addOptToQuery(q)!!
        assertEquals("ARCOUNT must be 1", 1, ((out[10].toInt() and 0xFF) shl 8) or (out[11].toInt() and 0xFF))
        assertEquals("11 bytes appended (root+TYPE+CLASS+TTL+RDLEN)", q.size + 11, out.size)
        // The question section must survive byte-for-byte, or the upstream rejects the query.
        assertTrue(
            "question section must be byte-identical",
            q.copyOfRange(12, q.size).contentEquals(out.copyOfRange(12, q.size))
        )
        // OPT record layout
        var p = q.size
        assertEquals("root name", 0, out[p].toInt())
        assertEquals("TYPE=41", 41, ((out[p + 1].toInt() and 0xFF) shl 8) or (out[p + 2].toInt() and 0xFF))
        assertEquals("advertised payload", Edns0.DEFAULT_UDP_PAYLOAD_SIZE, ((out[p + 3].toInt() and 0xFF) shl 8) or (out[p + 4].toInt() and 0xFF))
        assertEquals("RDLENGTH must be 0", 0, ((out[p + 9].toInt() and 0xFF) shl 8) or (out[p + 10].toInt() and 0xFF))
    }

    @Test
    fun theDnssecOkBitLivesInTheOptTtl() {
        val q = query("signed.example")
        val withDo = Edns0.addOptToQuery(q, dnssecOk = true)!!
        val withoutDo = Edns0.addOptToQuery(q, dnssecOk = false)!!
        val p = q.size
        val ttlWith = ((withDo[p + 5].toInt() and 0xFF) shl 24) or ((withDo[p + 6].toInt() and 0xFF) shl 16) or
            ((withDo[p + 7].toInt() and 0xFF) shl 8) or (withDo[p + 8].toInt() and 0xFF)
        val ttlWithout = ((withoutDo[p + 5].toInt() and 0xFF) shl 24) or ((withoutDo[p + 6].toInt() and 0xFF) shl 16) or
            ((withoutDo[p + 7].toInt() and 0xFF) shl 8) or (withoutDo[p + 8].toInt() and 0xFF)
        assertEquals(Edns0.DO_BIT, ttlWith)
        assertEquals(0, ttlWithout)
    }

    @Test
    fun payloadSizeIsClampedToSaneBounds() {
        val q = query("example.com")
        val tiny = Edns0.addOptToQuery(q, udpPayloadSize = 1)!!
        val huge = Edns0.addOptToQuery(q, udpPayloadSize = 60_000)!!
        fun sizeOf(pkt: ByteArray): Int {
            val p = q.size
            return ((pkt[p + 3].toInt() and 0xFF) shl 8) or (pkt[p + 4].toInt() and 0xFF)
        }
        assertEquals("never advertise below 512", 512, sizeOf(tiny))
        assertEquals("never advertise above the cap", Edns0.MAX_UDP_PAYLOAD_SIZE, sizeOf(huge))
    }

    @Test
    fun refusesToTouchAQueryThatAlreadyHasRecords() {
        // ARCOUNT != 0: offsets become guesswork, so the caller must send the original.
        val withAr = query("example.com").copyOf().also { it[11] = 1 }
        assertNull(Edns0.addOptToQuery(withAr))
        // Answer or authority records present
        val withAn = query("example.com").copyOf().also { it[7] = 1 }
        assertNull(Edns0.addOptToQuery(withAn))
        assertNull(Edns0.addOptToQuery(ByteArray(4)))
    }

    @Test
    fun theExtendedQueryStillParses() {
        val out = Edns0.addOptToQuery(query("ads.example.com"))!!
        val parsed = DnsPacketCodec.parseQuery(out)
        assertNotNull("an EDNS query must still be a valid query", parsed)
        assertEquals("ads.example.com", parsed!!.questionDomain)
    }

    // ---- answer inspection ---------------------------------------------------

    private fun responseWithOpt(
        rcode: Int = 0,
        extendedRcode: Int = 0,
        doEcho: Boolean = true,
        payload: Int = 1232
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x12, 0x34, (0x81).toByte(), (0x80 or rcode).toByte(), 0, 1, 0, 0, 0, 0, 0, 1))
        out.write(labels("example", "com")); out.write(u16(1)); out.write(u16(1))
        out.write(0x00); out.write(u16(41)); out.write(u16(payload))
        val ttl = (extendedRcode.toLong() shl 24) or (if (doEcho) Edns0.DO_BIT.toLong() else 0L)
        out.write(u32(ttl)); out.write(u16(0))
        return out.toByteArray()
    }

    @Test
    fun readsBackWhatTheUpstreamAdvertised() {
        val opt = Edns0.readOpt(responseWithOpt(payload = 4096))!!
        assertEquals(4096, opt.udpPayloadSize)
        assertTrue("the upstream echoed DO", opt.dnssecOk)
        assertTrue(Edns0.dnssecAcknowledged(responseWithOpt()))
    }

    @Test
    fun anAnswerWithoutOptIsNormalNotAnError() {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x12, 0x34, (0x81).toByte(), 0x80.toByte(), 0, 1, 0, 1, 0, 0, 0, 0))
        out.write(labels("example", "com")); out.write(u16(1)); out.write(u16(1))
        out.write(labels("example", "com")); out.write(u16(1)); out.write(u16(1)); out.write(u32(60))
        out.write(u16(4)); out.write(byteArrayOf(1, 2, 3, 4))
        assertNull("no OPT is not a failure", Edns0.readOpt(out.toByteArray()))
        assertFalse(Edns0.dnssecAcknowledged(out.toByteArray()))
    }

    @Test
    fun fullRcodeCombinesHeaderNibbleAndExtendedByte() {
        // The bug this prevents: BADVERS carries extended RCODE 1 with a header nibble of 0.
        // Reading only the nibble reports NOERROR and the failure gets cached as a success.
        val badvers = responseWithOpt(rcode = 0, extendedRcode = 1)
        assertEquals("extended RCODE high byte must count", 16, Edns0.fullRcode(badvers))
        assertEquals(0, Edns0.fullRcode(responseWithOpt(rcode = 0)))
        assertEquals(3, Edns0.fullRcode(responseWithOpt(rcode = 3)))
    }

    @Test
    fun notImpIsRecognisedAsAnEdnsRejection() {
        assertTrue(Edns0.upstreamRejectedEdns(responseWithOpt(rcode = 4)))
        assertFalse(Edns0.upstreamRejectedEdns(responseWithOpt(rcode = 0)))
    }

    @Test
    fun hostilePacketsNeverThrow() {
        val full = responseWithOpt()
        for (cut in listOf(0, 11, 12, 20, 30, full.size - 1)) {
            runCatching { Edns0.readOpt(full.copyOf(cut)) }.onFailure {
                throw AssertionError("readOpt threw on a $cut-byte packet", it)
            }
            runCatching { Edns0.fullRcode(full.copyOf(cut)) }.onFailure {
                throw AssertionError("fullRcode threw on a $cut-byte packet", it)
            }
        }
    }
}

/**
 * The DNSSEC observation check. Deliberately named "observation": these tests pin what the app may
 * and may not claim, not that a signature is cryptographically valid.
 */
class DnssecObservationTest {

    private fun u16(v: Int) = byteArrayOf(((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte())
    private fun u32(v: Long) = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte()
    )
    private fun labels(vararg p: String): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        for (x in p) { o.write(x.length); o.write(x.toByteArray()) }
        o.write(0); return o.toByteArray()
    }

    private fun answerWith(type: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x12, 0x34, 0x81.toByte(), 0x80.toByte(), 0, 1, 0, 1, 0, 0, 0, 0))
        out.write(labels("example", "com")); out.write(u16(1)); out.write(u16(1))
        out.write(labels("example", "com")); out.write(u16(type)); out.write(u16(1)); out.write(u32(60))
        out.write(u16(2)); out.write(byteArrayOf(0, 0))
        return out.toByteArray()
    }

    @Test
    fun anRrsigIsDetected() {
        org.junit.Assert.assertTrue(
            "RRSIG in the answer section must be reported",
            com.adshield.pro.engine.dns.DnsPacketCodec.answerCarriesDnssecRecords(answerWith(46))
        )
    }

    @Test
    fun aPlainAnswerReportsNoSignatureData() {
        org.junit.Assert.assertFalse(
            "an A record is not signature data",
            com.adshield.pro.engine.dns.DnsPacketCodec.answerCarriesDnssecRecords(answerWith(1))
        )
    }

    @Test
    fun everyDnssecRecordTypeIsRecognised() {
        for (type in listOf(43, 46, 47, 48, 50)) {
            org.junit.Assert.assertTrue(
                "record type $type must be recognised",
                com.adshield.pro.engine.dns.DnsPacketCodec.answerCarriesDnssecRecords(answerWith(type))
            )
        }
    }

    @Test
    fun aTruncatedPacketReportsNothingRatherThanGuessing() {
        val full = answerWith(46)
        for (cut in listOf(0, 12, 20, full.size - 1)) {
            org.junit.Assert.assertFalse(
                com.adshield.pro.engine.dns.DnsPacketCodec.answerCarriesDnssecRecords(full.copyOf(cut))
            )
        }
    }
}
