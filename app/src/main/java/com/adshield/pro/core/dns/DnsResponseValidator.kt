package com.adshield.pro.core.dns

/**
 * Deterministic validator for DNS responses returned by an upstream resolver.
 *
 * Motivation: the existing engine trusts whatever comes back on UDP port 53 once the
 * transaction ID matches. Local Wi-Fi attackers and misconfigured CPEs can inject forged
 * or malformed answers that way. This validator makes the acceptance decision explicit
 * and auditable, and it is *protocol-layer only* — it never performs DNSSEC validation and
 * never claims to (the resolver does not receive the AD bit from a validating resolver we
 * control, and local DNSSEC validation would require a full trust-anchor implementation).
 *
 * Checks implemented (all are cheap, O(packet size)):
 *  R1  Header present, QR=1, OPCODE=0
 *  R2  Transaction ID matches the outstanding query
 *  R3  RCODE is an acceptable value when the caller expects a positive answer
 *  R4  Question section echoes the same name (case-insensitively), type and class
 *      — an answer to a different question is a cache-poisoning signature
 *  R5  Total message size limits and answer count sanity
 *  R6  Compression-pointer safety: every pointer must point strictly backwards, bounded
 *  R7  An answer must not contain a CNAME chain longer than 8 hops
 *  R8  No "answer for a name outside the queried name's ancestry" unless it is a
 *      CNAME target (i.e. answer owner must be a suffix of the question or a known
 *      CNAME target observed earlier in the same message)
 *  R9  UDP-response-length sanity: an unfragmented answer above 4096 bytes with TC=0 is
 *      suspicious, and TC=1 signals the caller to retry over TCP
 */
object DnsResponseValidator {

    const val RCODE_NOERROR = 0
    const val RCODE_FORMERR = 1
    const val RCODE_SERVFAIL = 2
    const val RCODE_NXDOMAIN = 3
    const val RCODE_REFUSED = 5

    const val FLAG_QR = 0x8000
    const val FLAG_TC = 0x0200
    const val FLAG_RD = 0x0100

    private const val TYPE_OPT = 41

    enum class Verdict {
        ACCEPT,
        ACCEPT_TRUNCATED_USE_TCP,
        REJECT_MALFORMED,
        REJECT_TRANSACTION_MISMATCH,
        REJECT_QUESTION_MISMATCH,
        REJECT_OPCODE,
        REJECT_BAD_RCODE,
        REJECT_UNRELATED_ANSWER,
        REJECT_CNAME_CHAIN,
        REJECT_COMPRESSION_LOOP
    }

    data class ValidationResult(
        val verdict: Verdict,
        val details: String,
        val truncated: Boolean = false,
        val rcode: Int = -1,
        val answers: List<AnswerRecord> = emptyList(),
        /**
         * Offset of the question section's QNAME (always 12 in practice) and its length in bytes.
         *
         * The resolver sends the upstream a case-randomised QNAME (RFC draft "0x20") and the
         * upstream echoes that case back. Forwarding those bytes to the client unchanged leaks our
         * randomisation and, more importantly, hands the client an answer whose question does not
         * byte-match the question it asked - which a strict stub resolver will discard. The caller
         * uses this span to put the client's original bytes back. -1 means "not available".
         */
        val questionNameOffset: Int = -1,
        val questionNameLength: Int = -1
    ) {
        val accepted: Boolean
            get() = verdict == Verdict.ACCEPT || verdict == Verdict.ACCEPT_TRUNCATED_USE_TCP
    }

    data class AnswerRecord(
        val owner: String,
        val type: Int,
        val ttl: Int,
        val data: String
    )

    private const val MAX_MESSAGE_SIZE = 65535
    private const val MAX_ANSWERS = 128
    private const val MAX_CNAME_HOPS = 8

    /**
     * @param expectedTxId transaction ID sent to upstream
     * @param questionName normalized queried name (no trailing dot, lowercase)
     * @param questionType the QTYPE of the original query
     * @param allowNegative true when NXDOMAIN/NOERROR-with-no-answer is acceptable
     */
    fun validate(
        response: ByteArray,
        expectedTxId: Int,
        questionName: String,
        questionType: Int,
        questionClass: Int = 1,
        allowNegative: Boolean = true,
        maxResponseBytes: Int = MAX_MESSAGE_SIZE
    ): ValidationResult {
        if (maxResponseBytes !in 12..MAX_MESSAGE_SIZE) {
            return ValidationResult(Verdict.REJECT_MALFORMED, "Invalid DNS response size limit")
        }
        if (response.size < 12) {
            return ValidationResult(Verdict.REJECT_MALFORMED, "Response shorter than a DNS header (${response.size} bytes)")
        }
        if (response.size > MAX_MESSAGE_SIZE) {
            return ValidationResult(Verdict.REJECT_MALFORMED, "Response exceeds maximum DNS message size")
        }

        val txId = u16(response, 0)
        val flags = u16(response, 2)
        val qdCount = u16(response, 4)
        val anCount = u16(response, 6)
        // DNS RCODE is 12 bits, not 4 (RFC 6891 §6.1.3): the header carries the low nibble and the
        // OPT record's TTL top byte carries the high 8 bits. Reading only the header nibble makes a
        // BADVERS/BADCOOKIE/BADSIG failure (header nibble 0) look like a successful NOERROR, which
        // would let a failed EDNS exchange be cached and served as a real answer.
        val headerRcode = flags and 0x000F
        val opt = scanOpt(response, qdCount, anCount, u16(response, 8))
        if (opt is OptScan.Malformed) {
            // The additional section declares bytes we cannot parse, so we cannot know whether an
            // extended RCODE is hiding there. Accepting it would mean trusting the 4-bit nibble of
            // a packet we already know is structurally wrong.
            return ValidationResult(
                Verdict.REJECT_MALFORMED,
                "Additional section does not parse; the extended RCODE cannot be trusted"
            )
        }
        val rcode = if (opt is OptScan.Present) (opt.extendedRcode shl 4) or headerRcode else headerRcode
        val opcode = (flags ushr 11) and 0x0F
        val truncated = (flags and FLAG_TC) != 0

        if (flags and FLAG_QR == 0) {
            return ValidationResult(Verdict.REJECT_MALFORMED, "QR bit not set: upstream replied with a query")
        }
        if (opcode != 0) {
            return ValidationResult(Verdict.REJECT_OPCODE, "Unexpected opcode $opcode")
        }
        if (txId != expectedTxId) {
            return ValidationResult(
                Verdict.REJECT_TRANSACTION_MISMATCH,
                "Transaction ID 0x${txId.toString(16)} does not match outstanding query 0x${expectedTxId.toString(16)}"
            )
        }
        if (qdCount != 1) {
            return ValidationResult(Verdict.REJECT_MALFORMED, "Expected exactly one question, got $qdCount")
        }
        val nsCount = u16(response, 8)
        val arCount = u16(response, 10)
        if (anCount > MAX_ANSWERS || nsCount > MAX_ANSWERS || arCount > MAX_ANSWERS) {
            return ValidationResult(Verdict.REJECT_MALFORMED, "Implausible answer count $anCount")
        }

        // Parse names safely; the parser rejects forward/cyclic compression pointers.
        val reader = SafeNameReader(response)
        var offset = 12
        var echoedName = ""
        var echoedType = -1
        var echoedClass = -1
        var qnameOffset = -1
        var qnameLength = -1
        for (i in 0 until qdCount) {
            val nameStart = offset
            val name = reader.readName(offset) ?: return ValidationResult(
                Verdict.REJECT_COMPRESSION_LOOP,
                "Malformed or cyclic compression pointer in question section"
            )
            offset = reader.nextOffset
            if (i == 0) {
                qnameOffset = nameStart
                qnameLength = offset - nameStart
            }
            if (offset + 4 > response.size) {
                return ValidationResult(Verdict.REJECT_MALFORMED, "Truncated question section")
            }
            if (i == 0) {
                echoedName = name
                echoedType = u16(response, offset)
                echoedClass = u16(response, offset + 2)
            }
            offset += 4
        }

        if (qdCount > 0) {
            val normalizedEcho = echoedName.trimEnd('.').lowercase()
            if (normalizedEcho != questionName.trimEnd('.').lowercase()) {
                return ValidationResult(
                    Verdict.REJECT_QUESTION_MISMATCH,
                    "Answer is for '$normalizedEcho' but the query was for '$questionName' (possible cache-poisoning attempt)"
                )
            }
            if (echoedType >= 0 && echoedType != questionType) {
                return ValidationResult(
                    Verdict.REJECT_QUESTION_MISMATCH,
                    "Answer QTYPE $echoedType does not match query QTYPE $questionType"
                )
            }
            if (echoedClass != questionClass) {
                return ValidationResult(
                    Verdict.REJECT_QUESTION_MISMATCH,
                    "Answer QCLASS $echoedClass does not match query QCLASS $questionClass"
                )
            }
        }

        if (rcode != RCODE_NOERROR && rcode != RCODE_NXDOMAIN && rcode != RCODE_SERVFAIL && rcode != RCODE_REFUSED) {
            val label = if (rcode == RCODE_BADVERS) "BADVERS (extended RCODE; upstream rejected our EDNS version)" else "Unexpected RCODE $rcode"
            return ValidationResult(Verdict.REJECT_BAD_RCODE, label, rcode = rcode)
        }
        if (!allowNegative && rcode != RCODE_NOERROR) {
            return ValidationResult(Verdict.REJECT_BAD_RCODE, "Negative answer (RCODE $rcode) when a positive answer was required", rcode = rcode)
        }
        if (truncated) {
            return ValidationResult(
                Verdict.ACCEPT_TRUNCATED_USE_TCP,
                "Upstream set TC=1; caller must retry over TCP rather than trust a partial answer",
                truncated = true,
                rcode = rcode,
                questionNameOffset = qnameOffset,
                questionNameLength = qnameLength
            )
        }
        if (response.size > maxResponseBytes) {
            return ValidationResult(
                Verdict.REJECT_MALFORMED,
                "Response is ${response.size} bytes, exceeding the $maxResponseBytes-byte transport limit without TC=1",
                rcode = rcode
            )
        }

        // Pass 1: collect every CNAME target first. A response may legally list the target's
        // records before the CNAME record that introduces them, so a single pass would
        // falsely reject valid packets from some resolvers.
        val cnameTargets = HashSet<String>()
        run {
            var pos = offset
            for (i in 0 until anCount) {
                val owner = reader.readName(pos) ?: return ValidationResult(
                    Verdict.REJECT_COMPRESSION_LOOP,
                    "Malformed compression pointer while pre-scanning answers"
                )
                pos = reader.nextOffset
                if (pos + 10 > response.size) break
                val type = u16(response, pos)
                val rdLen = u16(response, pos + 8)
                pos += 10
                if (type == 5 && rdLen in 1..255) {
                    val target = reader.readName(pos, pos + rdLen)
                    if (target != null && reader.nextOffset == pos + rdLen) {
                        cnameTargets.add(target.trimEnd('.').lowercase())
                    }
                }
                pos += rdLen
                if (pos > response.size) break
            }
        }

        // Iterate answers; enforce the ancestry / CNAME rules.
        val answers = ArrayList<AnswerRecord>(anCount)
        val knownTargets = HashSet<String>()
        knownTargets.add(questionName.trimEnd('.').lowercase())
        knownTargets.addAll(cnameTargets)
        var cnameHops = 0
        for (i in 0 until anCount) {
            val owner = reader.readName(offset) ?: return ValidationResult(
                Verdict.REJECT_COMPRESSION_LOOP,
                "Malformed or cyclic compression pointer at answer $i"
            )
            offset = reader.nextOffset
            if (offset + 10 > response.size) {
                return ValidationResult(Verdict.REJECT_MALFORMED, "Truncated answer record $i")
            }
            val type = u16(response, offset)
            val ttl = u32(response, offset + 4)
            val rdLen = u16(response, offset + 8)
            offset += 10
            if (rdLen < 0 || offset + rdLen > response.size) {
                return ValidationResult(Verdict.REJECT_MALFORMED, "Answer RDATA overruns packet at record $i")
            }
            val ownerNorm = owner.trimEnd('.').lowercase()

            if (type == 1 && rdLen != 4) {
                return ValidationResult(Verdict.REJECT_MALFORMED, "A record $i has RDLENGTH $rdLen instead of 4")
            }
            if (type == 28 && rdLen != 16) {
                return ValidationResult(Verdict.REJECT_MALFORMED, "AAAA record $i has RDLENGTH $rdLen instead of 16")
            }
            val cnameTarget = if (type == 5) {
                val target = reader.readName(offset, offset + rdLen)?.trimEnd('.')?.lowercase()
                    ?: return ValidationResult(Verdict.REJECT_MALFORMED, "Malformed CNAME RDATA at record $i")
                if (reader.nextOffset != offset + rdLen) {
                    return ValidationResult(Verdict.REJECT_MALFORMED, "CNAME RDATA has trailing bytes at record $i")
                }
                target
            } else {
                null
            }

            // Ancestry must respect LABEL BOUNDARIES: "e.com" is a bare string-suffix of
            // "www.example.com" but is not its parent domain. A bare endsWith would let an
            // attacker-owned sibling name answer for a queried name it has no relationship
            // to, which is exactly what a spoofed response looks like.
            val qNorm = questionName.trimEnd('.').lowercase()
            val isAncestry = qNorm == ownerNorm || qNorm.endsWith(".$ownerNorm")
            if (ownerNorm !in knownTargets && !isAncestry && ownerNorm != "*") {
                return ValidationResult(
                    Verdict.REJECT_UNRELATED_ANSWER,
                    "Answer owner '$ownerNorm' is unrelated to the queried name '$questionName'"
                )
            }

            val rendered = when (type) {
                1 -> if (rdLen == 4) {
                    "${response[offset].toInt() and 0xFF}.${response[offset + 1].toInt() and 0xFF}." +
                        "${response[offset + 2].toInt() and 0xFF}.${response[offset + 3].toInt() and 0xFF}"
                } else "<bad A length>"
                28 -> renderIpv6(response, offset, rdLen)
                5 -> cnameTarget!!
                16 -> renderTxt(response, offset, rdLen)
                    ?: return ValidationResult(Verdict.REJECT_MALFORMED, "Malformed TXT RDATA at record $i")
                6 -> "SOA"
                15 -> "MX"
                65, 64 -> "SVCB/HTTPS"
                else -> "TYPE$type($rdLen bytes)"
            }

            if (type == 5) {
                cnameHops++
                if (cnameHops > MAX_CNAME_HOPS) {
                    return ValidationResult(
                        Verdict.REJECT_CNAME_CHAIN,
                        "CNAME chain longer than $MAX_CNAME_HOPS hops (possible tunneling / cloaking)"
                    )
                }
                knownTargets.add(rendered)
            }

            answers.add(AnswerRecord(owner = ownerNorm, type = type, ttl = ttl, data = rendered))
            offset += rdLen
        }

        return ValidationResult(
            verdict = Verdict.ACCEPT,
            details = "Validated: id match, question echo match, $anCount answer(s), rcode $rcode",
            rcode = rcode,
            answers = answers,
            questionNameOffset = qnameOffset,
            questionNameLength = qnameLength
        )
    }

    const val RCODE_BADVERS = 16

    /** Result of scanning the additional section for an OPT record. */
    private sealed class OptScan {
        /** No OPT record: the header nibble is the whole RCODE. */
        object Absent : OptScan()
        /** OPT record found; [extendedRcode] is its high 8 RCODE bits. */
        class Present(val extendedRcode: Int) : OptScan()
        /** The section could not be walked, so no RCODE claim can be made. */
        object Malformed : OptScan()
    }

    /**
     * Finds the OPT record and reads its extended-RCODE byte (RFC 6891 §6.1.3).
     *
     * This is the core-side counterpart of `engine/dns/Edns0.readOpt`, and exists because `core`
     * must not depend on `engine`. It is deliberately stricter than a "skip to ARCOUNT records"
     * walk: names are parsed with the compression-hardened [SafeNameReader] (backwards-only
     * pointers, no loops), a record may only be stepped over when it is well formed, and every
     * RDLENGTH is range-checked before use. A packet that does not parse yields [OptScan.Malformed]
     * rather than a guessed value — guessing here would either invent a failure or hide one.
     */
    private fun scanOpt(response: ByteArray, qdCount: Int, anCount: Int, nsCount: Int): OptScan {
        val reader = SafeNameReader(response)
        var pos = 12
        repeat(qdCount) {
            reader.readName(pos) ?: return OptScan.Malformed
            pos = reader.nextOffset + 4
            if (pos > response.size) return OptScan.Malformed
        }
        val arCount = u16(response, 10)
        // OPT lives in the additional section, so the authority section must be walked first.
        repeat(anCount + nsCount) {
            reader.readName(pos) ?: return OptScan.Malformed
            pos = reader.nextOffset
            if (pos + 10 > response.size) return OptScan.Malformed
            val rdLen = u16(response, pos + 8)
            pos += 10
            if (pos + rdLen > response.size) return OptScan.Malformed
            pos += rdLen
        }
        var found: OptScan = OptScan.Absent
        repeat(arCount) {
            reader.readName(pos) ?: return OptScan.Malformed
            pos = reader.nextOffset
            if (pos + 10 > response.size) return OptScan.Malformed
            val type = u16(response, pos)
            val rdLen = u16(response, pos + 8)
            if (pos + 10 + rdLen > response.size) return OptScan.Malformed
            if (type == TYPE_OPT && found is OptScan.Absent) {
                // OPT TTL layout: [extended RCODE][version][flags: DO in bit 15]. Read the byte
                // directly: u32() clamps above Int.MAX_VALUE to protect TTL parsing, which would
                // silently rewrite any extended RCODE >= 0x80.
                found = OptScan.Present(response[pos + 4].toInt() and 0xFF)
            }
            pos += 10 + rdLen
        }
        return if (pos == response.size) found else OptScan.Malformed
    }

    /** Cache lifetime that honors TTL=0 and the shortest record in an answer chain. */
    fun cacheTtlSeconds(
        result: ValidationResult,
        negativeTtlSeconds: Int = 30,
        emptyAnswerTtlSeconds: Int = 60,
        maxTtlSeconds: Int = 1_800
    ): Int {
        if (!result.accepted || result.truncated) return 0
        if (result.answers.isEmpty()) {
            return if (result.rcode == RCODE_NXDOMAIN) negativeTtlSeconds else emptyAnswerTtlSeconds
        }
        val minimumTtl = result.answers.minOf { it.ttl }
        return if (minimumTtl <= 0) 0 else minimumTtl.coerceAtMost(maxTtlSeconds)
    }

    /** Extract the effective minimum TTL across answer records (clamped for caching). */
    fun effectiveTtlSeconds(result: ValidationResult, min: Int = 15, max: Int = 1800): Int {
        if (result.answers.isEmpty()) return min.coerceAtLeast(1)
        val ttl = result.answers.minOf { it.ttl }
        return ttl.coerceIn(min, max)
    }

    /** Detect rebinding-style answers: a private/reserved address returned for a public name. */
    fun hasPrivateAddressAnswer(result: ValidationResult): Boolean =
        result.answers.any { a ->
            when (a.type) {
                1 -> isPrivateIpv4(a.data)
                28 -> isPrivateIpv6(a.data)
                else -> false
            }
        }

    fun isPrivateIpv4(ip: String): Boolean {
        val parts = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return false
        val a = parts[0]; val b = parts[1]
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            a == 127 ||
            (a == 169 && b == 254) ||
            a == 0 ||
            (a == 100 && b in 64..127) // CGNAT
    }

    fun isPrivateIpv6(ip: String): Boolean {
        val lower = ip.lowercase().substringBefore('%')
        if (lower.startsWith("::ffff:") && lower.contains('.')) {
            return isPrivateIpv4(lower.substringAfterLast(':'))
        }

        val halves = lower.split("::", limit = 2)
        val left = halves[0].split(':').filter { it.isNotEmpty() }
        val right = if (halves.size == 2) {
            halves[1].split(':').filter { it.isNotEmpty() }
        } else {
            emptyList()
        }
        val missing = 8 - left.size - right.size
        if (missing < 0 || (halves.size == 1 && left.size != 8)) return false

        val groups = left + List(missing) { "0" } + right
        if (groups.size != 8) return false
        val values = groups.mapNotNull { it.toIntOrNull(16) }
        if (values.size != 8) return false

        val first = values[0]
        val uniqueLocal = (first and 0xFE00) == 0xFC00
        val linkLocal = (first and 0xFFC0) == 0xFE80
        val unspecified = values.all { it == 0 }
        val loopback = values.take(7).all { it == 0 } && values[7] == 1
        return uniqueLocal || linkLocal || unspecified || loopback
    }

    private fun renderIpv6(buf: ByteArray, offset: Int, len: Int): String {
        if (len != 16) return "<bad AAAA length>"
        val groups = (0 until 8).map {
            ((buf[offset + it * 2].toInt() and 0xFF) shl 8) or (buf[offset + it * 2 + 1].toInt() and 0xFF)
        }
        return groups.joinToString(":") { Integer.toHexString(it) }
    }

    private fun renderTxt(buf: ByteArray, offset: Int, len: Int): String? {
        val sb = StringBuilder()
        var i = 0
        while (i < len) {
            val segLen = buf[offset + i].toInt() and 0xFF
            if (i + 1 + segLen > len) return null
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(String(buf, offset + i + 1, segLen, Charsets.ISO_8859_1))
            i += 1 + segLen
        }
        return if (sb.length > 300) sb.substring(0, 300) + "…" else sb.toString()
    }

    private fun u16(buf: ByteArray, off: Int): Int =
        ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)

    private fun u32(buf: ByteArray, off: Int): Int {
        // TTL is unsigned 32-bit; values > Int.MAX_VALUE are invalid in practice (RFC 2181).
        val v = ((buf[off].toLong() and 0xFF) shl 24) or
            ((buf[off + 1].toLong() and 0xFF) shl 16) or
            ((buf[off + 2].toLong() and 0xFF) shl 8) or
            (buf[off + 3].toLong() and 0xFF)
        return if (v > Int.MAX_VALUE) Int.MAX_VALUE else v.toInt()
    }

    /**
     * DNS name reader hardened per RFC 1035 + known attack patterns:
     * pointers must move strictly backwards, at most 32 jumps, names max 255 octets,
     * labels max 63 octets, and no control bytes.
     */
    private class SafeNameReader(private val buf: ByteArray) {
        var nextOffset: Int = 0
            private set

        fun readName(start: Int): String? = readName(start, buf.size)

        fun readName(start: Int, encodedLimit: Int): String? {
            val sb = StringBuilder(64)
            var pos = start
            var directLimit = encodedLimit
            var jumps = 0
            var consumed = -1
            var total = 0
            while (true) {
                if (pos >= directLimit || pos >= buf.size) return null
                val len = buf[pos].toInt() and 0xFF
                if (len == 0) {
                    if (consumed < 0) consumed = pos + 1
                    break
                }
                when (len and 0xC0) {
                    0xC0 -> {
                        if (pos + 1 >= directLimit || pos + 1 >= buf.size) return null
                        val pointer = ((len and 0x3F) shl 8) or (buf[pos + 1].toInt() and 0xFF)
                        if (consumed < 0) consumed = pos + 2
                        // Strict backward-only pointers prevent loops and forward self-reference.
                        if (pointer >= pos) return null
                        jumps++
                        if (jumps > 32) return null
                        pos = pointer
                        directLimit = buf.size
                    }
                    0x00 -> {
                        if (len > 63 || pos + 1 + len > directLimit || pos + 1 + len > buf.size) return null
                        if (sb.isNotEmpty()) sb.append('.')
                        for (i in 0 until len) {
                            val b = buf[pos + 1 + i].toInt() and 0xFF
                            if (b < 0x21 || b > 0x7E || b == '.'.code) return null
                            sb.append(b.toChar())
                        }
                        total += len + 1
                        if (total > 255) return null
                        pos += len + 1
                    }
                    else -> return null // 0x40 / 0x80 label types are invalid
                }
            }
            nextOffset = consumed
            return sb.toString()
        }
    }
}
