package com.adshield.pro.core

import com.adshield.pro.core.intel.UrlInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for structural URL analysis.
 *
 * Three defects these pin, all measured against the old behaviour:
 *
 * 1. "javascript:alert(1)" and "data:text/html,..." were reported as MALFORMED URLs. The
 *    pseudo-host never validates, so the early malformed return fired before the script/data
 *    check at the bottom of the function - which was therefore unreachable. The finding was
 *    downgraded from "supports, 0.6" to "neutral, 0.2" and the summary hid what the value
 *    actually does.
 *
 * 2. "groups.com" and "myups.com" were reported as lookalikes of UPS, because the rule accepted
 *    `regName.contains(brand)` with a length cap. A substring is not a whole token.
 *
 * 3. The off-site redirect test was inverted: it asked whether the redirect VALUE contains the
 *    current host, rather than whether the redirect TARGET is a different site.
 */
class UrlInspectorTest {

    private fun summaries(url: String) =
        UrlInspector.structuralEvidence(UrlInspector.parse(url), 0L).map { it.summary }

    // ------------------------------------------------------------- parsing

    @Test
    fun userInfoTrickKeepsTheRealHost() {
        val p = UrlInspector.parse("https://paypal.com@evil.tk/login")
        assertEquals("evil.tk", p.host)
        assertEquals("paypal.com", p.userInfo)
        assertFalse("the URL is well formed, just hostile", p.malformed)
    }

    @Test
    fun bracketedIpv6AndPortsParse() {
        val p = UrlInspector.parse("http://[2001:db8::1]:8080/x")
        assertEquals("2001:db8::1", p.host)
        assertEquals(8080, p.port)
        assertTrue("IPv6 literal host", p.hostIsIp)
    }

    @Test
    fun schemeAndQueryAreSplitCorrectly() {
        val p = UrlInspector.parse("HTTPS://Example.COM/Path?a=1&b=2#frag")
        assertTrue(p.isHttps)
        assertEquals("example.com", p.host)
        assertEquals("/Path", p.path)
        assertEquals(listOf("a" to "1", "b" to "2"), p.queryParams)
        assertEquals("frag", p.fragment)
    }

    @Test
    fun aBareHostWithoutSchemeIsTreatedAsHttp() {
        val p = UrlInspector.parse("example.com/login")
        assertEquals("example.com", p.host)
        assertEquals("/login", p.path)
        assertFalse(p.isHttps)
    }

    // ------------------------------------------------------------- 1. script schemes

    @Test
    fun javascriptSchemeIsReportedAsAScriptSchemeNotAsMalformed() {
        val s = summaries("javascript:alert(document.cookie)")
        assertTrue("must be named as a script scheme, was $s", s.contains("Script/data scheme"))
        assertFalse("it is not a malformed URL, it is executable content", s.contains("Malformed URL"))
    }

    @Test
    fun dataSchemeIsReportedAsAScriptScheme() {
        val s = summaries("data:text/html,<script>fetch('//evil')</script>")
        assertTrue("data: URI must be named, was $s", s.contains("Script/data scheme"))
    }

    @Test
    fun aScriptSchemeCarriesSupportingWeightNotNeutral() {
        val ev = UrlInspector.structuralEvidence(UrlInspector.parse("javascript:alert(1)"), 0L)
        assertEquals(1, ev.size)
        assertTrue("weight must reflect the real hazard, was ${ev.first().weight}", ev.first().weight >= 0.6)
        assertTrue(ev.first().detail.contains("javascript:"))
    }

    // ------------------------------------------------------------- 2. substring lookalikes

    @Test
    fun ordinaryWordsContainingABrandAreNotFlagged() {
        // "groups" and "myups" contain "ups". They are unrelated registrations.
        assertFalse("groups.com must not look like UPS", summaries("https://groups.com/").contains("Lookalike registrable name"))
        assertFalse("myups.com must not look like UPS", summaries("https://myups.com/").contains("Lookalike registrable name"))
        assertFalse("pineapple must not look like apple", summaries("https://pineapple.example.com/").contains("Lookalike registrable name"))
    }

    @Test
    fun aWholeSeparatedBrandTokenIsStillFlagged() {
        assertTrue(
            "paypal-secure uses the brand as a token",
            summaries("https://paypal-secure.com/login").contains("Lookalike registrable name")
        )
        assertTrue(
            "secure-paypal uses the brand as a token",
            summaries("https://secure-paypal.com/login").contains("Lookalike registrable name")
        )
    }

    @Test
    fun theBrandsOwnDomainIsNeverALookalikeOfItself() {
        assertFalse(summaries("https://apple.com/").contains("Lookalike registrable name"))
        assertFalse(summaries("https://paypal.com/").contains("Lookalike registrable name"))
    }

    // ------------------------------------------------------------- 3. redirect direction

    @Test
    fun anOffSiteRedirectParameterIsReported() {
        assertTrue(
            "evil.tk is a different site",
            summaries("https://example.com/?url=https://evil.tk/steal").contains("Off-site redirect parameter")
        )
        assertTrue(
            "the 'next' parameter is a redirect too",
            summaries("https://example.com/go?next=https://evil.tk").contains("Off-site redirect parameter")
        )
    }

    @Test
    fun aLookalikeHostContainingTheCurrentHostIsStillOffSite() {
        // The old test asked whether the redirect VALUE contains the current host. Here the value
        // does - "example.com.evil.tk" contains "example.com" - so the finding was suppressed,
        // even though example.com.evil.tk is a completely different, attacker-controlled site.
        assertTrue(
            summaries("https://example.com/?url=https://example.com.evil.tk/steal")
                .contains("Off-site redirect parameter")
        )
    }

    @Test
    fun aSameSiteRedirectToItselfIsNotReported() {
        // Sanity check on the other side: a redirect that stays inside the same site is not a
        // trust-laundering signal.
        assertFalse(
            summaries("https://evil.tk/?url=https://evil.tk/x")
                .contains("Off-site redirect parameter")
        )
    }

    @Test
    fun aSameSiteRedirectIsNotReported() {
        assertFalse(
            "app.example.com is the same site",
            summaries("https://example.com/a?next=https://app.example.com/home")
                .contains("Off-site redirect parameter")
        )
    }

    @Test
    fun aRelativeRedirectIsNotReported() {
        assertFalse(
            summaries("https://example.com/a?next=/dashboard")
                .contains("Off-site redirect parameter")
        )
    }

    // ------------------------------------------------------------- other signals still work

    @Test
    fun executableDownloadAndDoubleExtensionAreReported() {
        assertTrue(summaries("https://example.com/setup.apk").contains("Executable download in URL"))
        assertTrue(summaries("https://example.com/invoice.pdf.exe").contains("Double extension trick"))
    }

    @Test
    fun plaintextHttpAndNonStandardPortsAreReported() {
        assertTrue(summaries("http://example.com/").contains("Plaintext HTTP"))
        assertTrue(summaries("https://example.com:8443/").contains("Non-standard port"))
    }

    @Test
    fun urlExtractionFindsRealUrlsAndStaysBounded() {
        val found = UrlInspector.extractUrls("see https://a.example/x and www.b.example/y, not this")
        assertTrue(found.contains("https://a.example/x"))
        assertTrue(found.any { it.startsWith("www.b.example") })
        assertTrue(UrlInspector.extractUrls("no links here").isEmpty())
    }
}
