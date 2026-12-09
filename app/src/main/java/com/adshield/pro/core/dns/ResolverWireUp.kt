package com.adshield.pro.core.dns

/**
 * Contract between the intelligence core and the Android resolver.
 *
 * The resolver (`engine/dns/UpstreamDnsResolver`) is Android-side code; this interface lets the
 * core describe *what* to validate and *how to report it* without either module importing the
 * other. The resolver's `UpstreamResult` maps onto [AdapterOutcome] directly.
 *
 * The adapter is intentionally tiny: it exists so the mapping from validator verdict to resolver
 * behaviour is testable on the JVM, which is where the "fail closed" rule can actually be proved.
 */
interface AnswerValidationAdapter {
    data class AdapterOutcome(
        /** Payload to forward to the client. */
        val forwardBytes: ByteArray,
        /** True when the answer must not be cached. */
        val bypassCache: Boolean,
        /** Human-readable protocol tag for statistics. */
        val protocolTag: String,
        /** True when the resolver should treat this as a validated answer. */
        val validated: Boolean
    )

    /**
     * Applies validation to a raw upstream answer.
     *
     * @param answer raw bytes received from upstream
     * @param servFailBytes the pre-built SERVFAIL response for this query (built by the resolver,
     *        which owns the question section) so a rejection never needs to fabricate packets here
     */
    fun apply(
        answer: ByteArray,
        expectedTxId: Int,
        questionName: String,
        questionType: Int,
        servFailBytes: ByteArray,
        /**
         * QCLASS of the client's question. The question echo check is only meaningful when it
         * compares the class the client actually asked for; a hardcoded IN (1) fails every CH/HS
         * query (for example `TXT CH version.bind`) with a SERVFAIL that the upstream never sent.
         */
        questionClass: Int = 1,
        /**
         * The question name bytes from the CLIENT's original query, exactly as the client wrote
         * them. The resolver sends upstream a case-randomised copy (RFC draft "0x20") and the
         * upstream echoes that case, so a forwarded answer would carry a QNAME the client never
         * sent. Restoring these bytes keeps the answer byte-consistent with the question and stops
         * our randomisation leaking to local stub resolvers, which reject a mismatched question.
         * Null when unavailable, in which case the answer is forwarded untouched.
         */
        clientQuestionNameBytes: ByteArray? = null
    ): AdapterOutcome
}

/**
 * Default adapter: validate, and on rejection forward the pre-built SERVFAIL and refuse to cache.
 *
 * Two behaviours are deliberate and tested:
 *  - A rejected answer is **replaced**, never forwarded alongside a warning.
 *  - `ACCEPT_TRUNCATED_USE_TCP` is forwarded but flagged, because the resolver must retry over
 *    TCP; it must not cache a truncated payload.
 */
object StrictAnswerValidation : AnswerValidationAdapter {

    override fun apply(
        answer: ByteArray,
        expectedTxId: Int,
        questionName: String,
        questionType: Int,
        servFailBytes: ByteArray,
        questionClass: Int,
        clientQuestionNameBytes: ByteArray?
    ): AnswerValidationAdapter.AdapterOutcome {
        val result = DnsResponseValidator.validate(
            response = answer,
            expectedTxId = expectedTxId,
            questionName = questionName,
            questionType = questionType,
            questionClass = questionClass
        )
        val forward = restoreClientQuestionCase(answer, result, clientQuestionNameBytes)
        return when (result.verdict) {
            DnsResponseValidator.Verdict.ACCEPT ->
                AnswerValidationAdapter.AdapterOutcome(forward, bypassCache = false, protocolTag = "", validated = true)

            DnsResponseValidator.Verdict.ACCEPT_TRUNCATED_USE_TCP ->
                AnswerValidationAdapter.AdapterOutcome(forward, bypassCache = true, protocolTag = " (truncated, TCP retry)", validated = true)

            else ->
                AnswerValidationAdapter.AdapterOutcome(
                    forwardBytes = servFailBytes,
                    bypassCache = true,
                    protocolTag = "SERVFAIL (answer rejected: ${result.verdict.name})",
                    validated = false
                )
        }
    }

    /**
     * Puts the client's original question-name bytes back into an answer we are about to forward.
     *
     * The answer upstream echoed OUR randomisation, so without this the client receives a question
     * section it never sent. RFC 4343 says comparisons must be case-insensitive, but a strict stub
     * resolver (and some applications bundled with a pinned resolver) compare the QNAME bytes and
     * discard the answer as "not for this question". The length is checked first: if the echoed
     * name is a different length the packet is not one we can safely edit, so it is returned as-is.
     */
    private fun restoreClientQuestionCase(
        answer: ByteArray,
        result: DnsResponseValidator.ValidationResult,
        clientQuestionNameBytes: ByteArray?
    ): ByteArray {
        if (clientQuestionNameBytes == null || clientQuestionNameBytes.isEmpty()) return answer
        val at = result.questionNameOffset
        val len = result.questionNameLength
        if (at < 12 || len != clientQuestionNameBytes.size) return answer
        if (at + len > answer.size) return answer
        // Only rewrite when the bytes actually differ; avoids a needless copy on the hot path.
        var differs = false
        for (i in 0 until len) {
            if (answer[at + i] != clientQuestionNameBytes[i]) { differs = true; break }
        }
        if (!differs) return answer
        val copy = answer.copyOf()
        System.arraycopy(clientQuestionNameBytes, 0, copy, at, len)
        return copy
    }
}
