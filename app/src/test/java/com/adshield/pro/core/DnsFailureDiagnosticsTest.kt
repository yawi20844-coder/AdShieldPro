package com.adshield.pro.core

import com.adshield.pro.core.dns.DnsFailureDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class DnsFailureDiagnosticsTest {
    @Test
    fun classifiesCommonConnectivityAndTlsFailures() {
        assertEquals(DnsFailureDiagnostics.Category.TIMEOUT,
            DnsFailureDiagnostics.categorize(SocketTimeoutException("secret host")))
        assertEquals(DnsFailureDiagnostics.Category.DNS,
            DnsFailureDiagnostics.categorize(UnknownHostException("secret host")))
        assertEquals(DnsFailureDiagnostics.Category.TLS,
            DnsFailureDiagnostics.categorize(SSLHandshakeException("certificate secret")))
        assertEquals(DnsFailureDiagnostics.Category.NETWORK,
            DnsFailureDiagnostics.categorize(IOException("secret host")))
    }

    @Test
    fun failureSummaryNeverLeaksRawMessagesAndGivesActionableAdvice() {
        val summary = DnsFailureDiagnostics.failure("DoH", listOf(
            DnsFailureDiagnostics.Attempt("DoH", SocketTimeoutException("private.example")),
            DnsFailureDiagnostics.Attempt("DoT", SSLHandshakeException("private certificate"))
        ))
        assertTrue(summary.contains("DoH=timeout"))
        assertTrue(summary.contains("DoT=TLS/certificate error"))
        assertTrue(summary.contains("Check the device date/time"))
        assertFalse(summary.contains("private.example"))
        assertFalse(summary.contains("private certificate"))
    }

    @Test
    fun emptyFailuresAndSuccessHaveStableDiagnostics() {
        assertTrue(DnsFailureDiagnostics.failure("DoT", emptyList()).contains("no upstream answered"))
        assertEquals("Last DNS query: DoH (Cloudflare) (12 ms)",
            DnsFailureDiagnostics.success("DoH (Cloudflare)", 12))
    }
}
