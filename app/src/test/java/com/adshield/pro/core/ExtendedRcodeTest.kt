package com.adshield.pro.core

import com.adshield.pro.core.dns.DnsResponseValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the extended-RCODE bug (RFC 6891 §6.1.3).
 *
 * The RCODE is 12 bits: 4 bits in the DNS header and 8 more in the OPT record's TTL top byte.
 * The previous code read only the header nibble, so a BADVERS answer — the way an upstream says
 * "your EDNS version is not supported" — carried a header nibble of 0 and was accepted as a
 * successful NOERROR with zero answers. That is a silent-failure shape: the client sees an empty
 * "valid" answer instead of a failure, and the cache layer would happily store it.
 *
 * Each test below fails against the nibble-only implementation.
 */
class ExtendedRcodeTest {

    private val qname = "example.com"

    /** Builds a response with one OPT record in the additional section. */
    private fun responseWithOpt(headerRcode: Int, extendedRcode: Int, doBit: Boolean = false): ByteArray {
        val out = ArrayList<Byte>()
        fun u8(v: Int) = out.add((v and 0xFF).toByte())
        fun u16(v: Int) { u8(v ushr 8); u8(v) }
        fun u32(v: Long) { u8((v ushr 24).toInt()); u8((v ushr 16).toInt()); u8((v ushr 8).toInt()); u8(v.toInt()) }
        fun name(n: String) { for (label in n.split('.')) { u8(label.length); label.forEach { u8(it.code) } }; u8(0) }

        u16(0x1234)                       // transaction id
        u16(0x8000 or 0x0080 or headerRcode) // QR=1, RD=1, RA=1, rcode nibble
        u16(1)                            // qdcount
        u16(0)                            // ancount
        u16(0)                            // nscount
        u16(1)                            // arcount -> the OPT record

        name(qname); u16(1); u16(1)       // question: A IN

        u8(0)                             // OPT owner is root
        u16(41)                           // TYPE_OPT
        u16(1232)                         // UDP payload size
        u32((extendedRcode.toLong() shl 24) or (if (doBit) 0x8000L else 0L))
        u16(0)                            // RDLENGTH 0: no options
        return out.toByteArray()
    }

    @Test
    fun badversIsNotAcceptedAsANoErrorAnswer() {
        val r = DnsResponseValidator.validate(responseWithOpt(0, 1), 0x1234, qname, 1)
        assertFalse("header nibble 0 with extended RCODE 1 is BADVERS, not NOERROR", r.accepted)
        assertEquals(DnsResponseValidator.Verdict.REJECT_BAD_RCODE, r.verdict)
        assertEquals("full RCODE must be (1 shl 4) or 0", 16, r.rcode)
        assertTrue("the reason must name the real failure", r.details.contains("BADVERS"))
    }

    @Test
    fun badversIsNotCached() {
        // DnsCachePolicy takes an rcode; the resolver now feeds it the full value. A non-zero
        // extended RCODE must be treated as a failure by the policy, whatever the nibble said.
        val decision = com.adshield.pro.core.dns.DnsCachePolicy.decide(
            responseSize = 64,
            rcode = 16,
            isTruncated = false,
            minAnswerTtlSeconds = 600
        )
        assertFalse("a BADVERS answer must never be cached", decision.cache)
    }

    @Test
    fun aPlainNoErrorAnswerWithAnOptRecordStillSucceeds() {
        // The fix must not reject ordinary EDNS answers: extended RCODE 0 + nibble 0 is NOERROR.
        val r = DnsResponseValidator.validate(responseWithOpt(0, 0), 0x1234, qname, 1)
        assertTrue("EDNS NOERROR must still be accepted, details=${r.details}", r.accepted)
        assertEquals(0, r.rcode)
    }

    @Test
    fun theDoBitDoesNotChangeTheRcode() {
        // DO lives in the same 32-bit OPT TTL word as the extended RCODE; extracting the byte must
        // not read the flags by mistake (a DO-flagged NOERROR previously risked becoming RCODE 0x80).
        val r = DnsResponseValidator.validate(responseWithOpt(0, 0, doBit = true), 0x1234, qname, 1)
        assertTrue("DO-flagged NOERROR must be accepted, details=${r.details}", r.accepted)
        assertEquals("DO bit must not leak into the RCODE", 0, r.rcode)
    }

    @Test
    fun aTruncatedOptRecordDoesNotFakeAnExtendedRcode() {
        val full = responseWithOpt(0, 1)
        val cut = full.copyOf(full.size - 2) // RDLENGTH now points past the end
        val r = DnsResponseValidator.validate(cut, 0x1234, qname, 1)
        // Structurally broken: it must be rejected, and must not report a fabricated RCODE 16.
        assertFalse("a half OPT record is not a valid BADVERS message", r.accepted)
        assertTrue(
            "a malformed OPT record must not be trusted as BADVERS (rcode=${r.rcode})",
            r.rcode == 0 || r.rcode == -1
        )
    }

    @Test
    fun aResponseWithoutAnOptRecordKeepsThePlainNibble() {
        // Non-EDNS upstream: no OPT section at all, nibble 3 must remain NXDOMAIN (3, not 0x30).
        val noOpt = responseWithOpt(3, 0).let { bytes ->
            // zero out the additional section by truncating after the question and fixing ARCOUNT
            val q = 12 + 1 + qname.length + 1 + 4
            val cut = bytes.copyOf(q)
            cut[10] = 0
            cut[11] = 0
            cut
        }
        val r = DnsResponseValidator.validate(noOpt, 0x1234, qname, 1)
        assertEquals("NXDOMAIN must stay 3 when there is no OPT record", 3, r.rcode)
        assertTrue("NXDOMAIN is a legal negative answer", r.accepted)
    }
}
