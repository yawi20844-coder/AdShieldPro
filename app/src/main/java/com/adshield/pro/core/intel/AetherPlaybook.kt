package com.adshield.pro.core.intel

import com.adshield.pro.core.util.NumFormat.fixed

/**
 * AETHER — advertising and tracker intelligence.
 *
 * Scope discipline (this is the part most "ad blockers" get wrong):
 *  DNS filtering can only reason about *names*. It cannot see ad slots inside a video
 *  stream served from the same first-party CDN as the content, and it must not claim to.
 *  This engine therefore separates:
 *
 *   CLASS A — Blockable infrastructure: third-party ad/tracker names where blocking is
 *             effective and typically non-breaking.
 *   CLASS B — Measure-only: first-party multiplexed endpoints (e.g. video ads served from
 *             the platform's own CDN). Reported as "unblockable at DNS layer" with the
 *             technical reason, never as "blocked".
 *   CLASS C — Breakage risk: tracker names that apps use for logins/payments. Flagged
 *             with an explicit breakage probability band.
 *
 *  The playbook also implements:
 *   - "Protection profiles" per app category (minimal / balanced / aggressive) so the user
 *     can trade breakage for coverage with informed consent.
 *   - Query-deduplication awareness: one video session can generate hundreds of CDN
 *     subdomains; without dedup by registrable site the block ratio becomes meaningless.
 *   - Measurement: block ratio is computed on *site-deduplicated* queries and reported
 *     with the raw ratio side-by-side so nobody overstates savings.
 */
object AetherPlaybook {

    enum class EndpointClass(val label: String, val explanation: String) {
        BLOCKABLE_THIRD_PARTY(
            "Blockable third-party",
            "Third-party ad/tracker endpoint. DNS blocking is effective; most apps tolerate it."
        ),
        MEASURE_ONLY_FIRST_PARTY(
            "First-party / measure-only",
            "Served from the same registrable domain as the app's content. DNS blocking cannot " +
                "separate ads from content and would break the feature, so this is measured, not blocked."
        ),
        BREAKAGE_RISK(
            "Blockable but risky",
            "Tracker endpoint that some apps also use for login, payments or crash reporting. " +
                "Recommend allowlisting when the app misbehaves."
        ),
        UNKNOWN(
            "Unclassified",
            "No classification data. Treated as allowed and only counted."
        )
    }

    data class EndpointRule(
        val suffix: String,
        val vendor: String,
        val category: String,
        val endpointClass: EndpointClass,
        val breakageRisk: Double
    )

    /** Curated endpoint corpus. Suffix matching, longest-suffix wins. */
    val ENDPOINT_RULES: List<EndpointRule> = listOf(
        // Google ad stack
        rule("doubleclick.net", "Google", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("googlesyndication.com", "Google", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("googleadservices.com", "Google", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("adservice.google.com", "Google", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("2mdn.net", "Google", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("google-analytics.com", "Google", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("googletagmanager.com", "Google", "Tag management", EndpointClass.BREAKAGE_RISK, 0.35),
        rule("googletagservices.com", "Google", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        // Video platforms: measured, not blocked
        rule("googlevideo.com", "Google/YouTube", "Video delivery", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("ytimg.com", "Google/YouTube", "Video delivery", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("tiktokv.com", "ByteDance/TikTok", "Video delivery", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("tiktokcdn.com", "ByteDance/TikTok", "Video delivery", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("muscdn.com", "ByteDance/TikTok", "Video delivery", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("tiktok.com", "ByteDance/TikTok", "First-party app", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("fbcdn.net", "Meta", "Video delivery", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("cdninstagram.com", "Meta", "Video delivery", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("facebook.com", "Meta", "First-party app", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("instagram.com", "Meta", "First-party app", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("twitch.tv", "Twitch/Amazon", "First-party app", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("ttvnw.net", "Twitch/Amazon", "Video delivery", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        rule("nflxvideo.net", "Netflix", "Video delivery", EndpointClass.MEASURE_ONLY_FIRST_PARTY),
        // Meta / social pixels
        rule("connect.facebook.net", "Meta", "Tracking pixel", EndpointClass.BREAKAGE_RISK, 0.3),
        rule("facebook.net", "Meta", "Tracking pixel", EndpointClass.BREAKAGE_RISK, 0.3),
        rule("ads.linkedin.com", "LinkedIn", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("analytics.twitter.com", "X", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("ads-twitter.com", "X", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("branch.io", "Branch", "Attribution", EndpointClass.BREAKAGE_RISK, 0.5),
        rule("appsflyer.com", "AppsFlyer", "Attribution", EndpointClass.BREAKAGE_RISK, 0.45),
        rule("adjust.com", "Adjust", "Attribution", EndpointClass.BREAKAGE_RISK, 0.45),
        rule("kochava.com", "Kochava", "Attribution", EndpointClass.BREAKAGE_RISK, 0.4),
        rule("singular.net", "Singular", "Attribution", EndpointClass.BREAKAGE_RISK, 0.4),
        // Programmatic / exchanges
        rule("adnxs.com", "Xandr", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("adsrvr.org", "The Trade Desk", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("rubiconproject.com", "Magnite", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("pubmatic.com", "PubMatic", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("openx.net", "OpenX", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("casalemedia.com", "Index Exchange", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("criteo.com", "Criteo", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("criteo.net", "Criteo", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("taboola.com", "Taboola", "Content ads", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("outbrain.com", "Outbrain", "Content ads", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("moatads.com", "Oracle Moat", "Ad verification", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("scorecardresearch.com", "Comscore", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("quantserve.com", "Quantcast", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("chartbeat.com", "Chartbeat", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("parsely.com", "Parse.ly", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        // Mobile ad SDKs
        rule("unityads.unity3d.com", "Unity", "Rewarded ads", EndpointClass.BREAKAGE_RISK, 0.6),
        rule("applovin.com", "AppLovin", "Rewarded ads", EndpointClass.BREAKAGE_RISK, 0.6),
        rule("ironsrc.com", "ironSource", "Rewarded ads", EndpointClass.BREAKAGE_RISK, 0.6),
        rule("vungle.com", "Vungle", "Rewarded ads", EndpointClass.BREAKAGE_RISK, 0.55),
        rule("chartboost.com", "Chartboost", "Rewarded ads", EndpointClass.BREAKAGE_RISK, 0.55),
        rule("adcolony.com", "AdColony", "Rewarded ads", EndpointClass.BREAKAGE_RISK, 0.55),
        rule("inmobi.com", "InMobi", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("smaato.net", "Smaato", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("mintegral.com", "Mintegral", "Rewarded ads", EndpointClass.BREAKAGE_RISK, 0.55),
        rule("pangle.io", "ByteDance Pangle", "Rewarded ads", EndpointClass.BREAKAGE_RISK, 0.55),
        rule("adpushup.com", "AdPushup", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("ezoic.net", "Ezoic", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("mediavine.com", "Mediavine", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("adthrive.com", "AdThrive", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("playwire.com", "Playwire", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("sharethrough.com", "Sharethrough", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("teads.tv", "Teads", "Video ads", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("spotxchange.com", "SpotX", "Video ads", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("smartadserver.com", "Equativ", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        // Analytics / product telemetry
        rule("segment.io", "Twilio Segment", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("segment.com", "Twilio Segment", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("amplitude.com", "Amplitude", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("mixpanel.com", "Mixpanel", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("heapanalytics.com", "Heap", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("fullstory.com", "FullStory", "Session replay", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("hotjar.com", "Hotjar", "Session replay", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("hotjar.io", "Hotjar", "Session replay", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("clarity.ms", "Microsoft Clarity", "Session replay", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("sentry.io", "Sentry", "Crash reporting", EndpointClass.BREAKAGE_RISK, 0.35),
        rule("bugsnag.com", "Bugsnag", "Crash reporting", EndpointClass.BREAKAGE_RISK, 0.35),
        rule("newrelic.com", "New Relic", "Monitoring", EndpointClass.BREAKAGE_RISK, 0.25),
        rule("nr-data.net", "New Relic", "Monitoring", EndpointClass.BREAKAGE_RISK, 0.25),
        rule("datadoghq.com", "Datadog", "Monitoring", EndpointClass.BREAKAGE_RISK, 0.25),
        // Ads / experience platforms
        rule("adobedtm.com", "Adobe", "Tag management", EndpointClass.BREAKAGE_RISK, 0.4),
        rule("omtrdc.net", "Adobe", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("demdex.net", "Adobe", "Audience", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("everesttech.net", "Adobe", "Advertising", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("krxd.net", "Salesforce", "Audience", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("exacttarget.com", "Salesforce", "Marketing", EndpointClass.BREAKAGE_RISK, 0.3),
        rule("hubspot.com", "HubSpot", "Marketing", EndpointClass.BREAKAGE_RISK, 0.3),
        rule("hs-scripts.com", "HubSpot", "Marketing", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("marketo.net", "Adobe Marketo", "Marketing", EndpointClass.BREAKAGE_RISK, 0.3),
        rule("eloqua.com", "Oracle Eloqua", "Marketing", EndpointClass.BREAKAGE_RISK, 0.3),
        rule("optimizely.com", "Optimizely", "Experimentation", EndpointClass.BREAKAGE_RISK, 0.3),
        rule("vwo.com", "VWO", "Experimentation", EndpointClass.BREAKAGE_RISK, 0.3),
        rule("tealiumiq.com", "Tealium", "Tag management", EndpointClass.BREAKAGE_RISK, 0.35),
        rule("batch.com", "Batch", "Push/analytics", EndpointClass.BREAKAGE_RISK, 0.5),
        rule("onesignal.com", "OneSignal", "Push notifications", EndpointClass.BREAKAGE_RISK, 0.6),
        rule("clevertap.com", "CleverTap", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("moengage.com", "MoEngage", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("leanplum.com", "Leanplum", "Analytics", EndpointClass.BLOCKABLE_THIRD_PARTY),
        rule("braze.com", "Braze", "Push/analytics", EndpointClass.BREAKAGE_RISK, 0.45),
        // Attribution-free ad identifiers
        rule("app-measurement.com", "Firebase", "Analytics", EndpointClass.BREAKAGE_RISK, 0.5),
        rule("firebaselogging-pa.googleapis.com", "Firebase", "Analytics", EndpointClass.BREAKAGE_RISK, 0.4)
    ).sortedByDescending { it.suffix.length }

    private fun rule(
        suffix: String,
        vendor: String,
        category: String,
        cls: EndpointClass,
        breakage: Double = 0.0
    ) = EndpointRule(suffix, vendor, category, cls, breakage)

    /** Matches an endpoint rule by longest suffix; returns null when unclassified. */
    fun classify(host: String): EndpointRule? {
        val h = DomainUtils.normalize(host)
        return ENDPOINT_RULES.firstOrNull { h == it.suffix || h.endsWith(".${it.suffix}") }
    }

    enum class Profile(val label: String, val description: String) {
        MINIMAL(
            "Minimal breakage",
            "Blocks only third-party advertising names. Attribution, push and crash-reporting " +
                "endpoints stay allowed so apps keep working."
        ),
        BALANCED(
            "Balanced (default)",
            "Blocks third-party advertising and analytics/tracking names. Keeps high-risk " +
                "functional endpoints (push, payments, login) allowed."
        ),
        AGGRESSIVE(
            "Aggressive privacy",
            "Also blocks attribution and some functional tracking endpoints. Some apps may lose " +
                "push notifications, referral links or crash reporting."
        )
    }

    fun allowedUnderProfile(rule: EndpointRule, profile: Profile): Boolean = when (rule.endpointClass) {
        EndpointClass.MEASURE_ONLY_FIRST_PARTY, EndpointClass.UNKNOWN -> true
        EndpointClass.BLOCKABLE_THIRD_PARTY -> false
        EndpointClass.BREAKAGE_RISK -> when (profile) {
            Profile.MINIMAL -> true
            Profile.BALANCED -> rule.breakageRisk >= 0.45
            Profile.AGGRESSIVE -> false
        }
    }

    data class BlocklistEntry(
        val domain: String,
        val vendor: String,
        val category: String,
        val endpointClass: EndpointClass,
        val breakageRisk: Double
    )

    /**
     * Converts a raw query log into:
     *  - deduplicated-by-site counters (used for honest reporting)
     *  - raw counters (for comparison)
     *  - per-vendor and per-category breakdown
     *  - the first-party (measure-only) share, i.e. ad traffic DNS cannot see
     */
    data class Measurement(
        val rawTotal: Int,
        val rawBlockable: Int,
        val rawMeasureOnly: Int,
        val siteDeduplicatedTotal: Int,
        val siteDeduplicatedBlocked: Int,
        val rawBlockRatio: Double,
        val siteBlockRatio: Double,
        val byVendor: Map<String, Int>,
        val byCategory: Map<String, Int>,
        val firstPartyShare: Double
    ) {
        fun summary(): String =
            "Raw ${rawBlockable}/${rawTotal} (${fixed(rawBlockRatio * 100, 1)}%) blocked; " +
                "site-deduplicated ${siteDeduplicatedBlocked}/${siteDeduplicatedTotal} " +
                "(${fixed(siteBlockRatio * 100, 1)}%); first-party ad traffic DNS cannot see: " +
                "${fixed(firstPartyShare * 100, 1)}%."
    }

    fun measure(
        hosts: List<String>,
        profile: Profile = Profile.BALANCED,
        windowLabel: String = "session"
    ): Measurement {
        val bySiteSeen = HashSet<String>()
        val bySiteBlockedSeen = HashSet<String>()
        val byVendor = HashMap<String, Int>()
        val byCategory = HashMap<String, Int>()
        var rawBlockable = 0
        var rawMeasureOnly = 0

        for (host in hosts) {
            val site = DomainUtils.registrableDomain(host)
            bySiteSeen.add(site)
            val rule = classify(host)
            if (rule == null) {
                if (byVendor["Unclassified"] == null) byVendor["Unclassified"] = 0
                byVendor["Unclassified"] = (byVendor["Unclassified"] ?: 0) + 1
                continue
            }
            byVendor[rule.vendor] = (byVendor[rule.vendor] ?: 0) + 1
            byCategory[rule.category] = (byCategory[rule.category] ?: 0) + 1
            when (rule.endpointClass) {
                EndpointClass.BLOCKABLE_THIRD_PARTY -> {
                    rawBlockable++
                    if (!allowedUnderProfile(rule, profile)) bySiteBlockedSeen.add(site)
                }
                EndpointClass.BREAKAGE_RISK -> {
                    if (allowedUnderProfile(rule, profile)) rawMeasureOnly++
                    else {
                        rawBlockable++
                        bySiteBlockedSeen.add(site)
                    }
                }
                EndpointClass.MEASURE_ONLY_FIRST_PARTY -> rawMeasureOnly++
                EndpointClass.UNKNOWN -> Unit
            }
        }

        val rawTotal = hosts.size
        val firstParty = if (rawTotal > 0) rawMeasureOnly.toDouble() / rawTotal else 0.0
        return Measurement(
            rawTotal = rawTotal,
            rawBlockable = rawBlockable,
            rawMeasureOnly = rawMeasureOnly,
            siteDeduplicatedTotal = bySiteSeen.size,
            siteDeduplicatedBlocked = bySiteBlockedSeen.size,
            rawBlockRatio = if (rawTotal > 0) rawBlockable.toDouble() / rawTotal else 0.0,
            siteBlockRatio = if (bySiteSeen.isNotEmpty()) bySiteBlockedSeen.size.toDouble() / bySiteSeen.size else 0.0,
            byVendor = byVendor.entries.sortedByDescending { it.value }.associate { it.key to it.value },
            byCategory = byCategory.entries.sortedByDescending { it.value }.associate { it.key to it.value },
            firstPartyShare = firstParty
        )
    }

    /**
     * Generates *recommendations only* — never silently writes rules. Every suggestion
     * carries the vendor, the reason and the breakage risk so the UI can ask for consent.
     */
    data class Recommendation(
        val domain: String,
        val vendor: String,
        val category: String,
        val breakageRisk: Double,
        val rationale: String
    )

    fun suggestBlockRules(observedHosts: List<String>, profile: Profile = Profile.BALANCED): List<Recommendation> {
        val grouped = observedHosts
            .mapNotNull { h -> classify(h)?.let { h to it } }
            .filter { (_, rule) -> rule.endpointClass != EndpointClass.MEASURE_ONLY_FIRST_PARTY }
            .filter { (_, rule) -> !allowedUnderProfile(rule, profile) }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, rules) -> rules.first() }
        return grouped.entries
            .sortedBy { it.key }
            .map { (domain, rule) ->
                Recommendation(
                    domain = domain,
                    vendor = rule.vendor,
                    category = rule.category,
                    breakageRisk = rule.breakageRisk,
                    rationale = "${rule.vendor} ${rule.category.lowercase()} endpoint observed " +
                        "(${rule.endpointClass.label}). Blocking is ${if (rule.breakageRisk > 0.5) "likely to break app features" else "usually safe"}."
                )
            }
    }

    /**
     * Rule conflict detection between two sources. Conflicts are surfaced with the exact
     * rule text and never auto-resolved except by the documented precedence
     * (allow > block within a source; user rules > feed rules).
     */
    data class RuleConflict(
        val domain: String,
        val allowSource: String,
        val blockSource: String,
        val resolution: String
    )

    fun detectConflicts(
        allowlists: Map<String, Set<String>>,
        blocklists: Map<String, Set<String>>
    ): List<RuleConflict> {
        val conflicts = ArrayList<RuleConflict>()
        val allowIndex = HashMap<String, String>()
        // An empty rule is not a rule. "" and "." both normalize to the empty string, so an empty
        // entry on each side used to "conflict" with itself and the UI showed a conflict for a
        // domain with no name. Skipped at the source rather than filtered later, so the nested
        // comparisons below can never be handed an empty prefix (which would match everything).
        for ((source, domains) in allowlists) {
            for (d in domains) {
                val norm = DomainUtils.normalize(d)
                if (norm.isEmpty()) continue
                allowIndex.putIfAbsent(norm, source)
            }
        }
        for ((source, domains) in blocklists) {
            for (d in domains) {
                val norm = DomainUtils.normalize(d)
                if (norm.isEmpty()) continue
                // A conflict is not only an IDENTICAL domain on both sides. The common and more
                // dangerous shape is a broad block with a narrow allow underneath it:
                // feed blocks "example.com", user allows "ads.example.com". The old code only
                // compared exact strings, so that pair was reported as no conflict at all - the
                // operator was told the two lists agree when they silently disagree. Reported
                // here with direction, because "the allow is broader" and "the block is broader"
                // mean very different things to the person resolving them.
                val allowSource = allowIndex[norm]
                if (allowSource != null) {
                    conflicts.add(
                        RuleConflict(
                            domain = norm,
                            allowSource = allowSource,
                            blockSource = source,
                            resolution = "Allow rule from '$allowSource' wins by precedence; remove it to re-enable '$source' blocking."
                        )
                    )
                    continue
                }
                val narrowerAllow = allowIndex.entries.firstOrNull { (allowed, _) ->
                    allowed.endsWith(".$norm")
                }
                if (narrowerAllow != null) {
                    conflicts.add(
                        RuleConflict(
                            domain = narrowerAllow.key,
                            allowSource = narrowerAllow.value,
                            blockSource = source,
                            resolution = "'$source' blocks '$norm' but '${narrowerAllow.value}' allows " +
                                "the narrower '${narrowerAllow.key}' inside it. The allow wins for that " +
                                "subdomain and everything else under '$norm' stays blocked."
                        )
                    )
                    continue
                }
                val broaderAllow = allowIndex.entries.firstOrNull { (allowed, _) ->
                    norm.endsWith(".$allowed")
                }
                if (broaderAllow != null) {
                    conflicts.add(
                        RuleConflict(
                            domain = norm,
                            allowSource = broaderAllow.value,
                            blockSource = source,
                            resolution = "'${broaderAllow.value}' allows '${broaderAllow.key}' and everything " +
                                "under it, so the '$source' block on '$norm' can never take effect. " +
                                "Remove the allow or narrow it to specific subdomains."
                        )
                    )
                }
            }
        }
        return conflicts.sortedBy { it.domain }
    }
}
