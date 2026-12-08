package com.adshield.pro.core.dns

/**
 * Governs what the VPN resolver is allowed to remember, and for how long.
 *
 * This exists because cache decisions are the most damaging thing a DNS forwarder can get wrong:
 *
 *  - Caching a SERVFAIL blackholes a domain for every app until it expires.
 *  - Caching a truncated answer replays a half-answer that the client must have retried over TCP.
 *  - Lowering the remaining lifetime of an already-cached, better answer makes responses *worse*
 *    simply because the user asked the same question twice.
 *  - Trusting a single record's TTL over the whole answer set serves stale data for as long as the
 *    longest record lives.
 *
 * Kept free of Android types so the rules can be executed on the JVM. The resolver passes in what
 * it measured; this object decides. No I/O, no clocks, no randomness: the same inputs always give
 * the same verdict.
 */
object DnsCachePolicy {

    /** Never serve an answer for less than this: protects against 0-second churn records. */
    const val MIN_TTL_SECONDS = 15
    /** Hard ceiling so a hostile 7-day TTL cannot pin a stale answer in memory. */
    const val MAX_TTL_SECONDS = 1800
    /** Negative answers (NXDOMAIN / no data) are legitimate to cache, but briefly. */
    const val NEGATIVE_MAX_TTL_SECONDS = 300
    /** Used when the packet is well-formed but carries no usable TTL. */
    const val FALLBACK_TTL_SECONDS = 60

    /** RCODEs that describe a transient or protocol failure, never a domain's real state. */
    private val NON_CACHEABLE_RCODES = setOf(
        1,  // FORMERR
        2,  // SERVFAIL
        4,  // NOTIMP
        5,  // REFUSED
        6,  // YXDOMAIN
        7,  // YXRRSET
        8,  // NXRRSET
        9,  // NOTAUTH
        10, // NOTZONE
        16, // BADVERS / BADSIG (extended: header nibble 0, so it used to look like NOERROR)
        17, // BADKEY
        18, // BADTIME
        19, // BADMODE
        20, // BADNAME
        21, // BADALG
        22, // BADTRUNC
        23, // BADCOOKIE
    )

    /**
     * Only these RCODEs describe a domain's real, stable state and may be kept.
     *
     * This is an allowlist on purpose. The previous code was the other way round - a short list of
     * known failures, with everything else cached as a negative answer - which meant any RCODE it
     * had not anticipated was stored. That is how an extended-RCODE failure (BADVERS = 16) could be
     * mistaken for a NOERROR answer and replayed from cache. An unrecognised RCODE is now treated
     * as "I do not know what this means", which must never be pinned to a domain name.
     */
    private val CACHEABLE_RCODES = setOf(
        0, // NOERROR  - a real answer
        3, // NXDOMAIN - the name does not exist (faithfully negative)
    )

    data class Decision(
        /** True when the bytes may be stored at all. */
        val cache: Boolean,
        /** Lifetime to store, already clamped. Meaningless when [cache] is false. */
        val ttlSeconds: Int,
        /** Why, in terms the UI may print verbatim. */
        val reason: String
    )

    /**
     * @param responseSize byte length of the answer we would store
     * @param rcode RCODE from the answer header
     * @param isTruncated true when TC=1, i.e. the client must retry over TCP
     * @param minAnswerTtlSeconds the *smallest* TTL across the answer set, or null when absent
     * @param existingRemainingTtlSeconds remaining lifetime of an entry already in the cache, or
     *        null when this domain/type is not cached
     */
    fun decide(
        responseSize: Int,
        rcode: Int,
        isTruncated: Boolean,
        minAnswerTtlSeconds: Int?,
        existingRemainingTtlSeconds: Int? = null
    ): Decision {
        if (responseSize < 12) {
            return Decision(false, 0, "not cached: answer is shorter than a DNS header")
        }
        if (isTruncated) {
            return Decision(false, 0, "not cached: truncated answer must be retried over TCP")
        }
        if (rcode in NON_CACHEABLE_RCODES) {
            return Decision(false, 0, "not cached: RCODE $rcode is a transient failure")
        }
        // Unknown RCODE, including every extended (12-bit) code: never cache what we cannot name.
        if (rcode !in CACHEABLE_RCODES) {
            return Decision(false, 0, "not cached: RCODE $rcode is not a cacheable answer state")
        }

        val negative = rcode != 0

        // RFC 2181 section 8: a TTL of 0 means the record is valid for this transaction ONLY and
        // must not be cached at all. Failover and load-balancing DNS deliberately use TTL 0 to
        // keep the answer set moving, and a zero-downtime cutover relies on it. Clamping 0 up to
        // MIN_TTL_SECONDS (which this code did) pins that answer for 15 seconds and serves a
        // stale address the operator explicitly asked us not to keep - the client keeps hitting a
        // machine that was moved out of rotation.
        //
        // A null TTL is different: that means the packet was well-formed but we could not read a
        // lifetime out of it, so the fallback below applies.
        if (minAnswerTtlSeconds != null && minAnswerTtlSeconds <= 0) {
            return Decision(
                cache = false,
                ttlSeconds = 0,
                reason = "not cached: record TTL is 0 (valid for this transaction only, RFC 2181)"
            )
        }

        val ceiling = if (negative) NEGATIVE_MAX_TTL_SECONDS else MAX_TTL_SECONDS
        val floor = MIN_TTL_SECONDS
        val raw = minAnswerTtlSeconds ?: FALLBACK_TTL_SECONDS
        val clamped = raw.coerceIn(floor, ceiling)

        // Never make a cached, longer-lived answer worse by overwriting it with a shorter one.
        // The entry already present was validated when it was stored, so keeping the longer
        // lifetime is not a downgrade in trust.
        if (existingRemainingTtlSeconds != null && existingRemainingTtlSeconds > clamped) {
            return Decision(
                cache = false,
                ttlSeconds = existingRemainingTtlSeconds,
                reason = "keeping cached answer: ${existingRemainingTtlSeconds}s remaining beats ${clamped}s"
            )
        }

        val kind = if (negative) "negative" else "positive"
        return Decision(true, clamped, "caching $kind answer for ${clamped}s")
    }
}
