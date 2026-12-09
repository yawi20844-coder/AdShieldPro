package com.adshield.pro.core.dns

import java.util.Locale

/**
 * Detects hotel / airport / cafe "sign in to Wi-Fi" portals, and the common self-inflicted case
 * where our own blocklist breaks Android's connectivity probe (R20-07, EV-020).
 *
 * Both look the same from the user's seat - "Wi-Fi connected, no internet" - but the fix is
 * opposite: a real portal needs filtering paused briefly; a blocked probe needs the probe host
 * allowlisted. The detector distinguishes them from the probe answers, then only *suggests* the
 * action. Nothing here pauses or edits anything.
 */
object CaptivePortalDetector {

    /** OS/browser connectivity probes. Android, iOS, Windows, Firefox, Ubuntu. */
    private val PROBE_HOSTS = setOf(
        "connectivitycheck.gstatic.com",
        "connectivitycheck.android.com",
        "clients3.google.com",
        "captive.apple.com",
        "www.apple.com",
        "www.msftconnecttest.com",
        "www.msftncsi.com",
        "detectportal.firefox.com",
        "connectivity-check.ubuntu.com",
        "nmcheck.gstatic.com",
    )

    data class ProbeResult(
        val host: String,
        val rcode: Int,
        /** True when AdShield's own filter produced the negative answer. */
        val blockedByFilter: Boolean,
        val epochMs: Long,
    )

    data class Assessment(
        val captivePortalLikely: Boolean,
        val selfInflicted: Boolean,
        val action: String,
        val explanation: String,
        val probeHosts: List<String>,
        val confidence: String,
    )

    private const val WINDOW_MS = 5L * 60 * 1000
    private const val MIN_PROBES = 2

    fun assess(results: List<ProbeResult>, nowMs: Long): Assessment {
        val recent = results.filter {
            nowMs - it.epochMs in 0..WINDOW_MS && isProbe(it.host)
        }
        val failing = recent.filter { it.rcode != 0 }
        val distinct = failing.map { normalise(it.host) }.distinct()

        if (distinct.size < MIN_PROBES) {
            return Assessment(
                captivePortalLikely = false,
                selfInflicted = false,
                action = "none",
                explanation = "Connectivity probes are resolving normally.",
                probeHosts = distinct,
                confidence = "none",
            )
        }

        val blocked = failing.count { it.blockedByFilter }
        val selfInflicted = blocked > 0 && blocked >= failing.size / 2

        if (selfInflicted) {
            return Assessment(
                captivePortalLikely = false,
                selfInflicted = true,
                action = "allow_probe_hosts",
                explanation = "Android's own connectivity probe is being blocked by a filter list, " +
                    "so the system reports \"no internet\". Allowlisting the probe hosts fixes this " +
                    "without weakening ad blocking.",
                probeHosts = distinct.sorted(),
                confidence = if (blocked == failing.size) "high" else "medium",
            )
        }

        return Assessment(
            captivePortalLikely = true,
            selfInflicted = false,
            action = "pause_briefly",
            explanation = "Several connectivity probes failed with the upstream resolver answering " +
                "negatively. This is the signature of a Wi-Fi sign-in portal. Pause protection for " +
                "a few minutes, sign in, then resume.",
            probeHosts = distinct.sorted(),
            confidence = if (distinct.size >= 3) "high" else "medium",
        )
    }

    fun isProbe(host: String): Boolean = normalise(host) in PROBE_HOSTS

    private fun normalise(host: String): String = host.trim().trimEnd('.').lowercase(Locale.ROOT)
}
