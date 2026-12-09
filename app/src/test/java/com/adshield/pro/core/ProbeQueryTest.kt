package com.adshield.pro.core

import com.adshield.pro.core.dns.ProbeQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R5-01 - a well-formed, privacy-neutral probe packet. */
class ProbeQueryTest {

    @Test
    fun headerIsAStandardRecursiveQuery() {
        val packet = ProbeQuery.build("example.com", 0x1234)!!
        assertEquals(12 + 13 + 4, packet.size)
        assertEquals(0x12, packet[0].toInt() and 0xFF)
        assertEquals(0x34, packet[1].toInt() and 0xFF)
        assertEquals(0x01, packet[2].toInt() and 0xFF) // RD set
        assertEquals(1, packet[5].toInt() and 0xFF)    // QDCOUNT = 1
        assertEquals(0, packet[6].toInt() and 0xFF)    // ANCOUNT = 0
    }

    @Test
    fun qnameIsLabelledWithALengthPrefixedRoot() {
        val packet = ProbeQuery.build("a.bc", 1)!!
        var cursor = 12
        assertEquals(1, packet[cursor].toInt())
        assertEquals('a'.code, packet[cursor + 1].toInt())
        cursor += 2
        assertEquals(2, packet[cursor].toInt())
        assertEquals('b'.code, packet[cursor + 1].toInt())
        assertEquals('c'.code, packet[cursor + 2].toInt())
        cursor += 3
        assertEquals(0, packet[cursor].toInt())
        assertEquals(ProbeQuery.TYPE_A, ((packet[cursor + 1].toInt() and 0xFF) shl 8) or (packet[cursor + 2].toInt() and 0xFF))
    }

    @Test
    fun trailingDotAndCaseAreNormalised() {
        val a = ProbeQuery.build("DNS.Example.COM.", 7)!!
        val b = ProbeQuery.build("dns.example.com", 7)!!
        assertTrue(a.contentEquals(b))
    }

    @Test
    fun invalidNamesAreRefused() {
        assertNull(ProbeQuery.build("", 1))
        assertNull(ProbeQuery.build("bad host", 1))
        assertNull(ProbeQuery.build("bad_host", 1))
        assertNull(ProbeQuery.build("a..b", 1))
        assertNull(ProbeQuery.build("x".repeat(64) + ".com", 1))
    }

    @Test
    fun probeNamePrefersTheProvidersOwnHost() {
        assertEquals("one.one.one.one", ProbeQuery.probeNameFor("one.one.one.one", "cloudflare-dns.com"))
        assertEquals("dns.quad9.net", ProbeQuery.probeNameFor("", "dns.quad9.net"))
        assertEquals("one.one.one.one", ProbeQuery.probeNameFor(" ", "  "))
    }

    @Test
    fun hostExtractionHandlesPortsAndPaths() {
        assertEquals("dns.google", ProbeQuery.hostOf("https://dns.google/dns-query"))
        assertEquals("example.com", ProbeQuery.hostOf("https://example.com:8443/x"))
        assertNotNull(ProbeQuery.build(ProbeQuery.hostOf("https://dns.google/dns-query"), 99))
    }
}
