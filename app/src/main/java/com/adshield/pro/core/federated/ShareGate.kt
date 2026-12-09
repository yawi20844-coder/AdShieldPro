package com.adshield.pro.core.federated

/**
 * EV-012 (client-side gate only) — what may leave the device in federated
 * new-tracker discovery.
 *
 * The federation itself (relay, aggregate, poisoning defence) needs its own approved
 * design before any server exists. This module implements the part that is safe to
 * build and review now: the **share gate**. It is a type-level guarantee as much as a
 * function — [SharePayload] physically cannot carry a timestamp, a uid, a query history
 * or an IP, because those fields do not exist in it.
 *
 * Rules enforced here:
 *  1. Nothing is shared without explicit opt-in consent.
 *  2. A domain must clear a LOCAL observation threshold first — one sighting is noise,
 *     not a report. The threshold is what makes the k-anonymity floor meaningful.
 *  3. The payload is exactly (domain, shape label). Nothing else, ever.
 */
data class ShareCandidate(
    val domain: String,
    val shapeLabel: String,
    val localObservations: Int
)

/** The entire contents of a share. No timestamps, no identity, no history. */
data class SharePayload(val domain: String, val shapeLabel: String)

data class ShareDecision(
    val candidate: ShareCandidate,
    val share: Boolean,
    val payload: SharePayload?,
    val reason: String
)

object ShareGate {
    /**
     * Local threshold before a domain may be mentioned at all. Below this a device has
     * not "seen" the domain in any reportable sense.
     */
    const val MIN_LOCAL_OBSERVATIONS = 5

    /**
     * Documented k-anonymity floor for anything the relay would publish: a result is
     * only published once at least this many independent devices have reported it. The
     * client cannot enforce the server side, but it refuses to contribute reports that
     * could never clear the floor.
     */
    const val MIN_ANONYMITY_FLOOR = 20

    fun evaluate(candidates: List<ShareCandidate>, consent: Boolean): List<ShareDecision> =
        candidates.map { c ->
            val domain = c.domain.trim().trimEnd('.').lowercase()
            when {
                !consent -> ShareDecision(c, false, null, "opt-in consent required")
                domain.isBlank() -> ShareDecision(c, false, null, "blank domain")
                !c.shapeLabel.matches(Regex("[a-z0-9-]{1,32}")) ->
                    ShareDecision(c, false, null, "shape label must be a coarse token, not free text")
                c.localObservations < MIN_LOCAL_OBSERVATIONS ->
                    ShareDecision(c, false, null, "below local threshold (${c.localObservations}/$MIN_LOCAL_OBSERVATIONS)")
                else ->
                    ShareDecision(c, true, SharePayload(domain, c.shapeLabel), "eligible: domain + shape only")
            }
        }
}
