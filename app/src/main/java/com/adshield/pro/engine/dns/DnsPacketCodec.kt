package com.adshield.pro.engine.dns

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * RFC 1035 / RFC 3596 wire-format DNS message parser and synthetic response builder.
 * Hardened against malformed packets, truncated labels, and compression-pointer loops.
 */
object DnsPacketCodec {

    const val TYPE_A = 1
    const val TYPE_NS = 2
    const val TYPE_CNAME = 5
    const val TYPE_SOA = 6
    const val TYPE_PTR = 12
    const val TYPE_MX = 15
    const val TYPE_TXT = 16
    const val TYPE_AAAA = 28
    const val TYPE_SVCB = 64
    const val TYPE_HTTPS = 65

    const val CLASS_IN = 1

    data class ParsedDnsQuery(
        val transactionId: Int,
        val flags: Int,
        val questionDomain: String,
        val qType: Int,
        val qClass: Int,
        val questionSectionEndOffset: Int,
        val rawPayload: ByteArray,
        val receivedAtEpochMs: Long = System.currentTimeMillis()
    ) {
        val qTypeName: String
            get() = when (qType) {
                TYPE_A -> "A"
                TYPE_AAAA -> "AAAA"
                TYPE_CNAME -> "CNAME"
                TYPE_HTTPS -> "HTTPS"
                TYPE_SVCB -> "SVCB"
                TYPE_TXT -> "TXT"
                TYPE_MX -> "MX"
                TYPE_PTR -> "PTR"
                else -> "TYPE$qType"
            }

        val cacheKey: String
            get() = "${questionDomain.lowercase()}:$qType:$qClass"
    }

    /**
     * Parses a raw DNS query packet (without TCP 2-byte length prefix).
     * Returns null if the packet is malformed, truncated, or is already a response (QR == 1).
     */
    fun parseQuery(payload: ByteArray, offset: Int = 0, length: Int = payload.size - offset): ParsedDnsQuery? {
        if (length < 12 || offset < 0 || offset + length > payload.size) return null

        val txId = ((payload[offset].toInt() and 0xFF) shl 8) or (payload[offset + 1].toInt() and 0xFF)
        val flags = ((payload[offset + 2].toInt() and 0xFF) shl 8) or (payload[offset + 3].toInt() and 0xFF)

        // Only standard QR=0 queries are supported; responses and other opcodes are not
        // synthesized into misleading A/AAAA answers.
        val isResponse = (flags and 0x8000) != 0
        val opcode = (flags ushr 11) and 0x0F
        if (isResponse || opcode != 0) return null

        val qdCount = ((payload[offset + 4].toInt() and 0xFF) shl 8) or (payload[offset + 5].toInt() and 0xFF)
        // AdShield synthesizes single-question responses. Reject multi-question queries instead
        // of silently dropping every question after the first.
        if (qdCount != 1) return null

        val limit = offset + length
        val nameResult = readDomainName(payload, offset, offset + 12, limit) ?: return null
        val afterNameOffset = nameResult.nextOffset

        // Need 4 bytes for QTYPE (2) and QCLASS (2)
        if (afterNameOffset + 4 > limit) return null

        val qType = ((payload[afterNameOffset].toInt() and 0xFF) shl 8) or
            (payload[afterNameOffset + 1].toInt() and 0xFF)
        val qClass = ((payload[afterNameOffset + 2].toInt() and 0xFF) shl 8) or
            (payload[afterNameOffset + 3].toInt() and 0xFF)

        val normalizedDomain = nameResult.domain.trimEnd('.').lowercase()
        if (normalizedDomain.isEmpty() || normalizedDomain.length > 253) return null

        val rawCopy = payload.copyOfRange(offset, limit)
        return ParsedDnsQuery(
            transactionId = txId,
            flags = flags,
            questionDomain = normalizedDomain,
            qType = qType,
            qClass = qClass,
            questionSectionEndOffset = (afterNameOffset + 4) - offset,
            rawPayload = rawCopy
        )
    }

    private data class DomainReadResult(
        val domain: String,
        val nextOffset: Int
    )

    /** Public view of a decoded name, so other parsers (CNAME chains) need not duplicate this. */
    data class ReadName(val name: String, val nextOffset: Int)

    /**
     * Decodes the (possibly compressed) name starting at [offset] and reports where the name ended
     * in the ORIGINAL stream, so a caller can walk consecutive records.
     *
     * Shares the single hardened implementation: compression pointers, loops, control characters and
     * the 253-character cap are all handled in one place. Returns null on anything malformed.
     */
    fun readNameAt(packet: ByteArray, offset: Int, msgStart: Int = 0): ReadName? {
        if (offset < msgStart || offset >= packet.size) return null
        val result = readDomainName(packet, msgStart, offset, packet.size) ?: return null
        return ReadName(result.domain, result.nextOffset)
    }

    private fun readDomainName(
        packet: ByteArray,
        msgStart: Int,
        startPos: Int,
        limit: Int
    ): DomainReadResult? {
        val sb = StringBuilder(64)
        var pos = startPos
        var nextPosAfterQuestion = -1
        var jumped = false
        var jumpCount = 0
        var totalChars = 0

        while (true) {
            if (pos >= limit || pos < msgStart) return null
            val lenByte = packet[pos].toInt() and 0xFF

            if (lenByte == 0) {
                if (!jumped) {
                    nextPosAfterQuestion = pos + 1
                }
                break
            }

            val pointerMask = lenByte and 0xC0
            if (pointerMask == 0xC0) {
                // RFC 1035 Compression pointer: 2 bytes
                if (pos + 1 >= limit) return null
                if (!jumped) {
                    nextPosAfterQuestion = pos + 2
                    jumped = true
                }
                jumpCount++
                if (jumpCount > 16) {
                    // Cyclic pointer loop protection
                    return null
                }
                val pointerOffset = ((lenByte and 0x3F) shl 8) or (packet[pos + 1].toInt() and 0xFF)
                val targetPos = msgStart + pointerOffset
                if (targetPos < msgStart || targetPos >= limit || targetPos == pos) return null
                pos = targetPos
            } else if (pointerMask == 0x00) {
                // Standard label (1..63 bytes)
                val labelLen = lenByte
                if (labelLen > 63 || pos + 1 + labelLen > limit) return null
                if (sb.isNotEmpty()) {
                    sb.append('.')
                    totalChars++
                }
                for (i in 0 until labelLen) {
                    val ch = (packet[pos + 1 + i].toInt() and 0xFF).toChar()
                    // Hostnames on the wire are ASCII (international names use punycode).
                    // Reject control bytes, non-ASCII bytes, and embedded dots so the parsed
                    // name cannot be reinterpreted as a different domain by the filter engine.
                    if (ch.code < 0x21 || ch.code > 0x7E || ch == '.') return null
                    sb.append(ch)
                }
                totalChars += labelLen
                if (totalChars > 253) return null
                pos += 1 + labelLen
            } else {
                // Invalid label type bits (0x40 or 0x80)
                return null
            }
        }

        if (nextPosAfterQuestion < 0) return null
        return DomainReadResult(sb.toString(), nextPosAfterQuestion)
    }

    /**
     * Returns the raw QNAME bytes of a query's question section (the label sequence, including the
     * terminating zero, WITHOUT the QTYPE/QCLASS that follow it).
     *
     * Used to undo the QNAME case randomisation before an upstream answer is forwarded to the
     * client: the answer echoes the case we invented, and a client that compares question bytes
     * exactly (rather than case-insensitively per RFC 4343) discards such an answer.
     *
     * Returns null when the name cannot be walked, so the caller forwards untouched rather than
     * corrupting the packet.
     */
    fun questionNameBytes(rawQuery: ByteArray): ByteArray? {
        if (rawQuery.size < 13) return null
        var pos = 12
        while (pos < rawQuery.size) {
            val len = rawQuery[pos].toInt() and 0xFF
            if (len == 0) return rawQuery.copyOfRange(12, pos + 1)
            // A compression pointer is illegal in a query QNAME; refuse to guess.
            if (len and 0xC0 != 0) return null
            if (pos + 1 + len > rawQuery.size) return null
            pos += 1 + len
        }
        return null
    }

    /**
     * Puts the query's own QNAME bytes back into a response about to be handed to the client.
     *
     * Used on the cache-hit path: the stored answer was validated against a case-randomised query,
     * so its question section carries a case the current client never sent. Returns [response]
     * unchanged whenever the shapes do not match, because a wrong edit corrupts the packet and an
     * unedited one is merely inelegant.
     */
    fun restoreQuestionCase(response: ByteArray, rawQuery: ByteArray): ByteArray {
        if (response.size < 13) return response
        val clientName = questionNameBytes(rawQuery) ?: return response
        // Walk the response's own question name to find its extent, without trusting the query.
        var pos = 12
        while (pos < response.size) {
            val len = response[pos].toInt() and 0xFF
            if (len == 0) {
                val end = pos + 1
                val span = end - 12
                if (span != clientName.size || end > response.size) return response
                var differs = false
                for (i in 0 until span) if (response[12 + i] != clientName[i]) { differs = true; break }
                if (!differs) return response
                val copy = response.copyOf()
                System.arraycopy(clientName, 0, copy, 12, span)
                return copy
            }
            if (len and 0xC0 != 0) return response
            if (pos + 1 + len > response.size) return response
            pos += 1 + len
        }
        return response
    }

    /**
     * Synthesizes a wire-format DNS response for a blocked domain.
     *
     * @param query Parsed incoming DNS query
     * @param sinkholeZeroIp If true, responds with 0.0.0.0 for A and :: for AAAA (RCODE=0);
     *                       if false, responds with NXDOMAIN (RCODE=3).
     * @param ttlSeconds TTL for the synthetic record (default 60 seconds).
     */
    fun buildBlockedResponse(
        query: ParsedDnsQuery,
        sinkholeZeroIp: Boolean,
        ttlSeconds: Int = 60
    ): ByteArray {
        val out = ByteArrayOutputStream(128)
        val rdBit = query.flags and 0x0100 // Preserve Recursion Desired bit

        val canSinkholeIp = sinkholeZeroIp && (query.qType == TYPE_A || query.qType == TYPE_AAAA)
        // Only A/AAAA sinkholes are NOERROR/NODATA-style blocks. Other qtypes must remain
        // NXDOMAIN so clients do not treat an empty HTTPS/SVCB/TXT answer as authoritative.
        val rcode = if (canSinkholeIp) 0 else 3 // 0 = NOERROR, 3 = NXDOMAIN
        // QR = 1 (0x8000), AA = 0, RA = 1 (0x0080)
        val responseFlags = 0x8000 or rdBit or 0x0080 or rcode

        val answerCount = if (canSinkholeIp) 1 else 0

        // 12-byte DNS Header
        writeU16(out, query.transactionId)
        writeU16(out, responseFlags)
        writeU16(out, 1) // QDCOUNT = 1
        writeU16(out, answerCount) // ANCOUNT
        writeU16(out, 0) // NSCOUNT = 0
        writeU16(out, 0) // ARCOUNT = 0

        writeQuestionSection(out, query)

        if (canSinkholeIp) {
            // Name pointer to offset 12 (0xC00C)
            writeU16(out, 0xC00C)
            writeU16(out, query.qType)
            writeU16(out, CLASS_IN)
            writeU32(out, ttlSeconds.toLong())
            if (query.qType == TYPE_A) {
                writeU16(out, 4) // RDLENGTH = 4 (0.0.0.0)
                out.write(byteArrayOf(0, 0, 0, 0))
            } else {
                writeU16(out, 16) // RDLENGTH = 16 (::)
                out.write(ByteArray(16))
            }
        }

        return out.toByteArray()
    }

    /**
     * Synthesizes a SERVFAIL (RCODE = 2) DNS response when upstream resolution fails completely.
     */
    fun buildServFailResponse(query: ParsedDnsQuery): ByteArray {
        val out = ByteArrayOutputStream(64)
        val rdBit = query.flags and 0x0100
        val responseFlags = 0x8000 or rdBit or 0x0080 or 2 // RCODE = 2 (SERVFAIL)

        writeU16(out, query.transactionId)
        writeU16(out, responseFlags)
        writeU16(out, 1)
        writeU16(out, 0)
        writeU16(out, 0)
        writeU16(out, 0)

        writeQuestionSection(out, query)
        return out.toByteArray()
    }

    private fun writeQuestionSection(out: ByteArrayOutputStream, query: ParsedDnsQuery) {
        // Re-encode canonically instead of copying a possibly compressed question pointer. A
        // pointer that was valid in the query can be invalid after the response header changes.
        writeDomainLabels(out, query.questionDomain)
        writeU16(out, query.qType)
        writeU16(out, query.qClass)
    }

    fun buildTruncatedResponse(query: ParsedDnsQuery): ByteArray {
        val out = ByteArrayOutputStream(64)
        val flags = 0x8000 or (query.flags and 0x0100) or 0x0080 or 0x0200
        writeU16(out, query.transactionId)
        writeU16(out, flags)
        writeU16(out, 1)
        writeU16(out, 0)
        writeU16(out, 0)
        writeU16(out, 0)
        writeQuestionSection(out, query)
        return out.toByteArray()
    }

    /**
     * Decrements every resource record TTL in a cached answer by [elapsedSeconds].
     *
     * A forwarder must hand the client the *remaining* lifetime, not the lifetime the answer had
     * when it arrived. Serving the original TTL on a cache hit restarts the client's TTL clock on
     * every hit: a name that is looked up more often than its TTL expires never expires anywhere
     * downstream, so a moved or re-pointed host keeps being resolved to its old address for as long
     * as traffic continues. It also makes this app's own [DnsCachePolicy] cap meaningless from the
     * client's point of view - the resolver forgets the entry after at most 30 minutes, but has
     * already promised the client up to a week.
     *
     * Only the ANSWER section is touched. Authority/ additional records are what the client would
     * re-fetch anyway, and the OPT pseudo-record's "TTL" field is extended-RCODE/flags, not a
     * lifetime - aging it would corrupt the RCODE. A negative answer (NXDOMAIN / no answers) has
     * its SOA in the authority section, so for those the authority section is aged instead; that is
     * where a negative-cache lifetime lives (RFC 2308).
     *
     * Malformed input is returned unchanged rather than partially patched: a packet whose sections
     * do not walk is not one whose TTLs can be trusted to be where this function thinks they are.
     *
     * @return a new array when anything changed, otherwise the same instance
     */
    fun ageResponseTtls(dnsResponse: ByteArray, elapsedSeconds: Int): ByteArray {
        if (dnsResponse.size < 12 || elapsedSeconds <= 0) return dnsResponse
        val qdCount = u16At(dnsResponse, 4)
        val anCount = u16At(dnsResponse, 6)
        val nsCount = u16At(dnsResponse, 8)
        // A resource-record count in the thousands cannot fit in a 64 KiB message. Refuse instead of
        // walking crafted counts, so a hostile packet cannot burn CPU here.
        if (qdCount > 512 || anCount > MAX_TTL_WALK_RECORDS || nsCount + anCount > MAX_TTL_WALK_RECORDS) {
            return dnsResponse
        }

        var pos = 12
        repeat(qdCount) {
            val q = readNameAt(dnsResponse, pos, 0) ?: return dnsResponse
            pos = q.nextOffset + 4
            if (pos > dnsResponse.size) return dnsResponse
        }

        val ageAnswers = anCount > 0
        val recordsToWalk = if (ageAnswers) anCount else nsCount
        if (recordsToWalk == 0) return dnsResponse

        var copy: ByteArray? = null
        repeat(recordsToWalk) {
            val owner = readNameAt(dnsResponse, pos, 0) ?: return dnsResponse
            var p = owner.nextOffset
            if (p + 10 > dnsResponse.size) return dnsResponse
            val type = u16At(dnsResponse, p)
            val ttl = u16At(dnsResponse, p + 4).toLong().shl(16) or u16At(dnsResponse, p + 6).toLong()
            val rdLen = u16At(dnsResponse, p + 8)
            val next = p + 10 + rdLen
            if (next > dnsResponse.size) return dnsResponse
            // OPT (41) is pseudo-record metadata: its "TTL" carries the extended RCODE and flags.
            if (type != TYPE_OPT) {
                val remaining = (ttl - elapsedSeconds.toLong()).coerceAtLeast(0L)
                if (remaining != ttl) {
                    val target = copy ?: dnsResponse.copyOf().also { copy = it }
                    target[p + 4] = ((remaining ushr 24) and 0xFF).toByte()
                    target[p + 5] = ((remaining ushr 16) and 0xFF).toByte()
                    target[p + 6] = ((remaining ushr 8) and 0xFF).toByte()
                    target[p + 7] = (remaining and 0xFF).toByte()
                }
            }
            p = next
            pos = p
        }
        return copy ?: dnsResponse
    }

    /**
     * Rewrites the 2-byte DNS Transaction ID on a cached DNS response.
     */
    fun rewriteTransactionId(dnsMessage: ByteArray, newTransactionId: Int): ByteArray {
        if (dnsMessage.size < 2) return dnsMessage
        val copy = dnsMessage.copyOf()
        copy[0] = ((newTransactionId ushr 8) and 0xFF).toByte()
        copy[1] = (newTransactionId and 0xFF).toByte()
        return copy
    }

    /**
     * Applies DNS-0x20 case randomisation to the QNAME in a query (RFC 7873 / "Use of Bit 0x20").
     *
     * The transaction ID is only 16 bits, so a blind off-path attacker guesses it correctly about
     * once in 65,536 attempts. Randomising the case of each letter in the question name adds one
     * bit per letter: the upstream must echo the exact bytes back, which a spoofer that does not
     * see the query cannot know. The validator already compares the question name
     * case-insensitively for correctness, so this function also returns the *case-sensitive*
     * pattern that must be echoed, for a caller that wants the full check.
     *
     * Both UDP and TCP upstream paths use each other's bytes verbatim, so randomising once at the
     * start of a resolve keeps request and response consistent.
     *
     * @param random returns true to uppercase a given letter position. Injected so tests are
     *        deterministic; production passes a seeded Random.
     * @return the mutated copy and the expected case pattern, or null if the query cannot be
     *         walked (in which case the caller must send it unchanged rather than fail).
     */
    fun randomiseQnameCase(
        rawQuery: ByteArray,
        random: (position: Int) -> Boolean
    ): QnameCaseResult? {
        if (rawQuery.size < 13) return null
        val qdCount = ((rawQuery[4].toInt() and 0xFF) shl 8) or (rawQuery[5].toInt() and 0xFF)
        if (qdCount < 1) return null

        val copy = rawQuery.copyOf()
        val expected = StringBuilder(64)
        var pos = 12
        var letters = 0
        while (pos < copy.size) {
            val len = copy[pos].toInt() and 0xFF
            if (len == 0) break
            if (len and 0xC0 != 0) return null      // compression is illegal in a query QNAME
            if (pos + 1 + len > copy.size) return null
            for (i in 0 until len) {
                val idx = pos + 1 + i
                val ch = copy[idx].toInt().toChar()
                if (ch in 'a'..'z' || ch in 'A'..'Z') {
                    val upper = random(letters++)
                    if (upper) copy[idx] = ch.uppercaseChar().code.toByte()
                    expected.append(if (upper) ch.uppercaseChar() else ch.lowercaseChar())
                } else {
                    expected.append(ch)
                }
            }
            expected.append('.')
            pos += 1 + len
        }
        // A QNAME with no ASCII letters (e.g. all-numeric labels) is legal DNS. Randomisation adds
        // no entropy there, but the echo pattern is still valid, so return it rather than bailing:
        // refusing would silently drop the spoof check for those names.
        return QnameCaseResult(randomisedQuery = copy, expectedCasePattern = expected.toString().trimEnd('.'))
    }

    /**
     * True when the answer's QNAME echoes the case pattern we sent.
     *
     * A mismatch is not a parsing error - it means the answer did not come from a resolver that
     * saw our bytes, which is exactly what 0x20 is designed to detect.
     */
    fun answerEchoesQnameCase(
        rawResponse: ByteArray,
        expectedCasePattern: String
    ): Boolean {
        if (rawResponse.size < 13) return false
        val qRead = readDomainName(rawResponse, 0, 12, rawResponse.size) ?: return false
        return qRead.domain.trimEnd('.') == expectedCasePattern.trimEnd('.')
    }

    data class QnameCaseResult(
        val randomisedQuery: ByteArray,
        val expectedCasePattern: String
    )

    // DNSSEC record types (RFC 4034 / 5155).
    private const val TYPE_RRSIG = 46
    private const val TYPE_DNSKEY = 48
    private const val TYPE_NSEC = 47
    private const val TYPE_NSEC3 = 50
    private const val TYPE_DS = 43

    /** OPT pseudo-record (RFC 6891): its "TTL" is extended RCODE/flags, never a lifetime. */
    private const val TYPE_OPT = 41

    /**
     * Upper bound on records [ageResponseTtls] will walk. A 64 KiB message cannot hold more than a
     * few thousand minimum-size records, so anything above this is a crafted count.
     */
    private const val MAX_TTL_WALK_RECORDS = 4096

    /**
     * True when the answer contains DNSSEC records (RRSIG/DNSKEY/NSEC/NSEC3/DS).
     *
     * This is **observation, not validation**. It proves the upstream sent signature data when we
     * asked for it (DO bit), which lets the UI say something true: "this answer arrived with a
     * signature" is not the same claim as "this answer's signature was verified". Local cryptographic
     * validation would need a trust anchor, key rollover handling and a validator that walks from the
     * root; none of that exists here, and pretending otherwise would be exactly the kind of
     * fabricated assurance Parts 31/32/42 forbid.
     */
    fun answerCarriesDnssecRecords(response: ByteArray): Boolean {
        if (response.size < 12) return false
        val qdCount = u16At(response, 4)
        val anCount = u16At(response, 6)
        val nsCount = u16At(response, 8)
        if (anCount == 0 && nsCount == 0) return false

        var pos = 12
        repeat(qdCount) {
            val q = readNameAt(response, pos) ?: return false
            pos = q.nextOffset + 4
            if (pos > response.size) return false
        }
        repeat(anCount + nsCount) {
            val owner = readNameAt(response, pos) ?: return false
            var p = owner.nextOffset
            if (p + 10 > response.size) return false
            val type = u16At(response, p)
            val rdLen = u16At(response, p + 8)
            // The record must be COMPLETE before its type can be trusted: a packet whose RDLENGTH
            // runs past the end is malformed, and reporting "signed" from a half-record would be
            // exactly the kind of unfounded assurance this method exists to avoid.
            p += 10 + rdLen
            if (p > response.size) return false
            if (type == TYPE_RRSIG || type == TYPE_DNSKEY || type == TYPE_NSEC ||
                type == TYPE_NSEC3 || type == TYPE_DS
            ) return true
            pos = p
        }
        return false
    }

    private fun u16At(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    /**
     * Extracts a conservative cache TTL (in seconds) from an upstream DNS response, clamped to [15, 1800].
     *
     * Prefer [extractMinAnswerTtlSeconds] when the RCODE is also needed; this wrapper keeps the old
     * signature for callers that only want a number.
     */
    fun extractResponseTtlSeconds(dnsResponse: ByteArray): Int {
        // Edns0.fullRcode returns -1 for a runt packet; a non-NOERROR default TTL is the safe side.
        val rcode = Edns0.fullRcode(dnsResponse)
        return extractMinAnswerTtlSeconds(dnsResponse)
            ?: if (rcode == 0) 60 else 30
    }

    /**
     * Smallest TTL across *all* answer records, or null when the answer set cannot be walked.
     *
     * A DNS answer set can mix lifetimes: a CNAME with TTL 30 pointing at an A with TTL 6000. Using
     * the first record's TTL (the previous behaviour) served the short-lived alias for as long as
     * the longest record lived - stale data for up to two hours. The whole set is expired together,
     * so the minimum is the only safe lifetime.
     */
    fun extractMinAnswerTtlSeconds(dnsResponse: ByteArray): Int? {
        if (dnsResponse.size < 12) return null
        val anCount = ((dnsResponse[6].toInt() and 0xFF) shl 8) or (dnsResponse[7].toInt() and 0xFF)
        if (anCount <= 0) return null
        val qdCount = ((dnsResponse[4].toInt() and 0xFF) shl 8) or (dnsResponse[5].toInt() and 0xFF)

        // Walk the question section first: anCount answers start after it.
        var cursor = 12
        repeat(qdCount) {
            val q = readDomainName(dnsResponse, 0, cursor, dnsResponse.size) ?: return null
            cursor = q.nextOffset + 4
            if (cursor > dnsResponse.size) return null
        }

        var minTtl: Long? = null
        repeat(anCount) {
            val name = readDomainName(dnsResponse, 0, cursor, dnsResponse.size) ?: return null
            var pos = name.nextOffset
            if (pos + 10 > dnsResponse.size) return null
            val type = ((dnsResponse[pos].toInt() and 0xFF) shl 8) or (dnsResponse[pos + 1].toInt() and 0xFF)
            val ttl = ByteBuffer.wrap(dnsResponse, pos + 4, 4).int.toLong() and 0xFFFFFFFFL
            val rdLen = ((dnsResponse[pos + 8].toInt() and 0xFF) shl 8) or (dnsResponse[pos + 9].toInt() and 0xFF)
            // OPT (41) is pseudo-record metadata, not data with a meaningful lifetime.
            if (type != 41) {
                minTtl = minTtl?.let { minOf(it, ttl) } ?: ttl
            }
            pos += 10 + rdLen
            if (pos > dnsResponse.size) return null
            cursor = pos
        }
        return minTtl?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt()
    }

    private fun writeDomainLabels(out: ByteArrayOutputStream, domain: String) {
        val normalized = domain.trim('.')
        if (normalized.isEmpty()) {
            out.write(0)
            return
        }
        val labels = normalized.split('.')
        for (label in labels) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size and 0x3F)
            out.write(bytes)
        }
        out.write(0)
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }
}
