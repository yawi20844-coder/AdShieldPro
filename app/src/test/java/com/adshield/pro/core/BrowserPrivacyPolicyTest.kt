package com.adshield.pro.core

import com.adshield.pro.core.browser.BrowserSessionLedger
import com.adshield.pro.core.browser.DownloadGuard
import com.adshield.pro.core.browser.HomographDetector
import com.adshield.pro.core.browser.PopupPolicy
import com.adshield.pro.core.browser.UrlSchemePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R6-01 … R6-05 - the private browser's own decisions, all made before WebView sees an address. */
class BrowserPrivacyPolicyTest {

    @Test
    fun punycodeLookalikeOfATrustedSiteIsCalledOut() {
        val verdict = HomographDetector.inspect("xn--80ak6aa92e.com", setOf("apple.com"))
        assertEquals(HomographDetector.Risk.CONFUSABLE, verdict.risk)
        assertTrue(verdict.isConcerning)
        assertTrue(verdict.reason.contains("apple.com"))
        assertTrue(verdict.displayHost.any { it.code > 0x7F })
    }

    @Test
    fun mixedAlphabetsInsideOneLabelAreFlagged() {
        // Latin "g" and "gle" with Cyrillic "о" characters.
        val verdict = HomographDetector.inspect("g\u043E\u043Egle.com")
        assertEquals(HomographDetector.Risk.MIXED_SCRIPT, verdict.risk)
        assertTrue(verdict.reason.contains("mixes alphabets"))
    }

    @Test
    fun legitimateNonLatinDomainsAreNotFlagged() {
        assertEquals(HomographDetector.Risk.NONE, HomographDetector.inspect("xn--e1afmkfd.xn--p1ai").risk)
        assertEquals(HomographDetector.Risk.NONE, HomographDetector.inspect("xn--mnchen-3ya.de").risk)
        assertEquals(HomographDetector.Risk.NONE, HomographDetector.inspect("example.com").risk)
    }

    @Test
    fun punycodeDecodingHandlesBothEncodedShapes() {
        // Entirely in the extended part, no basic prefix.
        assertEquals("\u043F\u0440\u0438\u043C\u0435\u0440.com", HomographDetector.inspect("xn--e1afmkfd.com").displayHost)
        // Basic prefix before the delimiter.
        assertEquals("m\u00FCnchen.de", HomographDetector.inspect("xn--mnchen-3ya.de").displayHost)
    }

    @Test
    fun skeletonMapsConfusablesBackToLatin() {
        assertEquals("apple", HomographDetector.decodeLatinSkeleton("\u0430\u0440\u0440\u04CF\u0435"))
        assertEquals("google", HomographDetector.decodeLatinSkeleton("g\u043E\u043Egle"))
    }

    @Test
    fun httpsAndPlainHostNavigate() {
        val https = UrlSchemePolicy.decide("https://example.com/a?b=1")
        assertEquals(UrlSchemePolicy.Action.NAVIGATE, https.action)
        val bare = UrlSchemePolicy.decide("example.com")
        assertEquals(UrlSchemePolicy.Action.UPGRADE_TO_HTTPS, bare.action)
        assertEquals("https://example.com", bare.url)
    }

    @Test
    fun plainHttpIsUpgradedNotLoaded() {
        val decision = UrlSchemePolicy.decide("http://example.com/x")
        assertEquals(UrlSchemePolicy.Action.UPGRADE_TO_HTTPS, decision.action)
        assertEquals("https://example.com/x", decision.url)
        assertTrue(decision.reason.contains("HTTPS"))
    }

    @Test
    fun dangerousAndExternalSchemesAreBlocked() {
        assertEquals(UrlSchemePolicy.Action.BLOCK, UrlSchemePolicy.decide("javascript:alert(1)").action)
        assertEquals(UrlSchemePolicy.Action.BLOCK, UrlSchemePolicy.decide("data:text/html,<h1>x</h1>").action)
        assertEquals(UrlSchemePolicy.Action.BLOCK, UrlSchemePolicy.decide("intent://scan/#Intent;end").action)
        assertEquals(UrlSchemePolicy.Action.BLOCK, UrlSchemePolicy.decide("mailto:a@b.c").action)
        assertEquals(UrlSchemePolicy.Action.BLOCK, UrlSchemePolicy.decide("   ").action)
    }

    @Test
    fun hostOfStripsPortAndPath() {
        assertEquals("example.com", UrlSchemePolicy.hostOf("https://example.com:8443/x?y=1"))
    }

    @Test
    fun popupNeedsAGestureOrIsADialog() {
        val blocked = PopupPolicy.decide(isUserGesture = false, isDialog = false, sourceHost = "news.example")
        assertTrue(blocked.blocked)
        assertTrue(blocked.reason.contains("without you tapping"))

        assertEquals(PopupPolicy.Action.ALLOW,
            PopupPolicy.decide(isUserGesture = true, isDialog = false, sourceHost = "news.example").action)
        assertEquals(PopupPolicy.Action.ALLOW,
            PopupPolicy.decide(isUserGesture = false, isDialog = true, sourceHost = "news.example").action)
    }

    @Test
    fun allowlistedSiteAndDisabledSettingAreRespected() {
        assertEquals(PopupPolicy.Action.ALLOW,
            PopupPolicy.decide(false, false, "bank.example", allowlistedSites = setOf("bank.example")).action)
        assertEquals(PopupPolicy.Action.ALLOW,
            PopupPolicy.decide(false, false, "news.example", popupBlockingEnabled = false).action)
    }

    @Test
    fun installersAreRefusedAndArchivesAreFlagged() {
        assertEquals(DownloadGuard.Action.BLOCK, DownloadGuard.decide("setup.apk", "application/octet-stream").action)
        assertEquals(DownloadGuard.Action.BLOCK,
            DownloadGuard.decide("file.bin", "application/vnd.android.package-archive").action)
        assertEquals(DownloadGuard.Action.BLOCK, DownloadGuard.decide("run.exe", "").action)
        assertEquals(DownloadGuard.Action.WARN, DownloadGuard.decide("photos.zip", "application/zip").action)
        assertEquals(DownloadGuard.Action.ALLOW, DownloadGuard.decide("report.pdf", "application/pdf").action)
    }

    @Test
    fun extensionParsingIgnoresQueriesAndTraversal() {
        assertEquals("pdf", DownloadGuard.extensionOf("https://x.example/dir/file.pdf?token=1"))
        assertEquals("", DownloadGuard.extensionOf("https://x.example/dir/file"))
        assertEquals("", DownloadGuard.extensionOf("https://x.example/dir/archive."))
    }

    @Test
    fun sessionLedgerCountsPerHost() {
        val ledger = BrowserSessionLedger(capacity = 3)
        ledger.recordBlocked("ads.example")
        ledger.recordBlocked("ads.example")
        ledger.recordPopup("ads.example")
        ledger.recordStripped("tracker.example")
        ledger.recordBlocked("third.example")

        assertEquals(3, ledger.trackedHosts())
        val totals = ledger.totals()
        assertEquals(3, totals.blocked)
        assertEquals(1, totals.popups)
        assertEquals(1, totals.trackersStripped)
        assertEquals("ads.example", ledger.topSites(1).first().host)
        assertNotNull(ledger.statsFor("ads.example"))
    }

    @Test
    fun sessionLedgerEvictsTheOldestHost() {
        val ledger = BrowserSessionLedger(capacity = 2)
        ledger.recordBlocked("first.example")
        ledger.recordBlocked("second.example")
        ledger.recordBlocked("third.example")

        assertEquals(2, ledger.trackedHosts())
        assertNull(ledger.statsFor("first.example"))
        assertNotNull(ledger.statsFor("third.example"))

        ledger.clear()
        assertEquals(0, ledger.trackedHosts())
        assertTrue(ledger.topSites().isEmpty())
    }
}
