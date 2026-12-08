package com.adshield.pro.core.intel

import com.adshield.pro.core.util.NumFormat.fixed

import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource

/**
 * Local DNS anomaly analysis. Pure functions over an event window — no I/O, no threads —
 * so the full detector is unit-testable and cheap enough to run on a scheduled worker
 * (never per packet).
 *
 * Detectors and their honest limits:
 *  D1 Beaconing      periodic queries to one name with low jitter. A real beacon detector
 *                    needs minutes-to-hours of data; with <8 observations we refuse to
 *                    claim anything and return no evidence.
 *  D2 Tunneling      synthesized query names: high-entropy labels, long labels, TXT/NULL
 *                    types, high query rate to one site. Shared CDNs legitimately produce
 *                    entropy, which is why a CDN/known-infrastructure exemption list is
 *                    mandatory and why this is reported as a *lead*, not a verdict.
 *  D3 NXDOMAIN burst high failure rate to many random names under one site = DGA or
 *                    blocked-first browsing. Both happen; we report the pattern, not intent.
 *  D4 Volume spike   one site suddenly dominating the window vs a rolling baseline.
 *  D5 Rebinding      public name answered with a private address (needs resolver answers).
 *  D6 Burst to one   many clients/queries to a young domain (typosquat drop campaigns).
 */
object DnsAnomalyDetector {

    data class DnsEvent(
        val timestampMs: Long,
        val host: String,
        val qType: String = "A",
        val rcode: Int? = null,
        val answerAddresses: List<String> = emptyList(),
        /** Optional app attribution for local correlation; never sent off-device. */
        val appPackage: String? = null,
        /** Optional stable client identifier used by D6 when attribution is available. */
        val clientId: String? = null,
        /** Domain age in days when supplied by a threat-intel source; null means unknown. */
        val domainAgeDays: Double? = null
    )

    data class DetectorConfig(
        val minimumObservationsForBeaconing: Int = 8,
        val jitterThreshold: Double = 0.15,
        val entropyThreshold: Double = 3.4,
        val longLabelThreshold: Int = 37,
        val tunnelingRatePerMinute: Double = 20.0,
        val nxdomainThreshold: Double = 0.6,
        val volumeSpikeFactor: Double = 4.0,
        val youngDomainBurstMinimumQueries: Int = 20,
        val youngDomainBurstWindowMs: Long = 60_000L,
        val youngDomainMaximumAgeDays: Double = 30.0
    )

    data class AnomalyReport(
        val detector: String,
        val subject: String,
        val evidence: List<EvidenceRecord>,
        val metrics: Map<String, String>
    )

    /** Shannon entropy in bits per character of a string. */
    fun shannonEntropy(text: String): Double {
        if (text.isEmpty()) return 0.0
        val counts = HashMap<Char, Int>()
        for (c in text) counts[c] = (counts[c] ?: 0) + 1
        val n = text.length.toDouble()
        var entropy = 0.0
        for (v in counts.values) {
            val p = v / n
            entropy -= p * (kotlin.math.ln(p) / kotlin.math.ln(2.0))
        }
        return entropy
    }

    /** Longest label of the subdomain portion (the part that tunnels encode data into). */
    fun longestSubdomainLabel(host: String): String {
        val labels = DomainUtils.subdomainLabels(host)
        return labels.maxByOrNull { it.length } ?: ""
    }

    fun analyze(
        events: List<DnsEvent>,
        nowMs: Long,
        config: DetectorConfig = DetectorConfig(),
        cdnSuffixes: Set<String> = DEFAULT_INFRASTRUCTURE_SUFFIXES
    ): List<AnomalyReport> {
        if (events.isEmpty()) return emptyList()
        val reports = ArrayList<AnomalyReport>()

        // Suffix matching must respect a LABEL BOUNDARY. A bare endsWith() means the attacker
        // chooses whether their domain is analysed: "evilcloudfront.net" and "notcloudflare.com"
        // are ordinary registrations that merely END with a CDN's registrable name, and each one
        // silenced every detector for itself. Measured before this fix: a perfect 60-second
        // beacon to "evilcloudfront.net" produced zero anomaly reports.
        //
        // A host is infrastructure when it IS the CDN's registrable domain or a true subdomain
        // of it ("x.cloudfront.net"), never when it happens to end with those characters.
        fun isInfrastructure(host: String): Boolean {
            val h = DomainUtils.normalize(host)
            if (h.isEmpty()) return false
            return cdnSuffixes.any { suffix ->
                val s = DomainUtils.normalize(suffix)
                s.isNotEmpty() && (h == s || h.endsWith(".$s"))
            }
        }

        val bySite: Map<String, List<DnsEvent>> = events.groupBy { DomainUtils.registrableDomain(it.host) }
        val byHost: Map<String, List<DnsEvent>> = events.groupBy { it.host }

        for ((site, siteEvents) in bySite) {
            if (site.isEmpty() || DomainUtils.isIpLiteral(site) || isInfrastructure(site)) continue

            // D1 Beaconing: interval stability on the exact same name.
            val byHost = siteEvents.groupBy { it.host }
            for ((host, hostEvents) in byHost) {
                if (hostEvents.size >= config.minimumObservationsForBeaconing) {
                    val sorted = hostEvents.map { it.timestampMs }.sorted()
                    val intervals = sorted.zipWithNext { a, b -> (b - a).toDouble() }
                        .filter { it > 0 }
                    if (intervals.size >= 7) {
                        val mean = intervals.average()
                        val variance = intervals.sumOf { (it - mean) * (it - mean) } / intervals.size
                        val stdDev = kotlin.math.sqrt(variance)
                        val jitter = if (mean > 0) stdDev / mean else Double.MAX_VALUE
                        if (mean in 5_000.0..3_600_000.0 && jitter <= config.jitterThreshold) {
                            reports.add(
                                AnomalyReport(
                                    detector = "D1-REGULAR-INTERVAL",
                                    subject = host,
                                    evidence = listOf(
                                        EvidenceRecord(
                                            EvidenceKind.DERIVED,
                                            EvidenceSource.DNS_OBSERVATION,
                                            "Regular-interval queries (beaconing pattern)",
                                            "$host was queried ${hostEvents.size} times with mean interval " +
                                                "${mean.toLong()} ms and jitter ${fixed(jitter * 100, 1)}% " +
                                                "(threshold ${(config.jitterThreshold * 100).toInt()}%). " +
                                                "Periodic check-ins are used by both legitimate telemetry and malware C2; " +
                                                "this is a lead, not proof of compromise.",
                                            0.0.let { EvidencePolarity.SUPPORTS },
                                            weight = 0.55,
                                            observedAtMs = nowMs,
                                            subject = host
                                        )
                                    ),
                                    metrics = mapOf(
                                        "samples" to hostEvents.size.toString(),
                                        "meanIntervalMs" to mean.toLong().toString(),
                                        "jitterPct" to fixed(jitter * 100, 1)
                                    )
                                )
                            )
                        }
                    }
                }
            }

            // D2 Tunneling: entropy + length + type + rate. Scans every query under the site
            // (not just one hostname), because tunnels rotate the leftmost label each query.
            val longLabels = siteEvents.count { longestSubdomainLabel(it.host).length >= config.longLabelThreshold }
            val txtRate = siteEvents.count { it.qType.uppercase() in setOf("TXT", "NULL", "CNAME") }
            val entropyHosts = siteEvents.map { it.host }.distinct()
                .filter { shannonEntropy(DomainUtils.subdomainLabels(it).joinToString("")) >= config.entropyThreshold }
            val windowMinutes = ((siteEvents.maxOf { it.timestampMs } - siteEvents.minOf { it.timestampMs }) / 60_000.0)
                .coerceAtLeast(1.0)
            val rate = siteEvents.size / windowMinutes
            if (longLabels >= 3 || (entropyHosts.size >= 3 && txtRate > 0) || rate >= config.tunnelingRatePerMinute) {
                // Each reason must restate a condition that actually holds. The old code listed
                // "high-entropy subdomains" whenever ANY existed - even when the report fired for
                // a different reason - and listed TXT traffic whenever a single TXT query was seen,
                // even though the TXT condition also requires three distinct high-entropy names.
                // The user reads these lines as the evidence for the verdict; a list that includes
                // a condition the data does not satisfy is a fabricated finding.
                val reasons = ArrayList<String>()
                if (longLabels >= 3) reasons.add("$longLabels queries with labels ≥ ${config.longLabelThreshold} chars")
                val entropyAndTxt = entropyHosts.size >= 3 && txtRate > 0
                if (entropyHosts.isNotEmpty()) {
                    reasons.add(
                        "high-entropy subdomains (e.g. '${entropyHosts.first()}')" +
                            (if (entropyAndTxt) "" else " [corroborating signal, below the 3-name threshold]")
                    )
                }
                if (txtRate > 0) {
                    reasons.add(
                        "$txtRate TXT/NULL/CNAME queries" +
                            (if (entropyAndTxt) "" else " [observed, not itself a trigger at this entropy]")
                    )
                }
                if (rate >= config.tunnelingRatePerMinute) reasons.add("rate ${fixed(rate, 1)} queries/min to one site")
                reports.add(
                    AnomalyReport(
                        detector = "D2-TUNNELING-INDICATORS",
                        subject = site,
                        evidence = listOf(
                            EvidenceRecord(
                                EvidenceKind.DERIVED,
                                EvidenceSource.DNS_OBSERVATION,
                                "DNS tunneling indicators",
                                reasons.joinToString("; ") + ". Tunnel detection is probabilistic: " +
                                    "CDNs and some apps legitimately encode data in subdomains. " +
                                    "Requires corroboration before action.",
                                EvidencePolarity.SUPPORTS,
                                weight = 0.5,
                                observedAtMs = nowMs,
                                subject = site
                            )
                        ),
                        metrics = mapOf(
                            "queries" to siteEvents.size.toString(),
                            "ratePerMinute" to fixed(rate, 1),
                            "maxEntropy" to fixed(entropyHosts.maxOfOrNull { shannonEntropy(it) } ?: 0.0, 1)
                        )
                    )
                )
            }

            // D3 NXDOMAIN burst (DGA candidate).
            val withRcode = siteEvents.filter { it.rcode != null }
            if (withRcode.size >= 10) {
                val nx = withRcode.count { it.rcode == 3 }
                val ratio = nx.toDouble() / withRcode.size
                if (ratio >= config.nxdomainThreshold) {
                    reports.add(
                        AnomalyReport(
                            detector = "D3-NXDOMAIN-BURST",
                            subject = site,
                            evidence = listOf(
                                EvidenceRecord(
                                    EvidenceKind.DERIVED,
                                    EvidenceSource.DNS_OBSERVATION,
                                    "High NXDOMAIN rate under one site",
                                    "${(ratio * 100).toInt()}% of ${withRcode.size} resolved queries under '$site' " +
                                        "returned NXDOMAIN. Consistent with DGA families or stale app endpoints; " +
                                        "cannot distinguish without further evidence.",
                                    EvidencePolarity.SUPPORTS,
                                    weight = 0.45,
                                    observedAtMs = nowMs,
                                    subject = site
                                )
                            ),
                            metrics = mapOf("nxdomainRatio" to fixed(ratio, 1))
                        )
                    )
                }
            }

            // D5 Rebinding (only when resolver answers are present).
            for (e in siteEvents) {
                val privateAnswer = e.answerAddresses.firstOrNull { addr ->
                    com.adshield.pro.core.dns.DnsResponseValidator.isPrivateIpv4(addr) ||
                        com.adshield.pro.core.dns.DnsResponseValidator.isPrivateIpv6(addr)
                }
                if (privateAnswer != null && DomainUtils.isValidHostname(e.host)) {
                    reports.add(
                        AnomalyReport(
                            detector = "D5-DNS-REBINDING",
                            subject = e.host,
                            evidence = listOf(
                                EvidenceRecord(
                                    EvidenceKind.OBSERVED,
                                    EvidenceSource.DNS_OBSERVATION,
                                    "Public name resolved to a private address",
                                    "'${e.host}' resolved to $privateAnswer. Rebinding services and some " +
                                        "router/UIs do this intentionally; treat as a lead and verify " +
                                        "against the domain's normal answer before acting.",
                                    EvidencePolarity.SUPPORTS,
                                    weight = 0.6,
                                    observedAtMs = nowMs,
                                    subject = e.host
                                )
                            ),
                            metrics = mapOf("answer" to privateAnswer)
                        )
                    )
                }
            }
        }

            // D6 Burst to a young domain. Domain age must be supplied by a threat-intel
            // source; without it the detector refuses to call a domain "young".
            for ((host, hostEvents) in byHost) {
                val youngestAgeDays = hostEvents.mapNotNull { it.domainAgeDays }
                    .filter { it.isFinite() && it >= 0.0 }
                    .minOrNull() ?: continue
                if (youngestAgeDays > config.youngDomainMaximumAgeDays) continue

                val sorted = hostEvents.sortedBy { it.timestampMs }
                val windowMs = config.youngDomainBurstWindowMs.coerceAtLeast(1L)
                var left = 0
                var bestCount = 0
                var bestLeft = 0
                var bestRight = -1
                for (right in sorted.indices) {
                    while (sorted[right].timestampMs - sorted[left].timestampMs > windowMs) left++
                    val count = right - left + 1
                    if (count > bestCount) {
                        bestCount = count
                        bestLeft = left
                        bestRight = right
                    }
                }
                val minimumQueries = config.youngDomainBurstMinimumQueries.coerceAtLeast(1)
                if (bestCount < minimumQueries) continue

                val burstEvents = sorted.subList(bestLeft, bestRight + 1)
                val clientCount = burstEvents.mapNotNull { it.clientId?.takeIf(String::isNotBlank) }
                    .distinct().size
                val clientDetail = if (clientCount > 0) {
                    "$clientCount distinct client identifier(s)"
                } else {
                    "client attribution unavailable"
                }
                reports.add(
                    AnomalyReport(
                        detector = "D6-YOUNG-DOMAIN-BURST",
                        subject = host,
                        evidence = listOf(
                            EvidenceRecord(
                                EvidenceKind.DERIVED,
                                EvidenceSource.DNS_OBSERVATION,
                                "Burst of queries to a young domain",
                                "$bestCount queries to '$host' arrived within ${windowMs} ms; " +
                                    "reported domain age is ${"%.1f".format(youngestAgeDays)} day(s), with " +
                                    "$clientDetail. New domains are also registered for legitimate launches, " +
                                    "so this is a lead that requires corroboration.",
                                EvidencePolarity.SUPPORTS,
                                weight = 0.45,
                                observedAtMs = nowMs,
                                subject = host
                            )
                        ),
                        metrics = mapOf(
                            "queries" to bestCount.toString(),
                            "clients" to clientCount.toString(),
                            "domainAgeDays" to "%.1f".format(youngestAgeDays),
                            "windowMs" to windowMs.toString()
                        )
                    )
                )
            }

        // D4 Volume spike vs baseline is computed by the caller with a rolling window.
        return reports
    }

    /**
     * D4: compares the current window against a caller-provided baseline. Kept separate so
     * throughput accounting stays in exactly one place.
     */
    fun detectVolumeSpike(
        site: String,
        currentWindowCount: Int,
        baselinePerWindow: Double,
        nowMs: Long,
        factor: Double = 4.0
    ): AnomalyReport? {
        if (baselinePerWindow <= 0.5 || currentWindowCount < 10) return null
        val ratio = currentWindowCount / baselinePerWindow
        if (ratio < factor) return null
        return AnomalyReport(
            detector = "D4-VOLUME-SPIKE",
            subject = site,
            evidence = listOf(
                EvidenceRecord(
                    EvidenceKind.DERIVED,
                    EvidenceSource.HISTORICAL_PATTERN,
                    "Query volume spike",
                    "'$site' produced $currentWindowCount queries this window vs a baseline of " +
                        "${fixed(baselinePerWindow, 1)} (${fixed(ratio, 1)}×). " +
                        "Spikes can be updates, retries after an outage, or abuse.",
                    EvidencePolarity.SUPPORTS,
                    weight = 0.4,
                    observedAtMs = nowMs,
                    subject = site
                )
            ),
            metrics = mapOf("ratio" to fixed(ratio, 1))
        )
    }

    /**
     * Infrastructure that legitimately produces high-entropy subdomains. Exempting these is
     * what separates a usable detector from one that flags every video stream on the planet.
     */
    val DEFAULT_INFRASTRUCTURE_SUFFIXES: Set<String> = setOf(
        "googlevideo.com", "gstatic.com", "googleusercontent.com", "ytimg.com", "ggpht.com",
        "fbcdn.net", "cdninstagram.com", "whatsapp.net", "akamaihd.net", "akamaized.net",
        "cloudfront.net", "fastly.net", "cloudflare.com", "cloudflare-dns.com", "jsdelivr.net",
        "amazonaws.com", "azureedge.net", "azure.com", "trafficmanager.net", "googleapis.com",
        "tiktokcdn.com", "tiktokv.com", "ttwstatic.com", "musical.ly", "byteoversea.com",
        "twitch.tv", "ttvnw.net", "xhcdn.com", "steamcontent.com", "steampowered.com",
        "nflxvideo.net", "nflximg.net", "nflxso.net", "disney-plus.net", "dssott.com"
    )
}
