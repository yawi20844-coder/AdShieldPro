package com.adshield.pro.core.stats

/**
 * Tallies which apps are being advertised to.
 *
 * The app already resolved the owning package of every query, then kept the result **only in
 * memory**: a service restart wiped it, so "which app shows the most ads" reset whenever Android
 * reclaimed the process — which is often. Worse, the live map was keyed by package name and
 * replaced the display name every time, so a single unresolvable label permanently downgraded that
 * app to "Unattributed".
 *
 * This class is the merge rule for the persistent store: given what is already saved and what just
 * happened, produce the value to save. It is pure, so the forgetting logic below is testable
 * without a database.
 */
object AppBlockTally {

    /** One app's running totals for one day. */
    data class Tally(
        val packageName: String,
        val appName: String,
        val totalQueries: Long,
        val blockedQueries: Long
    ) {
        val blockRate: Double
            get() = if (totalQueries <= 0L) 0.0 else blockedQueries.toDouble() / totalQueries
    }

    /**
     * Merges one observed query into an existing tally.
     *
     * @param existing what is stored, or null for the first query of the day
     * @param appName the best display name currently known; null/blank keeps the stored one so a
     *        transient lookup failure cannot erase a name we already learned
     */
    fun merge(
        existing: Tally?,
        packageName: String,
        appName: String?,
        blocked: Boolean
    ): Tally {
        val resolvedName = appName?.takeIf { it.isNotBlank() }
        val name = resolvedName
            ?: existing?.appName?.takeIf { it.isNotBlank() }
            ?: packageName
        return Tally(
            packageName = packageName,
            appName = name,
            totalQueries = (existing?.totalQueries ?: 0L) + 1L,
            blockedQueries = (existing?.blockedQueries ?: 0L) + if (blocked) 1L else 0L
        )
    }

    /**
     * Orders apps for display: most blocked first, then by block rate, then by volume.
     *
     * Ranking by block rate alone puts an app with 1 blocked query out of 1 above a browser with
     * 9,000 blocked out of 20,000, which is not the useful answer to "what is showing me ads".
     */
    fun rank(tallies: Collection<Tally>): List<Tally> = tallies.sortedWith(
        compareByDescending<Tally> { it.blockedQueries }
            .thenByDescending { it.blockRate }
            .thenByDescending { it.totalQueries }
            .thenBy { it.packageName }
    )

    /** Apps worth naming in a summary: at least [minBlocked] blocked queries. */
    fun worstOffenders(tallies: Collection<Tally>, minBlocked: Long = 1L, limit: Int = 5): List<Tally> =
        rank(tallies).filter { it.blockedQueries >= minBlocked }.take(limit)

    /** Aggregate block rate across all apps, or null when nothing was measured. */
    fun overallBlockRate(tallies: Collection<Tally>): Double? {
        val total = tallies.sumOf { it.totalQueries }
        if (total <= 0L) return null
        return tallies.sumOf { it.blockedQueries }.toDouble() / total
    }
}
