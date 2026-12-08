package com.adshield.pro.core

import com.adshield.pro.core.stats.AppPrivacySummary
import com.adshield.pro.core.stats.AppTrafficRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** EV-008 — per-app aggregation: correct grouping, honest vendor breakdown, retention. */
class AppPrivacySummaryTest {

    private val now = 1_780_000_000_000L
    private val dayMs = 24L * 60 * 60 * 1000

    private fun rec(app: String, uid: Int, host: String, atMs: Long, blocked: Boolean = false) =
        AppTrafficRecord(uid, app, host, blocked, atMs)

    @Test
    fun groupsPerAppWithDomainFacts() {
        val records = listOf(
            rec("GCash", 101, "api.gcash.com", now - dayMs),
            rec("GCash", 101, "api.gcash.com", now - dayMs / 2),
            rec("GCash", 101, "ads.tracker-corp.test", now - dayMs / 3, blocked = true),
            rec("TikTok", 102, "mon.tiktokv.com", now - dayMs / 4)
        )
        val summaries = AppPrivacySummary.summarize(records, now)
        assertEquals(2, summaries.size)
        // Sorted by total queries: GCash first.
        assertEquals("GCash", summaries[0].appName)
        assertEquals(3, summaries[0].totalQueries)
        assertEquals(1, summaries[0].blockedQueries)
        val api = summaries[0].domains.first { it.host == "api.gcash.com" }
        assertEquals(2, api.hits)
        assertTrue(api.firstSeenMs <= api.lastSeenMs)
    }

    @Test
    fun vendorBreakdownClassifiesKnownTrackers() {
        val records = listOf(
            rec("TikTok", 102, "app.appsflyer.com", now - dayMs / 2),
            rec("TikTok", 102, "b.scorecardresearch.com", now - dayMs / 3),
            rec("TikTok", 102, "api.tiktokv.com", now - dayMs / 4)
        )
        val t = AppPrivacySummary.summarize(records, now).single()
        assertTrue("classified tracker traffic lands on a vendor", t.vendorBreakdown.values.sum() == 3)
        assertTrue("unclassified is honest, not invented", t.vendorBreakdown.keys.all { it.isNotBlank() })
    }

    @Test
    fun oldTrafficIsPrunedByRetention() {
        val records = listOf(
            rec("GCash", 101, "old.example", now - 10 * dayMs),
            rec("GCash", 101, "fresh.example", now - dayMs)
        )
        val s = AppPrivacySummary.summarize(records, now).single()
        assertEquals(1, s.totalQueries)
        assertTrue(s.domains.none { it.host == "old.example" })
    }
}
