package com.adshield.pro.engine.dns

import com.adshield.pro.core.dns.DnsResponseValidator
import com.adshield.pro.core.dns.DohBootstrap
import com.adshield.pro.core.dns.DohEndpoint
import com.adshield.pro.domain.model.DnsProtocol
import com.adshield.pro.domain.model.DnsProviderPreset
import com.adshield.pro.domain.model.DnsResolverConfig
import com.adshield.pro.domain.model.ResolverConfigValidator
import com.adshield.pro.update.UpdateSecurity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Pure-JVM regressions for DNS transport, resolver validation, and update integrity. */
class DnsProtocolHardeningTest {
    private val src = byteArrayOf(10, 0, 0, 2)
    private val dst = byteArrayOf(10, 215.toByte(), 173.toByte(), 2.toByte())

    @Test
    fun crossProviderDnsFallbackRequiresExplicitOptIn() {
        assertFalse(DnsResolverConfig().allowCrossProviderFallback)
        assertTrue(DnsResolverConfig(allowCrossProviderFallback = true).allowCrossProviderFallback)
    }

    @Test
    fun tcpHandshakeSegmentationAckAndFinWithData() {
        val state = TcpDnsConnectionState(tcp(1000L, 0L, IpPacketFraming.TCP_FLAG_SYN), 5000L, 0L)
        val synAck = state.onPacket(tcp(1000L, 0L, IpPacketFraming.TCP_FLAG_SYN), 0L).outbound.single()
        assertEquals(5000L, synAck.sequence)
        assertEquals(1001L, synAck.acknowledgment)
        assertTrue((synAck.flags and IpPacketFraming.TCP_FLAG_SYN) != 0)

        val handshake = state.onPacket(tcp(1001L, 5001L, IpPacketFraming.TCP_FLAG_ACK), 1L)
        assertTrue(state.established)
        assertTrue(handshake.outbound.isEmpty())

        val query = query(0x1234)
        val frame = frame(query.rawPayload)
        val withData = state.onPacket(
            tcp(1001L, 5001L, IpPacketFraming.TCP_FLAG_PSH or IpPacketFraming.TCP_FLAG_ACK, frame),
            2L
        )
        assertEquals(listOf(query.questionDomain), withData.queries.map { it.questionDomain })
        assertEquals(1001L + frame.size, withData.outbound.single().acknowledgment)

        assertTrue(state.enqueueResponse(ByteArray(1400) { 7 }))
        val segments = state.flush(3L)
        assertEquals(2, segments.size)
        assertEquals(5001L, segments.first().sequence)
        assertEquals(1200, segments.first().payload.size)

        // FIN is not sent until the client half-closes. Sending FIN in the same packet as
        // the retransmitted query must still acknowledge the contiguous query bytes plus FIN.
        val closedPacket = state.onPacket(
            tcp(1001L, 5001L, IpPacketFraming.TCP_FLAG_PSH or IpPacketFraming.TCP_FLAG_ACK or IpPacketFraming.TCP_FLAG_FIN, frame),
            4L
        )
        // Retransmitted query bytes are harmless; its FIN is still accepted at the contiguous end.
        assertEquals(1002L + frame.size, closedPacket.outbound.single().acknowledgment)
        val fin = state.flush(5L).single()
        assertTrue((fin.flags and IpPacketFraming.TCP_FLAG_FIN) != 0)
        assertEquals(5001L + 1402L, fin.sequence)
        assertFalse(state.closed)
        val finalAck = state.onPacket(tcp(1002L + frame.size, fin.sequence + 1L, IpPacketFraming.TCP_FLAG_ACK), 6L)
        assertTrue(finalAck.closed)
        assertTrue(state.closed)
    }

    @Test
    fun idleTcpFlowSendsFinAndStaysTrackedUntilAcknowledged() {
        val state = TcpDnsConnectionState(tcp(100L, 0L, IpPacketFraming.TCP_FLAG_SYN), 500L, 0L)
        state.onPacket(tcp(100L, 0L, IpPacketFraming.TCP_FLAG_SYN), 0L)
        state.onPacket(tcp(101L, 501L, IpPacketFraming.TCP_FLAG_ACK), 1L)
        assertTrue(state.expireIdle(2_500L, 2_500L).outbound.isEmpty())
        val fin = state.expireIdle(2_501L, 2_500L).outbound.single()
        assertTrue((fin.flags and IpPacketFraming.TCP_FLAG_FIN) != 0)
        assertTrue((fin.flags and IpPacketFraming.TCP_FLAG_RST) == 0)
        assertFalse("the FIN must remain tracked for ACK/retransmission", state.closed)
        assertTrue(state.expireIdle(2_502L, 2_500L).outbound.isEmpty())
        assertTrue(state.onPacket(tcp(101L, fin.sequence + 1L, IpPacketFraming.TCP_FLAG_ACK), 2_600L).closed)
    }

    @Test
    fun idleTcpFlowNeverAbandonsAnUnacknowledgedAnswer() {
        val state = TcpDnsConnectionState(tcp(100L, 0L, IpPacketFraming.TCP_FLAG_SYN), 500L, 0L)
        state.onPacket(tcp(100L, 0L, IpPacketFraming.TCP_FLAG_SYN), 0L)
        state.onPacket(tcp(101L, 501L, IpPacketFraming.TCP_FLAG_ACK), 1L)
        assertTrue(state.enqueueResponse(ByteArray(40) { 1 }))
        state.flush(2L)
        assertTrue(state.expireIdle(20_000L, 2_500L).outbound.isEmpty())
        assertEquals(42, state.maintain(3_002L).outbound.single().payload.size)
    }

    @Test
    fun tcpFinWithDataAcknowledgesPayloadBeforeResolution() {
        val state = TcpDnsConnectionState(tcp(10L, 0L, IpPacketFraming.TCP_FLAG_SYN), 900L, 0L)
        state.onPacket(tcp(11L, 901L, IpPacketFraming.TCP_FLAG_ACK), 1L)
        val frame = frame(query(1).rawPayload)
        val result = state.onPacket(
            tcp(11L, 901L, IpPacketFraming.TCP_FLAG_PSH or IpPacketFraming.TCP_FLAG_ACK or IpPacketFraming.TCP_FLAG_FIN, frame),
            2L
        )
        assertEquals(12L + frame.size, result.outbound.single().acknowledgment)
        assertTrue(state.enqueueResponse(DnsPacketCodec.buildServFailResponse(query(1))))
        assertTrue((state.flush(3L).last().flags and IpPacketFraming.TCP_FLAG_FIN) != 0)
    }

    @Test
    fun tcpRetransmissionAndWrappedSequenceArithmetic() {
        val serverIsn = 0xFFFFFFF0L
        val state = TcpDnsConnectionState(tcp(0xFFFFFFF0L, 0L, IpPacketFraming.TCP_FLAG_SYN), serverIsn, 0L)
        state.onPacket(tcp(0xFFFFFFF1L, 0xFFFFFFF1L, IpPacketFraming.TCP_FLAG_ACK), 1L)
        val frame = frame(query(2).rawPayload)
        val data = state.onPacket(
            tcp(0xFFFFFFF1L, 0xFFFFFFF1L, IpPacketFraming.TCP_FLAG_PSH or IpPacketFraming.TCP_FLAG_ACK, frame),
            2L
        )
        assertEquals((0xFFFFFFF1L + frame.size) and 0xFFFFFFFFL, data.outbound.single().acknowledgment)
        assertTrue(state.enqueueResponse(ByteArray(40) { 1 }))
        val first = state.flush(3L).single()
        assertEquals(0xFFFFFFF1L, first.sequence)
        val retransmit = state.maintain(1003L).outbound.single()
        assertArrayEquals(first.payload, retransmit.payload)
        assertEquals(first.sequence, retransmit.sequence)
        val ackAfterWrap = (first.sequence + first.payload.size) and 0xFFFFFFFFL
        assertFalse(state.onPacket(tcp((0xFFFFFFF1L + frame.size) and 0xFFFFFFFFL, ackAfterWrap, IpPacketFraming.TCP_FLAG_ACK), 1004L).reset)
    }

    @Test
    fun tcpRejectsFutureAckAndAcceptsOnlyOldRetransmissionsAfterFin() {
        val state = TcpDnsConnectionState(tcp(100L, 0L, IpPacketFraming.TCP_FLAG_SYN), 500L, 0L)
        state.onPacket(tcp(101L, 501L, IpPacketFraming.TCP_FLAG_ACK), 1L)
        assertTrue(state.onPacket(tcp(101L, 9999L, IpPacketFraming.TCP_FLAG_ACK), 2L).reset)
        val finState = TcpDnsConnectionState(tcp(100L, 0L, IpPacketFraming.TCP_FLAG_SYN), 500L, 0L)
        finState.onPacket(tcp(101L, 501L, IpPacketFraming.TCP_FLAG_ACK), 1L)
        assertFalse(finState.onPacket(tcp(101L, 501L, IpPacketFraming.TCP_FLAG_FIN or IpPacketFraming.TCP_FLAG_ACK), 2L).reset)
        assertEquals(102L, finState.onPacket(tcp(101L, 501L, IpPacketFraming.TCP_FLAG_FIN or IpPacketFraming.TCP_FLAG_ACK), 3L).outbound.single().acknowledgment)
        assertTrue(finState.onPacket(tcp(102L, 501L, IpPacketFraming.TCP_FLAG_PSH or IpPacketFraming.TCP_FLAG_ACK, byteArrayOf(1)), 4L).reset)
    }

    @Test
    fun tcpTrackerHandlesOutOfOrderConflictsAndBoundedDraining() {
        val one = frame(query(10).rawPayload)
        val two = frame(query(11).rawPayload)
        val tracker = TcpDnsFlowTracker(1000L, maxBufferedBytes = 256, maxQueriesPerFeed = 1)
        tracker.onClientData(1000L + one.size, two)
        assertTrue(tracker.bufferedBytes > 0)
        val first = tracker.onClientData(1000L, one)
        assertEquals(1, first.queries.size)
        assertEquals(1, tracker.drainCompleteMessages().queries.size)
        assertFalse(tracker.drainCompleteMessages().failed)
        val conflict = TcpDnsFlowTracker(1000L)
        conflict.onClientData(1002L, byteArrayOf(0, 10))
        assertTrue(conflict.onClientData(1002L, byteArrayOf(0, 11)).failed)
    }

    @Test
    fun dnsValidatorEnforcesClassOwnerBoundariesAndUdpSize() {
        val response = response(0x1234, "example.com", 1, 1, owner = "ample.com", answer = true)
        assertEquals(
            DnsResponseValidator.Verdict.REJECT_UNRELATED_ANSWER,
            DnsResponseValidator.validate(response, 0x1234, "example.com", 1).verdict
        )
        val wrongClass = response(0x1234, "example.com", 1, 3, answer = false)
        assertEquals(
            DnsResponseValidator.Verdict.REJECT_QUESTION_MISMATCH,
            DnsResponseValidator.validate(wrongClass, 0x1234, "example.com", 1, 1).verdict
        )
        val trailing = response(0x1234, "example.com", 1, 1, answer = false) + byteArrayOf(0)
        assertFalse(DnsResponseValidator.validate(trailing, 0x1234, "example.com", 1).accepted)
        val missingAdditional = response(0x1234, "example.com", 1, 1, answer = false).also {
            it[10] = 1
        }
        assertFalse(DnsResponseValidator.validate(missingAdditional, 0x1234, "example.com", 1).accepted)
        val large = response(0x1234, "example.com", DnsPacketCodec.TYPE_TXT, 1, answer = true, txt = ByteArray(4200) { 65 })
        assertTrue(DnsResponseValidator.validate(large, 0x1234, "example.com", DnsPacketCodec.TYPE_TXT).accepted)
        assertFalse(DnsResponseValidator.validate(large, 0x1234, "example.com", DnsPacketCodec.TYPE_TXT, maxResponseBytes = 4096).accepted)
        large[2] = (large[2].toInt() or 0x02).toByte() // TC is bit 9 (high flag byte).
        val truncatedResult = DnsResponseValidator.validate(
            large, 0x1234, "example.com", DnsPacketCodec.TYPE_TXT, maxResponseBytes = 4096
        )
        assertTrue(
            "Expected TC=1 acceptance, got ${truncatedResult.verdict}: ${truncatedResult.details}",
            truncatedResult.truncated
        )
        val malformedTxt = response(0x1234, "example.com", DnsPacketCodec.TYPE_TXT, 1, answer = true, txt = ByteArray(5) { 65 })
        malformedTxt[malformedTxt.size - 6] = 6
        assertFalse(DnsResponseValidator.validate(malformedTxt, 0x1234, "example.com", DnsPacketCodec.TYPE_TXT).accepted)
    }

    @Test
    fun dnsCodecRejectsMultipleQuestionsAndBlockedNonAddressTypesStayNxDomain() {
        val valid = query(44)
        val multi = valid.rawPayload.copyOf().also {
            it[4] = 0
            it[5] = 2
        }
        assertNull(DnsPacketCodec.parseQuery(multi))
        val unsupportedOpcode = valid.rawPayload.copyOf().also { it[2] = 0x08.toByte() }
        assertNull(DnsPacketCodec.parseQuery(unsupportedOpcode))
        val https = query(44, DnsPacketCodec.TYPE_HTTPS)
        val blocked = DnsPacketCodec.buildBlockedResponse(https, sinkholeZeroIp = true)
        assertEquals(3, blocked[3].toInt() and 0x0F)
        assertEquals(0, ((blocked[6].toInt() and 0xFF) shl 8) or (blocked[7].toInt() and 0xFF))
        assertArrayEquals(https.rawPayload.copyOfRange(12, https.questionSectionEndOffset),
            blocked.copyOfRange(12, 12 + https.questionSectionEndOffset - 12))
        val truncated = DnsPacketCodec.buildTruncatedResponse(valid)
        val truncatedFlags = ((truncated[2].toInt() and 0xFF) shl 8) or (truncated[3].toInt() and 0xFF)
        assertTrue((truncatedFlags and 0x0200) != 0)
        assertTrue(truncated.size < 1200)
        assertArrayEquals(valid.rawPayload.copyOfRange(12, valid.questionSectionEndOffset),
            truncated.copyOfRange(12, truncated.size))
    }

    @Test
    fun qnameCaseRandomisationIsSelfConsistentForMixedCaseClientNames() {
        // Regression: only the uppercase choice used to be written into the packet, so an already
        // uppercase letter sent by the client stayed uppercase while the expected pattern recorded
        // it as lowercase. A compliant upstream that echoed our bytes back verbatim was then
        // rejected as a spoofed answer and the client received SERVFAIL for every such name.
        val names = listOf(
            "ExAmPle.COM",
            "WWW.Example.co.UK",
            "example.com",
            "ALLUPPER.TEST",
            "mIxEd-CaSe.Label.example"
        )
        for (name in names) {
            val wire = queryBytes(11, name)
            for (uppercaseAll in listOf(false, true)) {
                val result = DnsPacketCodec.randomiseQnameCase(wire) { uppercaseAll }
                assertNotNull("0x20 randomisation must not refuse a walkable QNAME ($name)", result)
                result!!
                // The bytes we send upstream and the pattern we demand back must agree, whatever
                // case the client used.
                assertTrue(
                    "sent packet must echo its own expected case pattern for '$name' (upper=$uppercaseAll)",
                    DnsPacketCodec.answerEchoesQnameCase(result.randomisedQuery, result.expectedCasePattern)
                )
                // And the pattern must be case-insensitively equal to the queried name.
                assertEquals(
                    name.lowercase(),
                    result.expectedCasePattern.lowercase()
                )
            }
        }
    }

    @Test
    fun tcpResponseNeverEmitsAZeroChecksum() {
        // RFC 793: a computed checksum of zero is transmitted as all ones. A zero TCP checksum is
        // invalid (not "absent", as with UDP), so a strict peer drops the segment.
        val flags = IpPacketFraming.TCP_FLAG_ACK or IpPacketFraming.TCP_FLAG_PSH
        val payload = byteArrayOf(0, 1, 0, 0, 0, 0, 0, 0)
        var exercisedZeroCase = false
        for (ack in 0L..4096L) {
            val response = IpPacketFraming.buildTcpResponsePacket(
                request = tcp(1L, ack, IpPacketFraming.TCP_FLAG_ACK),
                seqNum = 7000L,
                ackNum = ack + 1,
                flags = flags,
                tcpPayload = payload
            )
            val transport = response.copyOfRange(20, response.size)
            val onWire = ((transport[16].toInt() and 0xFF) shl 8) or (transport[17].toInt() and 0xFF)
            assertTrue("TCP checksum must never be 0x0000 (ack=$ack)", onWire != 0)

            // Independently recompute: with a correct checksum in place, the ones-complement
            // residual over pseudo-header + segment is zero.
            assertEquals(
                "TCP checksum over pseudo-header must validate (ack=$ack)",
                0,
                IpPacketFraming.computeTransportChecksum(4, dst, src, IpPacketFraming.PROTOCOL_TCP, transport)
            )

            // Confirm the loop actually reaches an input whose raw checksum is zero, so the
            // 0x0000 exclusion above is genuinely exercised rather than assumed.
            val withoutChecksum = transport.copyOf().also { it[16] = 0; it[17] = 0 }
            val raw = IpPacketFraming.computeTransportChecksum(
                4, dst, src, IpPacketFraming.PROTOCOL_TCP, withoutChecksum
            )
            if (raw == 0) {
                assertEquals("a zero checksum must be sent as 0xFFFF", 0xFFFF, onWire)
                exercisedZeroCase = true
                break
            }
        }
        assertTrue("test must exercise the zero-checksum case", exercisedZeroCase)
    }

    @Test
    fun ipFramingBuildsValidChecksumsAndRejectsFragments() {
        val request = IpPacketFraming.ParsedTransportPacket.UdpPacket(
            ipVersion = 4,
            sourceAddress = src,
            destinationAddress = dst,
            sourcePort = 53000,
            destinationPort = 53,
            payload = query(70).rawPayload
        )
        val response = IpPacketFraming.buildUdpResponsePacket(request, query(70).rawPayload)
        assertEquals(0, IpPacketFraming.computeOnesComplementChecksum(response, 0, 20))
        assertEquals(0, IpPacketFraming.computeTransportChecksum(4, dst, src, IpPacketFraming.PROTOCOL_UDP, response.copyOfRange(20, response.size)))
        assertNotNull(IpPacketFraming.parseIpPacket(response))

        val fragmented = response.copyOf().also { it[6] = (it[6].toInt() or 0x20).toByte() }
        assertNull(IpPacketFraming.parseIpPacket(fragmented))
        val truncated = response.copyOf().also { it[3] = (it[3].toInt() + 1).toByte() }
        assertNull(IpPacketFraming.parseIpPacket(truncated))

        val atomicIpv6 = ipv6UdpWithFragmentHeader(fragmentField = 0)
        assertNotNull(IpPacketFraming.parseIpPacket(atomicIpv6))
        assertNull(IpPacketFraming.parseIpPacket(ipv6UdpWithFragmentHeader(fragmentField = 1)))
        assertNull(IpPacketFraming.parseIpPacket(ipv6UdpWithFragmentHeader(fragmentField = 2)))
    }

    private fun ipv6UdpWithFragmentHeader(fragmentField: Int): ByteArray {
        val udp = byteArrayOf(0, 53, 0xCF.toByte(), 0x08, 0, 12, 0, 0, 1, 2, 3, 4)
        val fragment = byteArrayOf(
            IpPacketFraming.PROTOCOL_UDP.toByte(), 0,
            (fragmentField ushr 8).toByte(), fragmentField.toByte(),
            0, 0, 0, 1
        )
        val payload = fragment + udp
        val packet = ByteArray(40 + payload.size)
        packet[0] = 0x60.toByte()
        writeU16Bytes(packet, 4, payload.size)
        packet[6] = 44
        packet[7] = 64
        for (i in 0 until 16) {
            packet[8 + i] = i.toByte()
            packet[24 + i] = (i + 16).toByte()
        }
        payload.copyInto(packet, 40)
        return packet
    }

    private fun writeU16Bytes(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 1] = (value and 0xFF).toByte()
    }

    @Test
    fun dohBootstrapSupportsBothAddressFamiliesAndRejectsForgedAnswers() {
        val aQuery = DohBootstrap.buildQuery("dns.example.com", 0x1234, DnsPacketCodec.TYPE_A)
        val aAnswer = response(0x1234, "dns.example.com", DnsPacketCodec.TYPE_A, 1,
            answer = true, rdata = byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34))
        assertEquals(listOf("93.184.216.34"), DohBootstrap.extractAddresses(aQuery, aAnswer, DnsPacketCodec.TYPE_A))

        val aaaaQuery = DohBootstrap.buildQuery("dns.example.com", 0x4321, DnsPacketCodec.TYPE_AAAA)
        val aaaaAnswer = response(0x4321, "dns.example.com", DnsPacketCodec.TYPE_AAAA, 1,
            answer = true, rdata = java.net.InetAddress.getByName("2001:db8::1").address)
        assertEquals(listOf("2001:db8:0:0:0:0:0:1"), DohBootstrap.extractAddresses(aaaaQuery, aaaaAnswer, DnsPacketCodec.TYPE_AAAA))

        assertTrue(runCatching {
            DohBootstrap.extractAddresses(aQuery, response(0x9999, "dns.example.com", 1, 1,
                answer = true, rdata = aAnswer.copyOfRange(aAnswer.size - 4, aAnswer.size)), 1)
        }.isFailure)
        assertTrue(DohEndpoint.isValidUrl("https://[2001:db8::1]/dns-query"))
        assertTrue(DohEndpoint.hostIsIpLiteral("https://[2001:db8::1]/dns-query"))
        assertFalse(DohEndpoint.isValidUrl("https://1:2:3/dns-query"))
        assertFalse(DohEndpoint.isValidUrl("https://dns.example.com/dns-query\n"))
    }

    @Test
    fun resolverValidationRejectsDowngradesAndMalformedBootstrap() {
        val base = DnsResolverConfig(DnsProviderPreset.CUSTOM, DnsProtocol.DOH)
        assertNull(ResolverConfigValidator.validate(base))
        assertNotNull(ResolverConfigValidator.validate(base.copy(customDohUrl = "http://dns.example/dns-query")))
        assertNotNull(ResolverConfigValidator.validate(base.copy(customDohUrl = "https://user@dns.example/dns-query")))
        assertNotNull(ResolverConfigValidator.validate(base.copy(customPrimaryIpv4 = "1.1.1.999")))
        assertNotNull(ResolverConfigValidator.validate(base.copy(customSecondaryIpv4 = "not-an-ip")))
        assertNotNull(ResolverConfigValidator.validate(base.copy(protocol = DnsProtocol.DOT, customDotHost = "dns.example:853")))
        assertNull(ResolverConfigValidator.validate(base.copy(protocol = DnsProtocol.UDP_TCP, customPrimaryIpv4 = "9.9.9.9")))
        assertNull(ResolverConfigValidator.validate(base.copy(
            customDohUrl = "https://[2001:db8::1]/dns-query",
            customPrimaryIpv4 = "not-needed-for-literal",
            customSecondaryIpv4 = ""
        )))
        assertNotNull(ResolverConfigValidator.validate(base.copy(customDohUrl = "https://1:2:3/dns-query")))
    }

    @Test
    fun updateIntegrityRejectsUntrustedUrlsAndBadDigests() {
        val digest = "a".repeat(64)
        assertTrue(UpdateSecurity.isTrustedApkUrl("https://github.com/hillman3948-cyber/AdShieldPro/releases/download/v2.2.5/app.apk"))
        assertFalse(UpdateSecurity.isTrustedApkUrl("http://github.com/o/r/releases/download/v1/app.apk"))
        assertFalse(UpdateSecurity.isTrustedApkUrl("https://github.com.evil.test/o/r/releases/download/v1/app.apk"))
        assertTrue(UpdateSecurity.verifySha256("abc".toByteArray(), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))
        assertFalse(UpdateSecurity.verifySha256("abc".toByteArray(), digest))
        assertFalse(UpdateSecurity.verifySha256("abc".toByteArray(), null))
    }

    private fun tcp(
        sequence: Long,
        acknowledgment: Long,
        flags: Int,
        payload: ByteArray = ByteArray(0)
    ) = IpPacketFraming.ParsedTransportPacket.TcpPacket(
        ipVersion = 4,
        sourceAddress = src,
        destinationAddress = dst,
        sourcePort = 53000,
        destinationPort = 53,
        sequenceNumber = sequence,
        acknowledgmentNumber = acknowledgment,
        flags = flags,
        windowSize = 65535,
        payload = payload
    )

    private fun frame(message: ByteArray): ByteArray = byteArrayOf(
        (message.size ushr 8).toByte(),
        message.size.toByte()
    ) + message

    private fun query(id: Int, type: Int = DnsPacketCodec.TYPE_A): DnsPacketCodec.ParsedDnsQuery {
        val bytes = ByteArrayOutputStream()
        writeU16(bytes, id)
        writeU16(bytes, 0x0100)
        writeU16(bytes, 1)
        writeU16(bytes, 0)
        writeU16(bytes, 0)
        writeU16(bytes, 0)
        for (label in listOf("example", "com")) {
            bytes.write(label.length)
            bytes.write(label.toByteArray(Charsets.US_ASCII))
        }
        bytes.write(0)
        writeU16(bytes, type)
        writeU16(bytes, DnsPacketCodec.CLASS_IN)
        return DnsPacketCodec.parseQuery(bytes.toByteArray())!!
    }

    /** Builds a wire query preserving the exact case of [name]. */
    private fun queryBytes(id: Int, name: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        writeU16(bytes, id)
        writeU16(bytes, 0x0100)
        writeU16(bytes, 1)
        writeU16(bytes, 0)
        writeU16(bytes, 0)
        writeU16(bytes, 0)
        writeName(bytes, name)
        writeU16(bytes, DnsPacketCodec.TYPE_A)
        writeU16(bytes, DnsPacketCodec.CLASS_IN)
        return bytes.toByteArray()
    }

    private fun response(
        id: Int,
        name: String,
        type: Int,
        klass: Int,
        owner: String = name,
        answer: Boolean,
        txt: ByteArray? = null,
        rdata: ByteArray? = null
    ): ByteArray {
        val bytes = ByteArrayOutputStream()
        writeU16(bytes, id)
        writeU16(bytes, 0x8180)
        writeU16(bytes, 1)
        writeU16(bytes, if (answer) 1 else 0)
        writeU16(bytes, 0)
        writeU16(bytes, 0)
        writeName(bytes, name)
        writeU16(bytes, type)
        writeU16(bytes, klass)
        if (answer) {
            writeName(bytes, owner)
            writeU16(bytes, if (txt != null) DnsPacketCodec.TYPE_TXT else type)
            writeU16(bytes, DnsPacketCodec.CLASS_IN)
            writeU16(bytes, 60)
            writeU16(bytes, 0)
            if (txt == null) {
                val data = rdata ?: byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34.toByte())
                writeU16(bytes, data.size)
                bytes.write(data)
            } else {
                // TXT RDATA is a sequence of one-byte-length strings, not one huge string.
                val chunks = txt.toList().chunked(200).filter { it.isNotEmpty() }
                writeU16(bytes, chunks.sumOf { it.size + 1 })
                for (chunk in chunks) {
                    bytes.write(chunk.size)
                    for (value in chunk) bytes.write(value.toInt() and 0xFF)
                }
            }
        }
        return bytes.toByteArray()
    }

    private fun writeName(out: ByteArrayOutputStream, name: String) {
        for (label in name.split('.')) {
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }
}
