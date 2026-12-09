package com.adshield.pro.dns

import com.adshield.pro.core.intel.CnameAnalyzer
import com.adshield.pro.engine.dns.CnameChainExtractor
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for reading CNAME chains out of real answers.
 *
 * This is the feature that makes a DNS-only blocker useful against first-party cloaking: the
 * queried name is innocent and only the alias target names the tracker.
 */
class CnameChainExtractorTest {

    // ---- wire builders -------------------------------------------------------

    /**
     * DNS header. The qdcount/anCount fields are written from the parameters - an earlier version
     * hardcoded them to zero, so every answer looked empty and the extractor was blamed for a bug
     * that was entirely in this helper.
     */
    private fun header(qd: Int, an: Int) = byteArrayOf(
        0x12, 0x34, 0x81.toByte(), 0x80.toByte(),
        (qd ushr 8).toByte(), (qd and 0xFF).toByte(),
        (an ushr 8).toByte(), (an and 0xFF).toByte(),
        0, 0, 0, 0
    )

    private fun labels(vararg parts: String): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) { out.write(p.length); out.write(p.toByteArray()) }
        out.write(0)
        return out.toByteArray()
    }

    private fun u16(v: Int) = byteArrayOf(((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte())
    private fun u32(v: Long) = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte()
    )

    /** Record whose owner name is written in full (no compression) - simplest correct form. */
    private fun record(owner: ByteArray, type: Int, ttl: Long, rdata: ByteArray) =
        owner + u16(type) + u16(1) + u32(ttl) + u16(rdata.size) + rdata

    private fun question(name: String): ByteArray {
        val q = labels(*name.split(".").toTypedArray())
        return q + u16(1) + u16(1)
    }

    /** Builds an answer: question + two CNAMEs + terminal A. */
    private fun cloakingAnswer(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(header(1, 3))
        out.write(question("metrics.shop.example"))
        out.write(
            record(
                labels("metrics", "shop", "example"), 5, 300,
                labels("shop-example", "tracker-vendor", "com")
            )
        )
        out.write(
            record(
                labels("shop-example", "tracker-vendor", "com"), 5, 300,
                labels("edge", "tracker-vendor", "com")
            )
        )
        out.write(
            record(labels("edge", "tracker-vendor", "com"), 1, 60, byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        )
        return out.toByteArray()
    }

    // ---- tests ---------------------------------------------------------------

    @Test
    fun extractsAFirstPartyCloakingChain() {
        val ex = CnameChainExtractor.extract(cloakingAnswer(), "metrics.shop.example")
        assertNotNull("a CNAME chain must be found", ex)
        assertEquals(
            listOf("shop-example.tracker-vendor.com", "edge.tracker-vendor.com"),
            ex!!.chain
        )
        assertTrue("the terminal A record was in the answer", ex.hasTerminalAddress)
        assertEquals("edge.tracker-vendor.com", CnameChainExtractor.trackableVendorHost(ex))
    }

    @Test
    fun theExtractedChainFeedsTheCloakingAnalyzer() {
        // End to end: the analyzer must conclude this first-party host leaves its site to a vendor.
        val observation = CnameChainExtractor.toObservation(
            cloakingAnswer(), "metrics.shop.example", observedAtMs = 1_000L
        )
        assertNotNull(observation)
        val analysis = CnameAnalyzer.analyze(observation!!)
        assertNotNull("cloaking must be detected from a real answer", analysis)
        assertTrue("first-party host resolving off-site is cloaking", analysis!!.leavesSite)
        // `vendor` is only filled from the known-vendor table. A made-up vendor must stay
        // unattributed rather than be guessed - asserting a name here would be fabricating intel.
        assertEquals("an unknown vendor must not be invented", null, analysis.vendor)
    }

    @Test
    fun aSameSiteAliasIsNotTreatedAsCloaking() {
        val out = ByteArrayOutputStream()
        out.write(header(1, 2))
        out.write(question("cdn.shop.example"))
        out.write(record(labels("cdn", "shop", "example"), 5, 60, labels("edge", "shop", "example")))
        out.write(record(labels("edge", "shop", "example"), 1, 60, byteArrayOf(1, 2, 3, 4)))
        val analysis = CnameAnalyzer.analyze(
            CnameChainExtractor.toObservation(out.toByteArray(), "cdn.shop.example", 1L)!!
        )
        assertTrue("an alias inside the same site is normal", analysis == null || !analysis.leavesSite)
    }

    @Test
    fun aKnownTrackerVendorIsAttributedByName() {
        val out = ByteArrayOutputStream()
        out.write(header(1, 2))
        out.write(question("metrics.shop.example"))
        out.write(record(labels("metrics", "shop", "example"), 5, 300, labels("x", "hotjar", "com")))
        out.write(record(labels("x", "hotjar", "com"), 1, 60, byteArrayOf(1, 2, 3, 4)))
        val analysis = CnameAnalyzer.analyze(
            CnameChainExtractor.toObservation(out.toByteArray(), "metrics.shop.example", 1L)!!
        )
        assertNotNull(analysis)
        assertTrue("hotjar.com is in the vendor table", analysis!!.leavesSite)
        assertEquals("Hotjar", analysis.vendor)
    }

    @Test
    fun anAnswerWithNoCnameReturnsNull() {
        val out = ByteArrayOutputStream()
        out.write(header(1, 1))
        out.write(question("plain.example"))
        out.write(record(labels("plain", "example"), 1, 60, byteArrayOf(1, 2, 3, 4)))
        assertNull("no CNAME means nothing to analyse, not 'clean'", CnameChainExtractor.extract(out.toByteArray(), "plain.example"))
    }

    @Test
    fun aCnameLoopIsRefusedRatherThanReported() {
        val out = ByteArrayOutputStream()
        out.write(header(1, 2))
        out.write(question("a.example"))
        out.write(record(labels("a", "example"), 5, 60, labels("b", "example")))
        out.write(record(labels("b", "example"), 5, 60, labels("a", "example")))
        assertNull("a loop must not produce a chain", CnameChainExtractor.extract(out.toByteArray(), "a.example"))
    }

    @Test
    fun aTruncatedAnswerDoesNotThrow() {
        val full = cloakingAnswer()
        for (cut in listOf(12, 20, 40, full.size - 1)) {
            // Must return null or a partial-but-valid chain; never an exception.
            runCatching { CnameChainExtractor.extract(full.copyOf(cut), "metrics.shop.example") }
                .onFailure { throw AssertionError("truncated answer at $cut threw", it) }
        }
    }

    @Test
    fun chainThatIsNotReachableFromTheQueriedNameIsIgnored() {
        val out = ByteArrayOutputStream()
        out.write(header(1, 1))
        out.write(question("queried.example"))
        // A CNAME for a different owner than what was asked.
        out.write(record(labels("other", "example"), 5, 60, labels("third", "party", "com")))
        assertNull(CnameChainExtractor.extract(out.toByteArray(), "queried.example"))
    }
}
