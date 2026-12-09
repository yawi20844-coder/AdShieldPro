package com.adshield.pro.engine.dns

import java.io.ByteArrayOutputStream

/**
 * Minimal, bounded TCP state machine for the VPN's local DNS endpoint.
 *
 * It owns client-stream reassembly, cumulative ACK processing, the client receive window,
 * ordered response segmentation, FIN/RST lifecycle, and retransmission timing. Android packet
 * I/O stays in [com.adshield.pro.service.AdShieldVpnService]; this class is pure JVM code so the
 * protocol behavior can be regression-tested without a device.
 */
internal class TcpDnsConnectionState(
    syn: IpPacketFraming.ParsedTransportPacket.TcpPacket,
    serverInitialSequence: Long,
    nowMs: Long = System.currentTimeMillis(),
    private val maxBufferedBytes: Int = 64 * 1024,
    private val maxPendingBytes: Int = 256 * 1024,
    private val maxSegmentPayload: Int = 1200,
    private val retransmitTimeoutMs: Long = 1_000L,
    private val maxRetransmits: Int = 6
) {
    data class OutboundSegment(
        val sequence: Long,
        val acknowledgment: Long,
        val flags: Int,
        val payload: ByteArray = ByteArray(0)
    )

    data class PacketResult(
        val queries: List<DnsPacketCodec.ParsedDnsQuery> = emptyList(),
        val outbound: List<OutboundSegment> = emptyList(),
        val reset: Boolean = false,
        val closed: Boolean = false
    )

    data class DrainResult(
        val queries: List<DnsPacketCodec.ParsedDnsQuery> = emptyList(),
        val failed: Boolean = false,
        val failureReason: String? = null
    )

    data class MaintenanceResult(
        val outbound: List<OutboundSegment> = emptyList(),
        val reset: Boolean = false,
        val closed: Boolean = false
    )

    private data class UnackedSegment(
        val sequence: Long,
        val flags: Int,
        val payload: ByteArray,
        val sentAtEpochMs: Long,
        val retransmits: Int
    )

    init {
        require(maxBufferedBytes >= 2) { "maxBufferedBytes must be at least 2" }
        require(maxPendingBytes >= 2) { "maxPendingBytes must be at least 2" }
        require(maxSegmentPayload in 1..65535) { "maxSegmentPayload must be in 1..65535" }
        require(retransmitTimeoutMs > 0) { "retransmitTimeoutMs must be positive" }
        require(maxRetransmits >= 0) { "maxRetransmits must not be negative" }
    }

    private val serverIsn = serverInitialSequence.and(0xFFFFFFFFL)
    private val clientInitialSequence = (syn.sequenceNumber + 1L).and(0xFFFFFFFFL)
    val tracker: TcpDnsFlowTracker = TcpDnsFlowTracker(
        initialSequence = clientInitialSequence,
        maxBufferedBytes = maxBufferedBytes,
        maxQueriesPerFeed = 32
    )

    private val unacked = ArrayDeque<UnackedSegment>()
    private val pending = ByteArrayOutputStream()
    private var unackedBytes = 0

    // Kept unwrapped internally; only wire encoding masks to 32 bits. This makes cumulative
    // ACK range checks correct when the sequence space wraps.
    private var serverNextSequence = serverIsn + 1L
    private var clientWindowSize = 65535
    private var pendingFinSequence: Long? = null
    private var finReceived = false
    private var finSent = false
    private var finAcked = false

    var established = false
        private set
    var closed = false
        private set
    var lastUsedEpochMs = nowMs
        private set

    private val currentClientAck: Long
        get() = if (finReceived) (tracker.nextSequence + 1L).and(0xFFFFFFFFL) else tracker.nextSequence

    fun onPacket(packet: IpPacketFraming.ParsedTransportPacket.TcpPacket, nowMs: Long): PacketResult {
        lastUsedEpochMs = nowMs
        if (closed) return PacketResult(closed = true)

        if (packet.flags and IpPacketFraming.TCP_FLAG_RST != 0) {
            closed = true
            return PacketResult(closed = true)
        }

        if (packet.flags and IpPacketFraming.TCP_FLAG_SYN != 0) {
            if (packet.flags and IpPacketFraming.TCP_FLAG_ACK != 0 || established) {
                return resetResult()
            }
            return PacketResult(outbound = listOf(synAck()))
        }

        if (!established) {
            if (packet.flags and IpPacketFraming.TCP_FLAG_ACK == 0 ||
                packet.acknowledgmentNumber != (serverIsn + 1L).and(0xFFFFFFFFL)
            ) {
                return resetResult()
            }
            established = true
        }

        if (packet.flags and IpPacketFraming.TCP_FLAG_ACK == 0) return resetResult()
        if (!processAck(packet.acknowledgmentNumber, packet.windowSize)) return resetResult()
        if (closed) return PacketResult(closed = true)

        if (finReceived) {
            // Bytes after an accepted FIN are not part of this half-close. Old retransmissions
            // remain harmless, but any new payload would otherwise advance the ACK past the FIN.
            val packetEnd = packet.sequenceNumber.toLong() + packet.payload.size.toLong()
            if (serialDelta(packetEnd.and(0xFFFFFFFFL), currentClientAck) > 0L) return resetResult()
            return if (packet.payload.isNotEmpty() ||
                packet.flags and IpPacketFraming.TCP_FLAG_FIN != 0
            ) {
                PacketResult(outbound = listOf(ackSegment()))
            } else {
                PacketResult()
            }
        }

        val queries = ArrayList<DnsPacketCodec.ParsedDnsQuery>()
        if (packet.payload.isNotEmpty()) {
            val result = tracker.onClientData(packet.sequenceNumber, packet.payload)
            if (result.failed) return resetResult()
            queries.addAll(result.queries)
        }

        val finAccepted = acceptFinIfContiguous(packet)
        val outbound = ArrayList<OutboundSegment>()
        if (packet.payload.isNotEmpty() || finAccepted) {
            // Acknowledge client bytes before any potentially slow upstream resolution. The
            // response segments carry a fresh cumulative ACK as well.
            outbound.add(ackSegment())
        }
        return PacketResult(queries = queries, outbound = outbound)
    }

    /** Adds one complete DNS response, including its two-byte TCP length prefix. */
    fun enqueueResponse(dnsResponse: ByteArray): Boolean {
        if (closed || dnsResponse.size !in 12..65535) return false
        val framedSize = dnsResponse.size + 2
        if (pending.size() + unackedBytes + framedSize > maxPendingBytes) return false
        pending.write((dnsResponse.size ushr 8) and 0xFF)
        pending.write(dnsResponse.size and 0xFF)
        pending.write(dnsResponse, 0, dnsResponse.size)
        return true
    }

    /** Sends queued responses while the peer's receive window permits, then sends our FIN. */
    fun flush(nowMs: Long): List<OutboundSegment> {
        if (!established || closed) return emptyList()
        val outbound = ArrayList<OutboundSegment>()
        var availableWindow = (clientWindowSize - unackedBytes).coerceAtLeast(0)

        while (pending.size() > 0 && availableWindow > 0) {
            val bytes = pending.toByteArray()
            val chunkSize = minOf(maxSegmentPayload, bytes.size, availableWindow)
            val chunk = bytes.copyOfRange(0, chunkSize)
            val sequence = serverNextSequence
            unacked.add(
                UnackedSegment(
                    sequence = sequence,
                    flags = IpPacketFraming.TCP_FLAG_PSH or IpPacketFraming.TCP_FLAG_ACK,
                    payload = chunk,
                    sentAtEpochMs = nowMs,
                    retransmits = 0
                )
            )
            serverNextSequence += chunkSize.toLong()
            unackedBytes += chunkSize
            availableWindow -= chunkSize
            pending.reset()
            pending.write(bytes, chunkSize, bytes.size - chunkSize)
            outbound.add(
                OutboundSegment(
                    sequence = sequence,
                    acknowledgment = currentClientAck,
                    flags = IpPacketFraming.TCP_FLAG_PSH or IpPacketFraming.TCP_FLAG_ACK,
                    payload = chunk
                )
            )
        }

        if (finReceived && pending.size() == 0 && !finSent) outbound.add(sendFin(nowMs))
        return outbound
    }

    private fun sendFin(nowMs: Long): OutboundSegment {
        val sequence = serverNextSequence
        unacked.add(
            UnackedSegment(
                sequence = sequence,
                flags = IpPacketFraming.TCP_FLAG_FIN or IpPacketFraming.TCP_FLAG_ACK,
                payload = ByteArray(0),
                sentAtEpochMs = nowMs,
                retransmits = 0
            )
        )
        serverNextSequence += 1L
        finSent = true
        return OutboundSegment(
            sequence = sequence,
            acknowledgment = currentClientAck,
            flags = IpPacketFraming.TCP_FLAG_FIN or IpPacketFraming.TCP_FLAG_ACK
        )
    }

    fun drainQueries(): DrainResult {
        if (closed) return DrainResult()
        val result = tracker.drainCompleteMessages()
        return DrainResult(result.queries, result.failed, result.failureReason)
    }

    /**
     * Gracefully closes an idle, fully-established connection with FIN instead of letting the
     * caller delete it silently. Unflushed responses and unacknowledged data are never abandoned;
     * their retransmission path remains owned by [maintain]. The FIN remains tracked until ACKed
     * or exhausts its retransmit budget (then a RST is emitted).
     */
    fun expireIdle(nowMs: Long, idleTimeoutMs: Long): MaintenanceResult {
        require(idleTimeoutMs >= 0L) { "idleTimeoutMs must not be negative" }
        if (closed) return MaintenanceResult(closed = true)
        if (!established || nowMs - lastUsedEpochMs < idleTimeoutMs || pending.size() > 0 ||
            unacked.any { it.payload.isNotEmpty() } || finSent || finReceived
        ) return MaintenanceResult()
        lastUsedEpochMs = nowMs
        return MaintenanceResult(outbound = listOf(sendFin(nowMs)))
    }

    /** Retransmits only the oldest unacknowledged segment, as required by TCP. */
    fun maintain(nowMs: Long): MaintenanceResult {
        if (closed) return MaintenanceResult(closed = true)
        val oldest = unacked.firstOrNull() ?: return MaintenanceResult()
        if (nowMs - oldest.sentAtEpochMs < retransmitTimeoutMs) return MaintenanceResult()
        if (oldest.retransmits >= maxRetransmits) {
            closed = true
            return MaintenanceResult(outbound = listOf(resetSegment()), reset = true, closed = true)
        }
        unacked.removeFirst()
        unacked.addFirst(oldest.copy(sentAtEpochMs = nowMs, retransmits = oldest.retransmits + 1))
        return MaintenanceResult(
            outbound = listOf(
                OutboundSegment(
                    sequence = oldest.sequence,
                    acknowledgment = currentClientAck,
                    flags = oldest.flags,
                    payload = oldest.payload
                )
            )
        )
    }

    private fun processAck(acknowledgment: Long, windowSize: Int): Boolean {
        clientWindowSize = windowSize and 0xFFFF
        val oldestSequence = unacked.firstOrNull()?.sequence ?: serverNextSequence
        val delta = serialDelta(acknowledgment, oldestSequence.and(0xFFFFFFFFL))
        if (delta < 0) return true // Duplicate or old ACK; a fresh window may still open.
        if (delta > serverNextSequence - oldestSequence) return false

        var remaining = delta
        while (remaining > 0 && unacked.isNotEmpty()) {
            val segment = unacked.removeFirst()
            if (segment.payload.isEmpty()) {
                remaining -= 1
                finAcked = true
                continue
            }
            val consumed = minOf(remaining, segment.payload.size.toLong()).toInt()
            if (consumed == segment.payload.size) {
                remaining -= consumed.toLong()
            } else {
                unacked.addFirst(
                    segment.copy(
                        sequence = segment.sequence + consumed.toLong(),
                        payload = segment.payload.copyOfRange(consumed, segment.payload.size)
                    )
                )
                remaining -= consumed.toLong()
            }
        }
        if (remaining != 0L) return false
        unackedBytes = unacked.sumOf { it.payload.size }
        if (finReceived && finSent && finAcked) closed = true
        return true
    }

    private fun acceptFinIfContiguous(packet: IpPacketFraming.ParsedTransportPacket.TcpPacket): Boolean {
        if (finReceived) return false
        if (packet.flags and IpPacketFraming.TCP_FLAG_FIN != 0) {
            pendingFinSequence = (packet.sequenceNumber + packet.payload.size).and(0xFFFFFFFFL)
        }
        val pending = pendingFinSequence ?: return false
        val delta = serialDelta(pending, tracker.nextSequence)
        if (delta < 0) {
            pendingFinSequence = null
            return false
        }
        if (delta != 0L) return false
        pendingFinSequence = null
        finReceived = true
        return true
    }

    private fun synAck(): OutboundSegment = OutboundSegment(
        sequence = serverIsn,
        acknowledgment = clientInitialSequence,
        flags = IpPacketFraming.TCP_FLAG_SYN or IpPacketFraming.TCP_FLAG_ACK
    )

    private fun ackSegment(): OutboundSegment = OutboundSegment(
        sequence = serverNextSequence,
        acknowledgment = currentClientAck,
        flags = IpPacketFraming.TCP_FLAG_ACK
    )

    private fun resetSegment(): OutboundSegment = OutboundSegment(
        sequence = serverNextSequence,
        acknowledgment = currentClientAck,
        flags = IpPacketFraming.TCP_FLAG_RST or IpPacketFraming.TCP_FLAG_ACK
    )

    fun reset(): OutboundSegment = resetSegment()

    private fun resetResult(): PacketResult = PacketResult(outbound = listOf(resetSegment()), reset = true)

    private fun serialDelta(value: Long, reference: Long): Long =
        ((value - reference + 0x80000000L) and 0xFFFFFFFFL) - 0x80000000L
}
