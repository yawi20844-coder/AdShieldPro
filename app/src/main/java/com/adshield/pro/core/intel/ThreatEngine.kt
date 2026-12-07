package com.adshield.pro.core.intel

import com.adshield.pro.core.evidence.ConfidenceBand
import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidenceMath
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource
import com.adshield.pro.core.evidence.Finding
import com.adshield.pro.core.evidence.RecommendedAction
import com.adshield.pro.core.evidence.Severity

/**
 * Unified local threat analysis for hosts and URLs.
 *
 * Evidence sources combined here (each labelled):
 *  - curated blocklist membership (bundled feed)                         OBSERVED
 *  - URL structure heuristics (UrlInspector)                            OBSERVED
 *  - typosquat / homoglyph similarity (TyposquatEngine)                 DERIVED
 *  - CNAME cloaking (CnameAnalyzer)                                     DERIVED
 *  - DNS anomaly leads (DnsAnomalyDetector)                             DERIVED
 *  - user allowlist (contradicting evidence)                            OBSERVED
 *
 * What this engine deliberately does NOT do:
 *  - It does not claim malware presence from a domain name alone.
 *  - It does not invent reputation when no feed data exists; absence of evidence stays
 *    absence of evidence (band UNKNOWN/INFORMATIONAL), never "clean".
 *  - It does not auto-block. It can recommend AUTO_BLOCK only when a curated feed hit is
 *    combined with independent corroboration, and the coordinator's deterministic gate
 *    still has final say.
 */
object ThreatEngine {

    data class Input(
        val host: String,
        val nowMs: Long,
        val curatedFeedHit: CuratedHit? = null,
        val feedSourceName: String = "",
        val inUserAllowlist: Boolean = false,
        val cname: CnameAnalyzer.Analysis? = null,
        val anomalyLeads: List<DnsAnomalyDetector.AnomalyReport> = emptyList(),
        val rawUrl: String? = null
    )

    data class CuratedHit(
        val category: String,
        val listName: String,
        val reliability: Double = EvidenceSource.BUNDLED_CURATED_FEED.reliability
    )

    fun analyze(input: Input): Finding {
        val host = DomainUtils.normalize(input.host)
        val evidence = ArrayList<EvidenceRecord>()

        if (input.curatedFeedHit != null) {
            evidence.add(
                EvidenceRecord(
                    kind = EvidenceKind.OBSERVED,
                    source = EvidenceSource.BUNDLED_CURATED_FEED,
                    summary = "Listed in ${input.curatedFeedHit.listName} as ${input.curatedFeedHit.category}",
                    detail = "'$host' matched a curated domain list. Curated lists are maintained by " +
                        "third parties; false positives happen. Review before permanent blocking.",
                    polarity = EvidencePolarity.SUPPORTS,
                    weight = 0.9,
                    observedAtMs = input.nowMs,
                    subject = host
                )
            )
        }

        val urlEvidence = input.rawUrl?.let { raw ->
            val parsed = UrlInspector.parse(raw)
            if (parsed.host.isNotEmpty() && parsed.host != host) {
                // The URL host takes precedence for structural analysis; keep both, labelled.
                listOf(
                    EvidenceRecord(
                        kind = EvidenceKind.OBSERVED,
                        source = EvidenceSource.URL_STRUCTURE_HEURISTIC,
                        summary = "URL host differs from analysed host",
                        detail = "URL '${raw.take(120)}' targets '${parsed.host}' rather than '$host'. Analysing the URL target.",
                        polarity = EvidencePolarity.NEUTRAL,
                        weight = 0.1,
                        observedAtMs = input.nowMs,
                        subject = host
                    )
                ) + UrlInspector.structuralEvidence(parsed, input.nowMs)
            } else {
                UrlInspector.structuralEvidence(parsed, input.nowMs)
            }
        }.orEmpty()
        evidence.addAll(urlEvidence)

        val targetHost = input.rawUrl?.let { UrlInspector.parse(it).host }?.takeIf { it.isNotEmpty() } ?: host
        val lookalikes = TyposquatEngine.analyze(targetHost)
        evidence.addAll(TyposquatEngine.toEvidence(lookalikes, targetHost, input.nowMs))
        // EV-011: the PH watchlist strengthens the verdict when the lure targets a brand
        // that is actively abused in the Philippines (loaded boundary-safely, default set
        // derived from UrlInspector.SENSITIVE_BRANDS).
        val phWatchLead = PhilippineThreatPack.lookalikeLead(targetHost)
        if (phWatchLead) {
            evidence += EvidenceRecord(
                kind = EvidenceKind.DERIVED,
                source = EvidenceSource.BUNDLED_CURATED_FEED,
                summary = "Lookalike of a Philippine-watchlist brand",
                detail = "'$targetHost' resembles a brand on the Philippine watchlist " +
                    "(derived from UrlInspector.SENSITIVE_BRANDS), a common local phishing target.",
                polarity = EvidencePolarity.SUPPORTS,
                weight = 0.7,
                observedAtMs = input.nowMs,
                subject = targetHost
            )
        }

        input.cname?.let { c ->
            if (c.leavesSite || c.vendor != null) {
                evidence.addAll(c.evidence)
            }
        }

        for (lead in input.anomalyLeads) {
            evidence.addAll(lead.evidence)
        }

        if (input.inUserAllowlist) {
            evidence.add(
                EvidenceRecord(
                    kind = EvidenceKind.OBSERVED,
                    source = EvidenceSource.USER_MAINTAINED_LIST,
                    summary = "Explicitly allowlisted by the user",
                    detail = "The user added '$host' to an allowlist. This contradicts automatic blocking.",
                    polarity = EvidencePolarity.CONTRADICTS,
                    weight = 0.9,
                    observedAtMs = input.nowMs,
                    subject = host
                )
            )
        }

        // Negative/corroboration evidence against over-claiming.
        val benignSignal = evidence.none { it.source == EvidenceSource.BUNDLED_CURATED_FEED } &&
            lookalikes.isEmpty() && !phWatchLead && urlEvidence.all { it.weight < 0.4 } && input.cname == null &&
            // A host with anomaly leads has an adverse signal by definition; telling the
            // operator "No adverse signal" next to a beacon lead is a flat contradiction.
            input.anomalyLeads.isEmpty()
        if (benignSignal && evidence.none { it.polarity == EvidencePolarity.NEUTRAL && it.weight > 0.3 }) {
            evidence.add(
                EvidenceRecord(
                    kind = EvidenceKind.OBSERVED,
                    source = EvidenceSource.DNS_OBSERVATION,
                    summary = "No adverse signal",
                    detail = "No curated-list match, structural lure pattern, brand lookalike or cloaking " +
                        "indicator was found. Absence of signal is NOT proof of safety.",
                    polarity = EvidencePolarity.CONTRADICTS,
                    weight = 0.3,
                    observedAtMs = input.nowMs,
                    subject = host
                )
            )
        }

        val confidence = EvidenceMath.combinedConfidence(evidence)
        val band = ConfidenceBand.fromScore(confidence)
        val severity = severityFor(evidence, confidence)
        val category = categorize(evidence)
        // AUTO_BLOCK requires INDEPENDENT CORROBORATION, as this engine's own contract states:
        // "a curated feed hit combined with independent corroboration". The previous rule asked
        // only whether a curated record was present, so one feed hit - which combines to HIGH on
        // its own - was enough to authorize an automatic block. It was single-source, not combined.
        //
        // Independent means a SUPPORTS record from a different source family (a URL structure
        // signal, a lookalike verdict, a cloaking relationship, an anomaly lead). Two records from
        // the same feed are not corroboration: a feed that lists a domain twice has still only
        // made one claim. Everything one step below still recommends a block, so the operator
        // keeps the decision.
        val corroboratingSources = evidence
            .filter { it.polarity == EvidencePolarity.SUPPORTS && it.source != EvidenceSource.BUNDLED_CURATED_FEED }
            .map { it.source }
            .distinct()
        val hasCuratedHit = evidence.any { it.source == EvidenceSource.BUNDLED_CURATED_FEED }
        val corroborated = corroboratingSources.isNotEmpty()
        val action = when {
            input.inUserAllowlist -> RecommendedAction.OBSERVE
            band == ConfidenceBand.HIGH || band == ConfidenceBand.CRITICAL ->
                if (hasCuratedHit && corroborated) RecommendedAction.AUTO_BLOCK
                else RecommendedAction.RECOMMEND_BLOCK
            band == ConfidenceBand.MEDIUM -> RecommendedAction.RECOMMEND_BLOCK
            else -> RecommendedAction.OBSERVE
        }

        val limitations = recommendedLimitations(input, lookalikes.isNotEmpty())

        return Finding(
            id = "THREAT:${input.nowMs}:$host",
            engineId = "SENTINEL",
            title = when (category) {
                ThreatCategory.PHISHING -> "Possible phishing / credential lure: $host"
                ThreatCategory.LOOKALIKE -> "Lookalike domain: $host"
                ThreatCategory.MALWARE -> "Curated malware feed match: $host"
                ThreatCategory.TRACKING -> "Tracking infrastructure: $host"
                ThreatCategory.ANOMALY -> "DNS anomaly lead: $host"
                ThreatCategory.NONE -> "No significant threat evidence: $host"
            },
            subject = host,
            severity = severity,
            evidence = evidence,
            recommendedAction = action,
            detectedAtMs = input.nowMs,
            limitations = limitations
        )
    }

    enum class ThreatCategory(val label: String) {
        MALWARE("Malware / botnet"),
        PHISHING("Phishing / fraud"),
        LOOKALIKE("Lookalike / impersonation"),
        TRACKING("Tracking / cloaking"),
        ANOMALY("Network anomaly"),
        NONE("No category")
    }

    private fun categorize(evidence: List<EvidenceRecord>): ThreatCategory = when {
        evidence.any { it.source == EvidenceSource.BUNDLED_CURATED_FEED && it.summary.lowercase().contains("malware") } ->
            ThreatCategory.MALWARE
        evidence.any { it.source == EvidenceSource.BUNDLED_CURATED_FEED && it.summary.lowercase().contains("phish") } ->
            ThreatCategory.PHISHING
        evidence.any { it.source == EvidenceSource.URL_STRUCTURE_HEURISTIC && it.weight >= 0.5 } ->
            ThreatCategory.PHISHING
        evidence.any { it.source == EvidenceSource.HOSTNAME_HEURISTIC } -> ThreatCategory.LOOKALIKE
        evidence.any { it.source == EvidenceSource.CNAME_RELATIONSHIP } -> ThreatCategory.TRACKING
        evidence.any { it.source == EvidenceSource.DNS_OBSERVATION && it.weight >= 0.45 } -> ThreatCategory.ANOMALY
        else -> ThreatCategory.NONE
    }

    private fun severityFor(evidence: List<EvidenceRecord>, confidence: Double): Severity {
        if (confidence == 0.0) return Severity.INFO
        val hasCurated = evidence.any { it.source == EvidenceSource.BUNDLED_CURATED_FEED }
        val hasStrongLure = evidence.any {
            it.source == EvidenceSource.URL_STRUCTURE_HEURISTIC && it.weight >= 0.6
        } || evidence.any { it.source == EvidenceSource.HOSTNAME_HEURISTIC && it.weight >= 0.7 }
        return when {
            confidence >= 0.9 && (hasCurated || hasStrongLure) -> Severity.CRITICAL
            confidence >= 0.75 -> Severity.HIGH
            confidence >= 0.55 -> Severity.MEDIUM
            confidence >= 0.3 -> Severity.LOW
            else -> Severity.INFO
        }
    }

    private fun recommendedLimitations(input: Input, lookalike: Boolean): String = buildString {
        if (input.curatedFeedHit == null) {
            append("No curated threat feed matched this host. ")
        } else {
            append("A curated feed match is a single third-party claim; automatic blocking also requires " +
                "an independent signal. ")
        }
        if (lookalike) {
            append("Lookalike detection is heuristic; verify the official domain before blocking. ")
        }
        if (input.rawUrl != null) {
            append("URL analysis is static and structural; it does not fetch or execute the page. ")
        }
        append("A domain name alone cannot prove malware or fraud.")
    }

    /**
     * Multi-signal scoring used by the UI risk meter. Returns 0..100 plus an explanation
     * map. Not used as a probability — callers calibrate before display as a percentage.
     */
    fun riskScore(finding: Finding): Pair<Int, Map<String, Int>> {
        val breakdown = LinkedHashMap<String, Int>()
        var score = 0.0
        for (e in finding.evidence) {
            if (e.polarity != EvidencePolarity.SUPPORTS) continue
            val points = (e.source.reliability * e.weight * 100.0).toInt()
            val key = "${e.source.id}:${e.summary}"
            breakdown[key] = (breakdown[key] ?: 0) + points
            score += points
        }
        // Diminishing returns: each additional signal counts for 70% of its points.
        val ordered = breakdown.values.sortedDescending()
        var effective = 0.0
        var factor = 1.0
        for (p in ordered) {
            effective += p * factor
            factor *= 0.7
        }
        val clamped = effective.coerceIn(0.0, 100.0).toInt()
        return clamped to breakdown
    }
}
