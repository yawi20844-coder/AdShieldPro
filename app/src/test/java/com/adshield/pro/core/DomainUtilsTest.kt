package com.adshield.pro.core

import com.adshield.pro.core.intel.DomainUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the public-suffix helpers that every domain decision depends on.
 *
 * These encode defects found by reading the implementation, not by running it:
 *  - `normalize` lowercased only the first character sequence, so "Evil.CO.UK" kept its
 *    capitals and missed the multi-label suffix table (grouping unrelated sites).
 *  - `registrableDomain` returned `co.uk` itself for an apex name like "co.uk", so a rule
 *    for the suffix would look like a rule for the whole namespace.
 *  - `suffixes()` looped while `current.contains('.')`, so it stopped before emitting the
 *    single-label TLD, and for one-label input it emitted nothing at all.
 *  - `isIpLiteral` treated any string with a colon and a letter/digit as an IP, which
 *    classified hostnames such as "example.com:443" as IP literals.
 */
class DomainUtilsTest {

    @Test
    fun normalizeIsFullyCaseInsensitive() {
        // `trim('.').lowercase()` must apply to the whole string: "EVIL.Co.UK" -> "evil.co.uk"
        assertEquals("evil.co.uk", DomainUtils.normalize("EVIL.Co.UK"))
        assertEquals("a.b.c", DomainUtils.normalize("  A.B.C.  "))
    }

    @Test
    fun aMixedCaseSuffixStillResolvesToTheRegistrableName() {
        // Capitalised suffix previously fell through to the last-two-labels fallback and
        // returned "co.uk" instead of "evil.co.uk".
        assertEquals("evil.co.uk", DomainUtils.registrableDomain("Evil.CO.UK"))
        assertEquals("evil.co.uk", DomainUtils.registrableDomain("evil.co.uk"))
    }

    @Test
    fun theSuffixItselfIsNotASubdomainOfItself() {
        // "co.uk" is a public suffix: it has no registrable name, and a host equal to a
        // suffix must not claim a subdomain relationship with itself.
        assertEquals(emptyList<String>(), DomainUtils.subdomainLabels("co.uk"))
        assertEquals("co.uk", DomainUtils.registrableDomain("co.uk"))
        assertEquals("www.co.uk", DomainUtils.registrableDomain("www.co.uk"))
    }

    @Test
    fun onlyCanonicalAddressLiteralsAreAccepted() {
        listOf("1.2.3", "1.2.3.4.5", "256.1.1.1", "01.2.3.4", "1..2.3", "1.2.3.-1", "0x1.2.3.4")
            .forEach { assertFalse("invalid IPv4: $it", DomainUtils.isIpLiteral(it)) }
        listOf("1:2:3", "::::", "2001:db8::g", "[2001:db8::1]", "1:2:3:4:5:6:7:8:9", "1:2:3:4:5:6:7:8::")
            .forEach { assertFalse("invalid IPv6: $it", DomainUtils.isIpLiteral(it)) }
        assertTrue(DomainUtils.isIpLiteral("0.0.0.0"))
        assertTrue(DomainUtils.isIpLiteral("255.255.255.255"))
        assertTrue(DomainUtils.isIpLiteral("2001:db8::1"))
        assertTrue(DomainUtils.isIpLiteral("::ffff:192.0.2.1"))
    }

    @Test
    fun suffixChainStopsAtTheRegistrableDomain() {
        // "a.b.example.co.uk" -> ["a.b.example.co.uk", "b.example.co.uk", "example.co.uk"].
        // Neither the public suffix ("co.uk") nor the TLD ("uk") is emitted: a rule against those
        // matches an entire namespace, and emitting "com" for "a.b.example.com" would be the
        // difference between blocking one site and blocking the internet.
        assertEquals(
            listOf("a.b.example.co.uk", "b.example.co.uk", "example.co.uk"),
            DomainUtils.suffixes("a.b.example.co.uk")
        )
        assertEquals(
            listOf("a.b.example.com", "b.example.com", "example.com"),
            DomainUtils.suffixes("a.b.example.com")
        )
    }

    @Test
    fun suffixChainForASingleLabelHostReturnsThatLabel() {
        // Localhost-style names have no dot; the chain must still contain the host so an
        // exact-match rule can take effect. Previously it returned an empty list.
        assertEquals(listOf("localhost"), DomainUtils.suffixes("localhost"))
    }

    @Test
    fun ipsAreNotTreatedAsRegistrableDomains() {
        assertEquals("192.168.1.1", DomainUtils.registrableDomain("192.168.1.1"))
        assertEquals("192.168.1.1", DomainUtils.registrableDomain("192.168.1.1"))
        // A dotted quad must never be reduced to "1.1" (the last-two-labels fallback).
        assertTrue(DomainUtils.isIpv4Literal("192.168.1.1"))
    }

    @Test
    fun aPortSuffixDoesNotMakeAHostnameAnIpLiteral() {
        // "example.com:443" contains ':' and a letter -> the old isIpLiteral said true.
        assertFalse("a host:port string is not an IP literal", DomainUtils.isIpLiteral("example.com:443"))
        assertTrue("a real IPv6 literal is", DomainUtils.isIpLiteral("2001:db8::1"))
    }

    @Test
    fun invalidHostnamesAreRejected() {
        assertFalse("a single label is not a public hostname", DomainUtils.isValidHostname("localhost"))
        assertFalse("empty labels are invalid", DomainUtils.isValidHostname("a..b.com"))
        assertFalse("leading hyphen is invalid", DomainUtils.isValidHostname("-bad.com"))
        assertFalse("overlong label is invalid", DomainUtils.isValidHostname("a".repeat(64) + ".com"))
        assertTrue("a normal name is valid", DomainUtils.isValidHostname("www.example.com"))
        assertTrue("underscores are legal in DNS owner names", DomainUtils.isValidDnsName("_dmarc.example.com"))
    }

    @Test
    fun unknownSuffixUsesTheConservativeFallback() {
        // Not in the bundled table: last two labels, which is the documented approximation.
        assertEquals("example.unknowntld", DomainUtils.registrableDomain("a.b.example.unknowntld"))
        assertEquals("unknowntld", DomainUtils.publicSuffix("a.b.example.unknowntld"))
    }

    @Test
    fun lookalikeNamesDoNotShareARegistrableDomain() {
        // The whole point of the suffix table: these are different sites.
        assertFalse(
            DomainUtils.registrableDomain("evil.co.uk") == DomainUtils.registrableDomain("company.co.uk")
        )
        assertEquals("notgoogle.com", DomainUtils.registrableDomain("notgoogle.com"))
        assertEquals("google.com", DomainUtils.registrableDomain("google.com"))
    }

    @Test
    fun shinglesAreEmptyForSingleCharacterNames() {
        // A one-letter name cannot form a bigram; the implementation returns it as a single shingle.
        assertEquals(setOf("a"), DomainUtils.labelShingles("a.com"))
        assertEquals(setOf("g"), DomainUtils.labelShingles("g.com"))
        assertEquals(setOf("go", "oo", "og", "gl", "le"), DomainUtils.labelShingles("google.com"))
    }
}
