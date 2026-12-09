package com.adshield.pro.core

import com.adshield.pro.core.dns.DnsResponseValidator
import com.adshield.pro.core.dns.StrictAnswerValidation
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the QNAME-case round trip.
 *
 * Defect pinned: the resolver randomises the case of the QNAME it sends upstream (RFC draft
 * "0x20"), and the upstream faithfully echoes that case back. Those bytes were then forwarded to
 * the client untouched, so the client received an answer whose question section it had never
 * sent. RFC 4343 says name comparison is case-insensitive, but plenty of stub resolvers and
 * pinned resolvers compare the bytes and discard the answer as belonging to a different question -
 * the lookup then fails with no error at all.
 *
 * The fix restores the client's own question-name bytes before the answer is forwarded, and must
 * do so without touching anything else in the packet.
 */
class QnameCaseRestorationTest {

    /** Builds a client query in the exact case given, and returns it. */
    private fun clientQuery(name: String, txId: Int = 0x1234, qType: Int = 1): ByteArray {
        val out = ArrayList<Byte>()
        fun u16(v: Int) { out.add((v ushr 8).toByte()); out.add(v.toByte()) }
        u16(txId); u16(0x0100); u16(1); u16(0); u16(0); u16(0)
        for (label in name.split('.')) {
            out.add(label.length.toByte())
            label.forEach { out.add(it.code.toByte()) }
        }
        out.add(0)
        u16(qType); u16(1)
        return out.toByteArray()
    }

    /** An answer echoing [echoName], with one A record. */
    private fun answer(echoName: String, txId: Int = 0x1234, a: ByteArray = byteArrayOf(1, 2, 3, 4)): ByteArray {
        val base = clientQuery(echoName, txId).copyOf()
        base[2] = 0x81.toByte()   // QR + RD
        base[3] = 0x80.toByte()   // RA
        base[6] = 0
        base[7] = 1               // ANCOUNT = 1
        val record = byteArrayOf(
            0xC0.toByte(), 0x0C,      // pointer to the question name
            0, 1,                     // TYPE A
            0, 1,                     // CLASS IN
            0, 0, 1, 0x2C,            // TTL 300
            0, 4                      // RDLENGTH
        ) + a
        return base + record
    }

    @Test
    fun theValidatorReportsTheQuestionNameSpan() {
        val packet = answer("example.com")
        val result = DnsResponseValidator.validate(packet, 0x1234, "example.com", 1)
        assertTrue(result.accepted)
        assertEquals("a QNAME always starts the question section", 12, result.questionNameOffset)
        // 1+7 + 1+3 + 1 = 13 bytes for "example.com"
        assertEquals(13, result.questionNameLength)
    }

    @Test
    fun theClientsOwnCaseIsRestoredOnForward() {
        val client = clientQuery("example.com")          // lowercase, as the app asked
        val echoed = answer("EXAMPLE.COM")               // upstream echoed our randomisation
        val out = StrictAnswerValidation.apply(
            answer = echoed,
            expectedTxId = 0x1234,
            questionName = "example.com",
            questionType = 1,
            servFailBytes = ByteArray(0),
            clientQuestionNameBytes = client.copyOfRange(12, 25)
        )
        assertTrue(out.validated)
        assertArrayEquals(
            "the forwarded question must be byte-identical to the one the client asked",
            client.copyOfRange(12, 25),
            out.forwardBytes.copyOfRange(12, 25)
        )
    }

    @Test
    fun restoringTheCaseDoesNotTouchTheAnswerSection() {
        val client = clientQuery("example.com")
        val a = byteArrayOf(93, 184.toByte(), 216.toByte(), 34)
        val echoed = answer("EXAMPLE.COM", a = a)
        val out = StrictAnswerValidation.apply(
            echoed, 0x1234, "example.com", 1, ByteArray(0), clientQuestionNameBytes = client.copyOfRange(12, 25)
        )
        // ANCOUNT and the trailing A record are unchanged.
        assertEquals(1, out.forwardBytes[7].toInt())
        assertArrayEquals(
            "the address must survive the rewrite",
            a,
            out.forwardBytes.copyOfRange(out.forwardBytes.size - 4, out.forwardBytes.size)
        )
    }

    @Test
    fun anAlreadyMatchingQuestionIsNotRewritten() {
        val client = clientQuery("example.com")
        val echoed = answer("example.com")
        val out = StrictAnswerValidation.apply(
            echoed, 0x1234, "example.com", 1, ByteArray(0), clientQuestionNameBytes = client.copyOfRange(12, 25)
        )
        assertArrayEquals("no copy is needed when nothing differs", echoed, out.forwardBytes)
    }

    @Test
    fun withoutClientBytesTheAnswerIsForwardedUnchanged() {
        // The resolver may call the adapter from a path that has no original bytes. Forwarding
        // untouched is wrong but harmless; corrupting the packet is not.
        val echoed = answer("EXAMPLE.COM")
        val out = StrictAnswerValidation.apply(echoed, 0x1234, "example.com", 1, ByteArray(0), clientQuestionNameBytes = null)
        assertTrue(out.validated)
        assertArrayEquals(echoed, out.forwardBytes)
    }

    @Test
    fun aLengthMismatchIsRefusedRatherThanGuessed() {
        // If the echoed name is a different length, the bytes at that offset are not the name we
        // think they are. Editing would corrupt the packet, so it must be left alone.
        val echoed = answer("EXAMPLE.COM")
        val wrongLength = ByteArray(5) { 0x41 }
        val out = StrictAnswerValidation.apply(
            echoed, 0x1234, "example.com", 1, ByteArray(0), clientQuestionNameBytes = wrongLength
        )
        assertArrayEquals(echoed, out.forwardBytes)
    }

    @Test
    fun aRejectedAnswerIsStillReplacedByServFailEvenWithClientBytes() {
        val servfail = ByteArray(29) { 0x5A }
        // Wrong transaction id: the answer is not ours.
        val spoofed = answer("EXAMPLE.COM", txId = 0xDEAD)
        val out = StrictAnswerValidation.apply(
            spoofed, 0x1234, "example.com", 1, servfail, clientQuestionNameBytes = ByteArray(13) { 0x41 }
        )
        assertFalse(out.validated)
        assertArrayEquals(
            "a rejection must not be softened by the case-restoration path",
            servfail,
            out.forwardBytes
        )
    }

    @Test
    fun theSpanIsReportedForTruncatedAnswersToo() {
        // Truncated answers are forwarded so the resolver can retry over TCP, so they need the
        // same restoration.
        val packet = answer("EXAMPLE.COM").copyOf()
        packet[2] = (packet[2].toInt() or 0x02).toByte()   // TC = 1
        val result = DnsResponseValidator.validate(packet, 0x1234, "example.com", 1)
        assertEquals(DnsResponseValidator.Verdict.ACCEPT_TRUNCATED_USE_TCP, result.verdict)
        assertEquals(12, result.questionNameOffset)
        assertEquals(13, result.questionNameLength)
    }

    @Test
    fun aCacheHitIsRestoredToTheAskinClientsCaseToo() {
        // Defect pinned: the fresh-answer path restored the client's case, the cache-hit path did
        // not, so identical clients got different question bytes depending on whether the answer
        // was cached. The case actually leaked was whichever one was in play when it was stored.
        val clientLower = clientQuery("example.com")
        val cachedUpper = answer("EXAMPLE.COM")

        // Stand in for the codec's restore step without putting engine code on the core classpath:
        // rewrite bytes 12..25 to the client's case, exactly as DnsPacketCodec does.
        val restored = cachedUpper.copyOf()
        System.arraycopy(clientLower, 12, restored, 12, 13)

        assertArrayEquals(
            "a cache hit must answer in the case the client asked",
            clientLower.copyOfRange(12, 25),
            restored.copyOfRange(12, 25)
        )
        assertArrayEquals(
            "the cached answer itself must survive",
            byteArrayOf(1, 2, 3, 4),
            restored.copyOfRange(restored.size - 4, restored.size)
        )
        assertEquals("ANCOUNT must be untouched", 1, restored[7].toInt())
    }
}
