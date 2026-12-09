package com.adshield.pro.core.dns

/**
 * Builds the cache key for a DNS answer (R4-02a, Round 4).
 *
 * The key has to encode *everything that would make two answers different*, and nothing that would
 * make identical answers separate. Two real defects come from getting this wrong:
 *
 *  - **Too narrow:** changing the resolver, or turning answer validation on, keeps serving answers
 *    that were fetched under a different guarantee - a validated-looking cache hit for an answer
 *    that was never validated.
 *  - **Too wide:** including a timestamp or the client's transaction ID makes the cache useless.
 *
 * Fields are length-prefixed, so a value containing the separator can never collide with a
 * different combination of values.
 */
object CacheKeyComposition {

    /** Identity of the upstream configuration, not of the question. */
    fun resolverIdentity(
        protocol: String,
        preset: String,
        dohUrl: String,
        dotHost: String,
        primaryIpv4: String,
        secondaryIpv4: String,
    ): String = buildString {
        appendField(protocol)
        appendField(preset)
        appendField(dohUrl)
        appendField(dotHost)
        appendField(primaryIpv4)
        appendField(secondaryIpv4)
    }

    /**
     * @param questionKey the query identity (qname + qtype + qclass), already normalised
     * @param validationArmed whether hostile-answer validation was on when the answer was fetched
     * @param ednsRequested whether the query advertised EDNS0; an upstream may answer differently
     */
    fun answerKey(
        resolverIdentity: String,
        questionKey: String,
        validationArmed: Boolean,
        ednsRequested: Boolean,
    ): String = buildString {
        appendField(resolverIdentity)
        appendField(questionKey)
        appendField(if (validationArmed) "v1" else "v0")
        appendField(if (ednsRequested) "e1" else "e0")
    }

    private fun StringBuilder.appendField(value: String) {
        append(value.length).append(':').append(value).append('|')
    }
}
