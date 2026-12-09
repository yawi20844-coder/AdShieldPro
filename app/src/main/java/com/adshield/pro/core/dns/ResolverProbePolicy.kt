package com.adshield.pro.core.dns

import java.util.Locale

/**
 * Decides whether the tunnel may claim "protected" after a cold-start probe (R4-04, Round 4).
 *
 * Right now the VPN reports CONNECTED as soon as the TUN interface exists. On a network that
 * blocks the chosen resolver, that state is wrong: the tunnel is up and every lookup fails. The
 * honest model is a probe before the claim, with three outcomes - ready, degraded (slow but
 * working) and failed (do not claim protection, tell the user what to do).
 *
 * The policy is pure so the wording and thresholds are testable; the probe itself is the caller's.
 */
object ResolverProbePolicy {

    data class Attempt(
        val protocol: String,
        val success: Boolean,
        /** Wall-clock time of the attempt. Ignored when [success] is false. */
        val latencyMs: Int,
        /** Optional diagnostic detail (an exception class name, not a domain). */
        val failureDetail: String = "",
    )

    enum class State { UNDECIDED, READY, DEGRADED, FAILED }

    data class Verdict(
        val state: State,
        val claimedProtected: Boolean,
        val headline: String,
        val detail: String,
        val retryInSeconds: Int?,
    )

    /** Above this a working resolver is still reported as degraded, not healthy. */
    const val DEGRADED_LATENCY_MS = 1_500

    fun evaluate(attempts: List<Attempt>): Verdict {
        if (attempts.isEmpty()) {
            return Verdict(
                state = State.UNDECIDED,
                claimedProtected = false,
                headline = "Checking resolver",
                detail = "Protection is starting; no probe has completed yet.",
                retryInSeconds = null,
            )
        }
        val successes = attempts.filter { it.success }
        if (successes.isNotEmpty()) {
            val best = successes.minByOrNull { it.latencyMs }!!
            return if (best.latencyMs <= DEGRADED_LATENCY_MS) {
                Verdict(
                    state = State.READY,
                    claimedProtected = true,
                    headline = "Protection is running",
                    detail = String.format(
                        Locale.ROOT,
                        "%s answered in %d ms.",
                        best.protocol,
                        best.latencyMs,
                    ),
                    retryInSeconds = null,
                )
            } else {
                Verdict(
                    state = State.DEGRADED,
                    claimedProtected = true,
                    headline = "Protection is running slowly",
                    detail = String.format(
                        Locale.ROOT,
                        "%s answered in %d ms, which is slow enough to notice. Another provider may be faster.",
                        best.protocol,
                        best.latencyMs,
                    ),
                    retryInSeconds = 60,
                )
            }
        }

        val names = attempts.map { it.protocol }.distinct().joinToString(", ")
        val lastDetail = attempts.last().failureDetail.takeIf { it.isNotBlank() }
        return Verdict(
            state = State.FAILED,
            claimedProtected = false,
            headline = "Resolver unreachable",
            detail = buildString {
                append("$names did not answer the probe. ")
                if (lastDetail != null) append("Last error: $lastDetail. ")
                append("Switch resolver, or check whether this Wi-Fi blocks encrypted DNS.")
            },
            retryInSeconds = 15,
        )
    }
}
