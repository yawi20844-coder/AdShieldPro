package com.adshield.pro.core

import com.adshield.pro.core.lists.FilterSourceValidator
import com.adshield.pro.core.lists.FilterSourceValidator.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-12 / EV-025 - validate a list URL before it becomes an unexplained sync failure. */
class FilterSourceValidatorTest {

    @Test
    fun httpsUrlIsAccepted() {
        val check = FilterSourceValidator.checkUrl("https://lists.example.com/ads.txt")
        assertTrue(check.accepted)
        assertEquals("https://lists.example.com/ads.txt", check.normalised)
        assertTrue(check.warnings.isEmpty())
    }

    @Test
    fun plaintextHttpIsRefusedByDefault() {
        val check = FilterSourceValidator.checkUrl("http://lists.example.com/ads.txt")
        assertFalse(check.accepted)
        assertTrue(check.reason.contains("https://"))
    }

    @Test
    fun plaintextHttpCanBeAcknowledged() {
        val check = FilterSourceValidator.checkUrl("http://lists.example.com/ads.txt", allowHttp = true)
        assertTrue(check.accepted)
        assertTrue(check.warnings.single().contains("Plaintext"))
        assertEquals("http://lists.example.com/ads.txt", check.normalised)
    }

    @Test
    fun missingSchemeIsRejected() {
        assertFalse(FilterSourceValidator.checkUrl("lists.example.com/ads.txt").accepted)
        assertFalse(FilterSourceValidator.checkUrl("ftp://example.com/list").accepted)
        assertFalse(FilterSourceValidator.checkUrl("   ").accepted)
    }

    @Test
    fun embeddedCredentialsAreRejected() {
        val check = FilterSourceValidator.checkUrl("https://user:pass@example.com/list")
        assertFalse(check.accepted)
        assertTrue(check.reason.contains("credentials"))
    }

    @Test
    fun bareIpAddressIsRejected() {
        assertFalse(FilterSourceValidator.checkUrl("https://93.184.216.34/list.txt").accepted)
        assertFalse(FilterSourceValidator.checkUrl("https://[2001:db8::1]/list.txt").accepted)
    }

    @Test
    fun localHostsAreRejected() {
        assertFalse(FilterSourceValidator.checkUrl("https://localhost/list").accepted)
        assertFalse(FilterSourceValidator.checkUrl("https://router.local/list").accepted)
    }

    @Test
    fun badPortIsRejected() {
        assertFalse(FilterSourceValidator.checkUrl("https://example.com:99999/list").accepted)
        assertFalse(FilterSourceValidator.checkUrl("https://example.com:abc/list").accepted)
    }

    @Test
    fun punycodeGetsAWarning() {
        val check = FilterSourceValidator.checkUrl("https://xn--bcher-kva.example/list.txt")
        assertTrue(check.accepted)
        assertTrue(check.warnings.any { it.contains("punycode") })
    }

    @Test
    fun hostsFormatIsDetected() {
        val sample = """
            0.0.0.0 ads.example.com
            127.0.0.1 tracker.example.com
            0.0.0.0 metrics.example.net
        """.trimIndent()
        val guess = FilterSourceValidator.detectFormat(sample)
        assertEquals(Format.HOSTS, guess.format)
        assertEquals("high", guess.confidence)
    }

    @Test
    fun domainAndAdblockFormatsAreDistinguished() {
        val domains = (1..20).joinToString("\n") { "ad$it.example.com" }
        assertEquals(Format.DOMAIN_LIST, FilterSourceValidator.detectFormat(domains).format)

        val adblock = (1..20).joinToString("\n") { "||tracker$it.example.com^" }
        assertEquals(Format.ADBLOCK, FilterSourceValidator.detectFormat(adblock).format)
    }

    @Test
    fun unknownOrEmptyPayloadIsReportedAsUnknown() {
        assertEquals(Format.UNKNOWN, FilterSourceValidator.detectFormat("").format)
        val html = "<html><body>Not found</body></html>"
        assertEquals(Format.UNKNOWN, FilterSourceValidator.detectFormat(html).format)
    }
}
