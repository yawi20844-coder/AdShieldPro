package com.adshield.pro.core

import com.adshield.pro.core.apk.BinaryXmlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the binary AndroidManifest parser, which reads attacker-supplied bytes
 * from any APK the user asks the platform to inspect.
 *
 * Defect pinned: `readUtf8String` and `readUtf16String` read `buf[pos]` BEFORE validating that
 * `pos` was in range, and only checked `pos + len` afterwards. A string-pool offset pointing at
 * the final byte, with a long-form (0x80) length prefix that requires a second byte, produced an
 * ArrayIndexOutOfBoundsException. That was swallowed by parse()'s blanket catch, so the caller
 * received "parser aborted on malformed input" instead of a diagnosis. A blanket catch is not a
 * memory-safety strategy: bounds checks now make the read impossible rather than invisible.
 *
 * These tests assert that hostile input yields a STRUCTURED failure - never an aborted parse.
 */
class BinaryXmlParserTest {

    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
    private fun le32(v: Int) = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte()
    )

    /** AXML header plus a string pool whose single offset points at the final byte. */
    private fun truncatedStringPool(totalSize: Int): ByteArray {
        val b = ByteArray(totalSize)
        System.arraycopy(le16(0x0003), 0, b, 0, 2)          // RES_XML_TYPE
        System.arraycopy(le16(8), 0, b, 2, 2)
        System.arraycopy(le32(totalSize), 0, b, 4, 4)
        val p = 8
        System.arraycopy(le16(0x0001), 0, b, p, 2)          // RES_STRING_POOL_TYPE
        System.arraycopy(le16(28), 0, b, p + 2, 2)
        System.arraycopy(le32(totalSize - p), 0, b, p + 4, 4)
        System.arraycopy(le32(1), 0, b, p + 8, 4)           // stringCount
        System.arraycopy(le32(0x100), 0, b, p + 16, 4)      // UTF-8
        System.arraycopy(le32(32), 0, b, p + 20, 4)         // stringsStart
        System.arraycopy(le32(totalSize - p - 33), 0, b, p + 28, 4) // offset -> last byte
        b[totalSize - 1] = 0x80.toByte()                    // long-form length, needs 2nd byte
        return b
    }

    @Test
    fun aStringOffsetAtTheEndOfTheBufferDoesNotAbortTheParser() {
        for (size in listOf(41, 44, 60, 100)) {
            val result = BinaryXmlParser.parse(truncatedStringPool(size))
            val reason = (result as? BinaryXmlParser.ParseResult.Failure)?.reason ?: ""
            assertFalse(
                "a boundary offset must be a structured failure, not an aborted parse (size=$size): $reason",
                reason.contains("aborted on malformed input")
            )
        }
    }

    @Test
    fun randomBytesNeverProduceAnAbortedParse() {
        val rnd = java.util.Random(7)
        repeat(2000) {
            val b = ByteArray(rnd.nextInt(200)) { rnd.nextInt(256).toByte() }
            val result = BinaryXmlParser.parse(b)
            if (result is BinaryXmlParser.ParseResult.Failure) {
                assertFalse(
                    "fuzzed input must be rejected with a reason: ${result.reason}",
                    result.reason.contains("aborted on malformed input")
                )
            }
        }
    }

    @Test
    fun anEmptyOrTinyInputIsRejectedWithAReason() {
        for (b in listOf(ByteArray(0), ByteArray(1), ByteArray(7))) {
            val r = BinaryXmlParser.parse(b)
            assertTrue("tiny input must fail", r is BinaryXmlParser.ParseResult.Failure)
            assertTrue(
                "the reason must be specific",
                (r as BinaryXmlParser.ParseResult.Failure).reason.contains("Too small")
            )
        }
    }

    @Test
    fun aNonAxmlFileIsRejected() {
        val b = ByteArray(64)
        System.arraycopy(le16(0x1234), 0, b, 0, 2)
        val r = BinaryXmlParser.parse(b)
        assertTrue(r is BinaryXmlParser.ParseResult.Failure)
        assertTrue(
            "must say it is not binary XML",
            (r as BinaryXmlParser.ParseResult.Failure).reason.contains("Not Android binary XML")
        )
    }

    @Test
    fun aDeclaredSizeLargerThanTheBytesIsReportedAsTruncated() {
        val b = ByteArray(32)
        System.arraycopy(le16(0x0003), 0, b, 0, 2)
        System.arraycopy(le16(8), 0, b, 2, 2)
        System.arraycopy(le32(9999), 0, b, 4, 4)  // declared larger than reality
        val r = BinaryXmlParser.parse(b)
        assertTrue(r is BinaryXmlParser.ParseResult.Failure)
        assertTrue(
            "must name truncation, not a generic error",
            (r as BinaryXmlParser.ParseResult.Failure).reason.contains("truncated", ignoreCase = true)
        )
    }

    @Test
    fun aValidButEmptyDocumentFailsWithoutCrashing() {
        val b = ByteArray(16)
        System.arraycopy(le16(0x0003), 0, b, 0, 2)
        System.arraycopy(le16(8), 0, b, 2, 2)
        System.arraycopy(le32(16), 0, b, 4, 4)
        val r = BinaryXmlParser.parse(b)
        // No manifest tag: a specific failure, never an exception.
        assertTrue(r is BinaryXmlParser.ParseResult.Failure)
        assertEquals(
            false,
            (r as BinaryXmlParser.ParseResult.Failure).reason.contains("aborted on malformed input")
        )
    }
}
