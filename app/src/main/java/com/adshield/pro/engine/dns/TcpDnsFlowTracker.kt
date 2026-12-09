package com.adshield.pro.engine.dns

import java.io.ByteArrayOutputStream
import java.util.TreeMap

/**
 * Reassembles DNS-over-TCP messages for one client flow.
 *
 * The VPN terminates TCP locally and resolves each complete DNS message independently, so only
 * the client-to-server byte stream is needed here. Sequence numbers are unwrapped around the
 * next expected byte, which makes comparisons safe across the 32-bit TCP sequence wrap.
 *
 * Invalid framing, conflicting retransmissions, excessive pipelining, or buffer exhaustion fail
 * the flow closed. The caller should then reset the connection instead of guessing at message
 * boundaries.
 */
internal class TcpDnsFlowTracker(
    initialSequence: Long,
    private val maxBufferedBytes: Int = 64 * 1024,
    private val maxQueriesPerFeed: Int = 32
) {
    data class ClientDataResult(
        val queries: List<DnsPacketCodec.ParsedDnsQuery> = emptyList(),
        val nextSequence: Long,
        val failed: Boolean = false,
        val failureReason: String? = null
    )

    private data class Segment(
        val start: Long,
        val data: ByteArray
    ) {
        val end: Long
            get() = start + data.size.toLong()
    }

    private val initialSequence = initialSequence.and(0xFFFFFFFFL)
    private val segments = TreeMap<Long, Segment>()
    private val contiguous = ByteArrayOutputStream()
    private var expectedSequence = initialSequence
    private var outOfOrderBytes = 0
    private var failed = false
    private var failureReason: String? = null

    init {
        require(maxBufferedBytes >= 2) { "maxBufferedBytes must be at least 2" }
        require(maxQueriesPerFeed >= 1) { "maxQueriesPerFeed must be at least 1" }
    }

    /** Total unread bytes retained either as a partial message or out-of-order segments. */
    var bufferedBytes: Int = 0
        private set

    val nextSequence: Long
        get() = expectedSequence.and(0xFFFFFFFFL)

    /** Resets the stream to the byte immediately following the connection SYN. */
    fun clear() {
        segments.clear()
        contiguous.reset()
        expectedSequence = initialSequence
        outOfOrderBytes = 0
        bufferedBytes = 0
        failed = false
        failureReason = null
    }

    /**
     * Feeds one TCP payload. [sequence] is the 32-bit sequence number of its first byte.
     * Retransmitted bytes are ignored, while out-of-order bytes are held until the gap fills.
     */
    fun onClientData(sequence: Long, payload: ByteArray): ClientDataResult {
        if (failed) return failureResult()
        if (payload.isEmpty()) return ClientDataResult(nextSequence = nextSequence)
        if (payload.size > maxBufferedBytes) return fail("TCP payload exceeds reassembly buffer")

        val wireSequence = sequence.and(0xFFFFFFFFL)
        val delta = serialDelta(wireSequence, expectedSequence.and(0xFFFFFFFFL))
        var absoluteStart = expectedSequence + delta
        var data = payload

        if (absoluteStart < expectedSequence) {
            val alreadyConsumed = expectedSequence - absoluteStart
            if (alreadyConsumed >= data.size) {
                return ClientDataResult(nextSequence = nextSequence)
            }
            data = data.copyOfRange(alreadyConsumed.toInt(), data.size)
            absoluteStart = expectedSequence
        }

        if (absoluteStart - expectedSequence > maxBufferedBytes) {
            return fail("TCP sequence gap exceeds reassembly buffer")
        }

        val inserted = insertSegment(absoluteStart, data)
        if (!inserted) return failureResult()
        if (bufferedBytes > maxBufferedBytes) return fail("TCP reassembly buffer exhausted")

        drainContiguousSegments()
        return parseCompleteMessages()
    }

    /**
     * Parses messages already retained after a previous feed reached [maxQueriesPerFeed].
     * This lets the caller drain a bounded pipeline without accepting more client bytes.
     */
    fun drainCompleteMessages(): ClientDataResult {
        if (failed) return failureResult()
        return parseCompleteMessages()
    }

    private fun insertSegment(start: Long, data: ByteArray): Boolean {
        val incoming = Segment(start, data.copyOf())
        val merged = ArrayList<Segment>(segments.size + 1)
        merged.addAll(segments.values)
        merged.add(incoming)
        merged.sortBy { it.start }

        val normalized = ArrayList<Segment>(merged.size)
        for (segment in merged) {
            val previous = normalized.lastOrNull()
            if (previous == null || segment.start > previous.end) {
                normalized.add(segment)
                continue
            }

            val overlapStart = maxOf(previous.start, segment.start)
            val overlapEnd = minOf(previous.end, segment.end)
            if (overlapStart < overlapEnd) {
                val previousOffset = (overlapStart - previous.start).toInt()
                val segmentOffset = (overlapStart - segment.start).toInt()
                val overlapLength = (overlapEnd - overlapStart).toInt()
                for (i in 0 until overlapLength) {
                    if (previous.data[previousOffset + i] != segment.data[segmentOffset + i]) {
                        fail("Conflicting TCP retransmission")
                        return false
                    }
                }
            }

            val mergedEnd = maxOf(previous.end, segment.end)
            val bytes = ByteArray((mergedEnd - previous.start).toInt())
            previous.data.copyInto(bytes)
            segment.data.copyInto(
                destination = bytes,
                destinationOffset = (segment.start - previous.start).toInt()
            )
            normalized[normalized.lastIndex] = Segment(previous.start, bytes)
        }

        segments.clear()
        outOfOrderBytes = 0
        for (segment in normalized) {
            segments[segment.start] = segment
            outOfOrderBytes += segment.data.size
        }
        bufferedBytes = contiguous.size() + outOfOrderBytes
        return true
    }

    private fun drainContiguousSegments() {
        while (true) {
            val segment = segments.firstEntry()?.value ?: break
            if (segment.start > expectedSequence) break

            if (segment.end <= expectedSequence) {
                segments.remove(segment.start)
                outOfOrderBytes -= segment.data.size
                continue
            }

            val skip = (expectedSequence - segment.start).toInt()
            val remaining = segment.data.copyOfRange(skip, segment.data.size)
            contiguous.write(remaining, 0, remaining.size)
            expectedSequence += remaining.size.toLong()
            segments.remove(segment.start)
            outOfOrderBytes -= segment.data.size
        }
        bufferedBytes = contiguous.size() + outOfOrderBytes
    }

    private fun parseCompleteMessages(): ClientDataResult {
        val queries = ArrayList<DnsPacketCodec.ParsedDnsQuery>()
        while (contiguous.size() >= 2) {
            val bytes = contiguous.toByteArray()
            val messageLength = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
            if (messageLength < DNS_HEADER_LENGTH || messageLength + 2 > maxBufferedBytes) {
                return fail("Invalid DNS-over-TCP message length: $messageLength")
            }
            if (bytes.size < messageLength + 2) break

            val dnsMessage = bytes.copyOfRange(2, messageLength + 2)
            val parsed = DnsPacketCodec.parseQuery(dnsMessage)
                ?: return fail("Malformed DNS message in TCP stream")

            queries += parsed
            contiguous.reset()
            contiguous.write(bytes, messageLength + 2, bytes.size - messageLength - 2)
            if (queries.size >= maxQueriesPerFeed) break
        }
        bufferedBytes = contiguous.size() + outOfOrderBytes
        return ClientDataResult(queries = queries, nextSequence = nextSequence)
    }

    private fun fail(reason: String): ClientDataResult {
        failed = true
        failureReason = reason
        segments.clear()
        contiguous.reset()
        outOfOrderBytes = 0
        bufferedBytes = 0
        return failureResult()
    }

    private fun failureResult(): ClientDataResult = ClientDataResult(
        nextSequence = nextSequence,
        failed = true,
        failureReason = failureReason
    )

    private fun serialDelta(value: Long, reference: Long): Long =
        ((value - reference + 0x80000000L) and 0xFFFFFFFFL) - 0x80000000L

    private companion object {
        const val DNS_HEADER_LENGTH = 12
    }
}
