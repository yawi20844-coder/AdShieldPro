package com.adshield.pro.core.intel

import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource
import com.adshield.pro.core.util.ByteFormat

/**
 * CNAME chain analysis: cloaking, redirect chains and relationship extraction.
 *
 * CNAME cloaking is the practice of pointing a first-party subdomain (analytics.brand.com)
 * at a third-party tracker (vendor.tracker.net) so that cookie-blocking heuristics that
 * only look at the hostname see a first-party request. DNS filtering *can* see this,
 * which is one of the few privacy wins a DNS layer genuinely owns.
 *
 * The analyzer reports:
 *  - which chain crosses from the site's registrable domain to a third party (cloaking)
 *  - the final endpoint and its vendor (via known tracker corpus)
 *  - chain length > 3 as a redirect/alias-complexity signal
 *  - relationships for the NEXUS graph (site -> alias -> vendor, with evidence IDs)
 */
object CnameAnalyzer {

    data class ChainObservation(
        val queriedHost: String,
        val observedAtMs: Long,
        /** Ordered: first alias after the queried name, then further aliases. */
        val chain: List<String>
    )

    data class Analysis(
        val queriedHost: String,
        val chain: List<String>,
        val siteDomain: String,
        val leavesSite: Boolean,
        val finalHost: String,
        val vendor: String?,
        val crossingIndex: Int,
        val evidence: List<EvidenceRecord>,
        val relationships: List<Relationship>
    )

    data class Relationship(
        val from: String,
        val to: String,
        val kind: RelationshipKind,
        val evidenceId: String,
        val observedAtMs: Long
    )

    enum class RelationshipKind(val label: String) {
        CNAME_ALIAS("CNAME alias"),
        CLOCKED_THIRD_PARTY("CNAME cloaking to third party"),
        PARENT_DOMAIN("Parent domain"),
        RELATED_INFRASTRUCTURE("Shared infrastructure")
    }

    /** Known third-party tracker/analytics vendor suffixes for attribution. */
    val TRACKER_VENDORS: Map<String, String> = mapOf(
        "adobedtm.com" to "Adobe Experience Cloud",
        "omtrdc.net" to "Adobe Analytics",
        "demdex.net" to "Adobe Audience Manager",
        "2o7.net" to "Adobe Analytics (legacy)",
        "everesttech.net" to "Adobe Advertising",
        "krxd.net" to "Salesforce/Krux",
        "exacttarget.com" to "Salesforce Marketing Cloud",
        "salesforce.com" to "Salesforce",
        "hubspot.com" to "HubSpot",
        "hs-scripts.com" to "HubSpot",
        "marketo.net" to "Adobe Marketo",
        "mktoresp.com" to "Adobe Marketo",
        "eloqua.com" to "Oracle Eloqua",
        "atgsvcs.com" to "Oracle/AT&T (legacy)",
        "tealiumiq.com" to "Tealium",
        "segment.io" to "Twilio Segment",
        "segment.com" to "Twilio Segment",
        "amplitude.com" to "Amplitude",
        "mixpanel.com" to "Mixpanel",
        "heapanalytics.com" to "Heap",
        "fullstory.com" to "FullStory",
        "hotjar.com" to "Hotjar",
        "hotjar.io" to "Hotjar",
        "newrelic.com" to "New Relic",
        "nr-data.net" to "New Relic",
        "datadoghq.com" to "Datadog",
        "browser-intake-datadoghq.com" to "Datadog RUM",
        "sentry.io" to "Sentry",
        "bugsnag.com" to "Bugsnag",
        "optimizely.com" to "Optimizely",
        "vwo.com" to "VWO",
        "abtasty.com" to "AB Tasty",
        "quantserve.com" to "Quantcast",
        "quantcount.com" to "Quantcast",
        "scorecardresearch.com" to "Comscore",
        "comscore.com" to "Comscore",
        "nielsen.com" to "Nielsen",
        "imrworldwide.com" to "Nielsen",
        "chartbeat.com" to "Chartbeat",
        "parsely.com" to "Parse.ly",
        "crwdcntrl.net" to "Lotame",
        "adnxs.com" to "Xandr/AppNexus",
        "adsrvr.org" to "The Trade Desk",
        "rubiconproject.com" to "Magnite",
        "pubmatic.com" to "PubMatic",
        "openx.net" to "OpenX",
        "casalemedia.com" to "Index Exchange",
        "criteo.com" to "Criteo",
        "criteo.net" to "Criteo",
        "taboola.com" to "Taboola",
        "outbrain.com" to "Outbrain",
        "moatads.com" to "Oracle Moat",
        "doubleclick.net" to "Google Marketing Platform",
        "googlesyndication.com" to "Google AdSense",
        "googleadservices.com" to "Google Ads",
        "googletagmanager.com" to "Google Tag Manager",
        "google-analytics.com" to "Google Analytics",
        "analytics.google.com" to "Google Analytics",
        "facebook.net" to "Meta Pixel",
        "connect.facebook.net" to "Meta Pixel",
        "bat.bing.com" to "Microsoft Ads",
        "clarity.ms" to "Microsoft Clarity",
        "ads.linkedin.com" to "LinkedIn Ads",
        "tiktok.com" to "TikTok",
        "analytics.tiktok.com" to "TikTok Analytics",
        "branch.io" to "Branch",
        "appsflyer.com" to "AppsFlyer",
        "adjust.com" to "Adjust",
        "kochava.com" to "Kochava",
        "singular.net" to "Singular",
        "amplitude.com" to "Amplitude",
        "tune.com" to "TUNE/HasOffers",
        "admob.com" to "Google AdMob",
        "unityads.unity3d.com" to "Unity Ads",
        "applovin.com" to "AppLovin",
        "ironsrc.com" to "ironSource",
        "vungle.com" to "Vungle",
        "chartboost.com" to "Chartboost",
        "fyber.com" to "Fyber",
        "adcolony.com" to "AdColony",
        "mopub.com" to "MoPub (sunset)",
        "adtelligent.com" to "Adtelligent",
        "smartadserver.com" to "Equativ",
        "sharethrough.com" to "Sharethrough",
        "teads.tv" to "Teads",
        "spotxchange.com" to "SpotX/Magnite",
        "smaato.net" to "Smaato",
        "inmobi.com" to "InMobi",
        "mintegral.com" to "Mintegral",
        "pangle.io" to "ByteDance Pangle",
        "adpushup.com" to "AdPushup",
        "ezoic.net" to "Ezoic",
        "mediavine.com" to "Mediavine",
        "adthrive.com" to "AdThrive",
        "playwire.com" to "Playwire"
    )

    fun vendorFor(host: String): String? {
        val h = DomainUtils.normalize(host)
        return TRACKER_VENDORS.entries
            .filter { h == it.key || h.endsWith(".${it.key}") }
            .maxByOrNull { it.key.length }
            ?.value
    }

    fun analyze(observation: ChainObservation): Analysis? {
        if (observation.chain.isEmpty()) return null
        val queried = DomainUtils.normalize(observation.queriedHost)
        val site = DomainUtils.registrableDomain(queried)
        val evidence = ArrayList<EvidenceRecord>()
        val relationships = ArrayList<Relationship>()

        val full = listOf(queried) + observation.chain.map { DomainUtils.normalize(it) }
        var crossingIndex = -1
        for (i in 1 until full.size) {
            val prevSite = DomainUtils.registrableDomain(full[i - 1])
            val currentSite = DomainUtils.registrableDomain(full[i])
            if (currentSite != prevSite && currentSite != site) {
                crossingIndex = i
                evidence.add(
                    EvidenceRecord(
                        kind = EvidenceKind.OBSERVED,
                        source = EvidenceSource.CNAME_RELATIONSHIP,
                        summary = "CNAME crosses to third party",
                        detail = "'${full[i - 1]}' is a CNAME for '${full[i]}' " +
                            "(third-party registrable domain '$currentSite' under site '$site').",
                        polarity = EvidencePolarity.SUPPORTS,
                        weight = 0.6,
                        observedAtMs = observation.observedAtMs,
                        subject = queried
                    )
                )
                if (i > 1 || DomainUtils.subdomainLabels(queried).isNotEmpty()) {
                    // First-party hostname pointing outside its own site = classic cloaking.
                    evidence.add(
                        EvidenceRecord(
                            kind = EvidenceKind.DERIVED,
                            source = EvidenceSource.CNAME_RELATIONSHIP,
                            summary = "CNAME cloaking pattern",
                            detail = "First-party-looking hostname '$queried' resolves to third-party " +
                                "'${full[i]}'. Hostname-only privacy controls would treat the request as first-party.",
                            polarity = EvidencePolarity.SUPPORTS,
                            weight = 0.7,
                            observedAtMs = observation.observedAtMs,
                            subject = queried
                        )
                    )
                }
                break
            }
        }

        val finalHost = full.last()
        val vendor = vendorFor(finalHost) ?: full.drop(1).firstNotNullOfOrNull { vendorFor(it) }

        if (observation.chain.size >= 3) {
            evidence.add(
                EvidenceRecord(
                    kind = EvidenceKind.OBSERVED,
                    source = EvidenceSource.CNAME_RELATIONSHIP,
                    summary = "Long CNAME chain",
                    detail = "Chain length ${observation.chain.size}: " +
                        full.joinToString(" → ").take(300),
                    polarity = EvidencePolarity.NEUTRAL,
                    weight = 0.2,
                    observedAtMs = observation.observedAtMs,
                    subject = queried
                )
            )
        }

        val evidenceId = evidence.firstOrNull()?.id ?: ByteFormat.shortFingerprint("cname:$queried")
        for (i in 1 until full.size) {
            relationships.add(
                Relationship(
                    from = full[i - 1],
                    to = full[i],
                    kind = if (crossingIndex == i) RelationshipKind.CLOCKED_THIRD_PARTY else RelationshipKind.CNAME_ALIAS,
                    evidenceId = evidenceId,
                    observedAtMs = observation.observedAtMs
                )
            )
        }

        return Analysis(
            queriedHost = queried,
            chain = observation.chain,
            siteDomain = site,
            // "Leaves the site" describes where the chain ENDS, not whether it ever crossed a
            // boundary on the way. The old test (crossingIndex > 0) was true for a chain that
            // crossed out and came back - www.example.com -> tracker.net -> example.com - which
            // is a redirect that returns to the site. That made the resolver's cloaking counter
            // and the UI card report a third-party departure that the evidence does not support.
            leavesSite = DomainUtils.registrableDomain(finalHost) != site,
            finalHost = finalHost,
            vendor = vendor,
            crossingIndex = crossingIndex,
            evidence = evidence,
            relationships = relationships
        )
    }
}
