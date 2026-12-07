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
        servFailBytes: ByteArray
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
        servFailBytes: ByteArray
    ): AnswerValidationAdapter.AdapterOutcome {
        val result = DnsResponseValidator.validate(
            response = answer,
            expectedTxId = expectedTxId,
            questionName = questionName,
            questionType = questionType
        )
        return when (result.verdict) {
            DnsResponseValidator.Verdict.ACCEPT ->
                AnswerValidationAdapter.AdapterOutcome(answer, bypassCache = false, protocolTag = "", validated = true)

            DnsResponseValidator.Verdict.ACCEPT_TRUNCATED_USE_TCP ->
                AnswerValidationAdapter.AdapterOutcome(answer, bypassCache = true, protocolTag = " (truncated, TCP retry)", validated = true)

            else ->
                AnswerValidationAdapter.AdapterOutcome(
                    forwardBytes = servFailBytes,
                    bypassCache = true,
                    protocolTag = "SERVFAIL (answer rejected: ${result.verdict.name})",
                    validated = false
                )
        }
    }
}
