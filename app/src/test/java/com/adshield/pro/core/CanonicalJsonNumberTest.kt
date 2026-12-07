package com.adshield.pro.core

import com.adshield.pro.core.evidence.EvidenceReceipts
import com.adshield.pro.core.evidence.Finding
import com.adshield.pro.core.evidence.RecommendedAction
import com.adshield.pro.core.evidence.Severity
import com.adshield.pro.core.util.CanonicalJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the number writer behind every signed evidence payload.
 *
 * Three defects, all found by printing the output of values a real finding produces:
 *
 * 1. Rounding to four decimals turned 1e-9 into "0.0". A receipt could attest to a weight of
 *    exactly zero for evidence that was merely small.
 * 2. The same rounding made 0.86752 and 0.867549 byte-identical, so a chain could not
 *    distinguish two different confidences. A signature that cannot separate two distinct
 *    claims has no evidentiary value.
 * 3. Large values were emitted in exponent notation ("1.0E20"), which is not legal JSON
 *    in canonical form; a third-party verifier with a conforming parser would reject the
 *    document or read a different number.
 *
 * The writer now emits the shortest plain-decimal form that round-trips exactly.
 */
class CanonicalJsonNumberTest {

    @Test
    fun aSmallNonZeroValueNeverBecomesZero() {
        assertEquals("0.0000000010", CanonicalJson.num(1e-9))
        assertFalse("a non-zero weight must never serialise as zero", CanonicalJson.num(1e-9).equals("0.0"))
    }

    @Test
    fun distinctValuesProduceDistinctSignedBytes() {
        assertFalse(
            "two different confidences must not share a payload",
            CanonicalJson.num(0.86752) == CanonicalJson.num(0.867549)
        )
        assertFalse(CanonicalJson.num(0.1) == CanonicalJson.num(0.1000001))
    }

    @Test
    fun valuesRoundTripExactly() {
        for (v in listOf(0.0, 0.5, 0.8675, 1.0, 1e-9, 0.1 + 0.2, 12345.6789)) {
            assertEquals("round-trip must be bit-exact for $v", v, CanonicalJson.num(v).toDouble(), 0.0)
        }
    }

    @Test
    fun outputIsAlwaysValidJsonNumberSyntax() {
        val samples = listOf(0.0, -0.0, 1e-9, 1e20, -1e20, 1.5, 1e300, Double.MIN_VALUE, 123456789.0)
        for (v in samples) {
            val text = CanonicalJson.num(v)
            assertFalse("no exponent notation for $v (got $text)", text.contains('E') || text.contains('e'))
            assertTrue("must contain a decimal point for $v (got $text)", text.contains('.'))
            assertTrue("must be parseable for $v (got $text)", text.toDoubleOrNull() != null)
        }
    }

    @Test
    fun nonFiniteValuesAreNullNotAFakeNumber() {
        // JSON cannot express these. Substituting a finite value would misreport the evidence.
        assertEquals("null", CanonicalJson.num(Double.NaN))
        assertEquals("null", CanonicalJson.num(Double.POSITIVE_INFINITY))
        assertEquals("null", CanonicalJson.num(Double.NEGATIVE_INFINITY))
    }

    @Test
    fun negativeZeroIsNormalised() {
        assertEquals("0.0", CanonicalJson.num(-0.0))
    }

    @Test
    fun aReceiptDistinguishesTwoDifferentConfidences() {
        fun finding(sev: Severity) = Finding(
            id = "f", engineId = "SENTINEL", title = "t", subject = "a.example",
            severity = sev, evidence = emptyList(),
            recommendedAction = RecommendedAction.OBSERVE, detectedAtMs = 1000L
        )
        // Same everything except the derived confidence, which comes from the severity band.
        val low = EvidenceReceipts.append(emptyList(), finding(Severity.HIGH))
        val critical = EvidenceReceipts.append(emptyList(), finding(Severity.CRITICAL))
        assertFalse(
            "the payload must reflect the finding it attests to",
            low.payload == critical.payload
        )
    }

    @Test
    fun quotedStringsEscapeCorrectly() {
        assertEquals("\"a\\\"b\"", CanonicalJson.quote("a\"b"))
        assertEquals("\"a\\\\b\"", CanonicalJson.quote("a\\b"))
        assertEquals("\"a\\nb\"", CanonicalJson.quote("a\nb"))
        assertEquals("\"\\u0001\"", CanonicalJson.quote("\u0001"))
        // A control character must never appear raw in a signed document.
        assertFalse(CanonicalJson.quote("\u0007").contains('\u0007'))
    }
}
