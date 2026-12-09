package com.adshield.pro.core.intel

import com.adshield.pro.core.browser.HomographDetector
import com.adshield.pro.core.presentation.GraphemeText

/**
 * Groups domains that imitate the same name (R12-05, Round 12).
 *
 * One lookalike is a warning; eleven lookalikes of the same bank in one week is a campaign. Clustering
 * by the Latin skeleton of the name turns separate warnings into one finding, and the cluster keeps
 * its members bounded so it cannot grow into a log.
 */
object LookalikeCluster {

    data class Cluster(
        val brandSkeleton: String,
        val members: List<String>,
        val highestRisk: HomographDetector.Risk,
    ) {
        val size: Int get() = members.size
        val isCampaign: Boolean get() = size >= CAMPAIGN_THRESHOLD
        fun describe(): String = if (isCampaign) {
            "$size lookalike addresses of $brandSkeleton: ${members.take(3).joinToString(", ")}${if (size > 3) " and more" else ""}."
        } else {
            "Lookalike of $brandSkeleton: ${members.firstOrNull() ?: ""}"
        }
    }

    const val CAMPAIGN_THRESHOLD = 3

    fun cluster(
        hosts: List<String>,
        brandSkeletons: Set<String> = emptySet(),
        maxMembersPerCluster: Int = 20,
    ): List<Cluster> {
        val buckets = LinkedHashMap<String, MutableList<Pair<String, HomographDetector.Risk>>>()
        for (host in hosts) {
            val cleaned = host.trim().trimEnd('.').lowercase()
            if (cleaned.isEmpty()) continue
            val verdict = HomographDetector.inspect(cleaned, brandSkeletons)
            if (verdict.risk == HomographDetector.Risk.NONE) continue
            // Cluster on the name itself, not the whole host: gооgle.com and gооgle.net imitate
            // the same brand even though their suffixes differ.
            val skeleton = HomographDetector.decodeLatinSkeleton(verdict.displayHost.substringBefore('.'))
            val bucket = buckets.getOrPut(skeleton) { ArrayList() }
            if (bucket.size < maxMembersPerCluster) bucket += cleaned to verdict.risk
        }
        return buckets.map { (skeleton, members) ->
            Cluster(
                brandSkeleton = GraphemeText.truncate(skeleton, 40),
                members = members.map { it.first },
                highestRisk = members.maxOf { it.second.ordinal }.let { HomographDetector.Risk.entries[it] },
            )
        }.sortedWith(compareByDescending<Cluster> { it.size }.thenBy { it.brandSkeleton })
    }
}
