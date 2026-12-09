package com.adshield.pro.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The auditor is a security control, so its own rules need proving. A rule that stops firing is only
 * an improvement if it still catches the thing it exists to catch.
 */
class CodeAuditorDowngradeRuleTest {

    @Test
    fun exceptionImportsAreNotMistakenForLiveNetworkClients() {
        assertFalse(
            com.adshield.pro.core.audit.CodeAuditor.importsLiveNetwork(
                "import java.net.SocketTimeoutException\nimport java.net.UnknownHostException"
            )
        )
        assertTrue(com.adshield.pro.core.audit.CodeAuditor.importsLiveNetwork("import java.net.Socket"))
        assertTrue(com.adshield.pro.core.audit.CodeAuditor.importsLiveNetwork("import okhttp3.OkHttpClient"))
    }

    @Test
    fun theDispatchThatPreventsDowngradesIsNotFlagged() {
        // The shape the resolver actually uses: one `when` over the configured protocol.
        val safe = """
            private fun query(c: Config, w: ByteArray) = when (c.protocol) {
                DnsProtocol.DOH -> queryDoh(w, c.url)
                DnsProtocol.DOT -> queryDot(w, c)
                DnsProtocol.UDP_TCP -> queryUdpOrTcp(w)
            }
        """.trimIndent()
        org.junit.Assert.assertFalse(
            "a protocol dispatch must not be reported as a downgrade",
            com.adshield.pro.core.audit.CodeAuditor.hasDohOrDotBranchReachingPlaintext(safe)
        )
    }

    @Test
    fun aRealDohToPlaintextFallbackIsStillCaught() {
        val arrow = """
            when (config.protocol) {
                DnsProtocol.DOH -> {
                    val r = runCatching { queryDoh(w, url) }.getOrNull()
                    if (r == null) queryUdpOrTcp(w) else r
                }
            }
        """.trimIndent()
        org.junit.Assert.assertTrue(
            "DoH falling back to plaintext is the exact bug the rule exists for",
            com.adshield.pro.core.audit.CodeAuditor.hasDohOrDotBranchReachingPlaintext(arrow)
        )
    }

    @Test
    fun anIfBasedDotDowngradeIsCaught() {
        val ifStyle = """
            if (config.protocol == DnsProtocol.DOT) {
                val r = queryDot(w, config)
                return r ?: querySingleUdpServer(w, ip)
            }
        """.trimIndent()
        org.junit.Assert.assertTrue(
            "DoT reaching the UDP path must be caught",
            com.adshield.pro.core.audit.CodeAuditor.hasDohOrDotBranchReachingPlaintext(ifStyle)
        )
    }

    @Test
    fun aSystemDnsHelperFallbackInsideTheEncryptedBranchIsCaught() {
        val indirect = """
            when (config.protocol) {
                DnsProtocol.DOH, DnsProtocol.DOH3, DnsProtocol.DOT -> {
                    val encrypted = tryEncryptedProtocol(config, wireQuery)
                    encrypted ?: systemDnsFallback(wireQuery)
                }
                DnsProtocol.UDP_TCP -> queryUdpOrTcp(wireQuery)
            }
        """.trimIndent()
        org.junit.Assert.assertTrue(
            "a helper that reads system DNS is still a plaintext downgrade",
            com.adshield.pro.core.audit.CodeAuditor.hasDohOrDotBranchReachingPlaintext(indirect)
        )
    }

    @Test
    fun thePlaintextBranchAloneIsFine() {
        val onlyUdp = "DnsProtocol.UDP_TCP -> queryUdpOrTcp(w)"
        org.junit.Assert.assertFalse(
            com.adshield.pro.core.audit.CodeAuditor.hasDohOrDotBranchReachingPlaintext(onlyUdp)
        )
    }
}
