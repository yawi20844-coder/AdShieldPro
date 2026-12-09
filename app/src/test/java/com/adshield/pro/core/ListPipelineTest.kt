package com.adshield.pro.core

import com.adshield.pro.core.lists.AutoUpdateSchedule
import com.adshield.pro.core.lists.ListConflictReport
import com.adshield.pro.core.lists.ListParseReport
import com.adshield.pro.core.lists.SourceParseBudget
import com.adshield.pro.core.lists.SwapDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R5-04 … R5-08 - the filter-list pipeline must be able to prove a snapshot is safe to adopt. */
class ListPipelineTest {

    private fun report(parsed: Int, duplicates: Int = 0, invalid: Int = 0, name: String = "EasyList") =
        ListParseReport(
            sourceId = "easylist",
            sourceName = name,
            parsedEntries = parsed,
            duplicateEntries = duplicates,
            invalidEntries = invalid,
        )

    @Test
    fun parseReportComputesUsableEntries() {
        val parsed = report(parsed = 1_000, duplicates = 100, invalid = 50)
        assertEquals(850, parsed.validEntries)
        assertEquals(0.85, parsed.validityRatio, 0.0001)
        assertTrue(parsed.summary().contains("850 usable of 1000"))
    }

    @Test
    fun errorPageIsRejected() {
        val decision = SwapDecision.decide(previous = report(5_000), incoming = report(2_000, invalid = 1_900))
        assertEquals(SwapDecision.Action.REJECT_PARSE, decision.action)
        assertTrue(decision.reason.contains("error page"))
    }

    @Test
    fun emptyDownloadNeverReplacesAGoodList() {
        val decision = SwapDecision.decide(previous = report(5_000), incoming = report(0))
        assertEquals(SwapDecision.Action.REJECT_PARSE, decision.action)
        assertFalse(decision.changed)
    }

    @Test
    fun collapsingListKeepsThePreviousSnapshot() {
        val decision = SwapDecision.decide(previous = report(50_000), incoming = report(500))
        assertEquals(SwapDecision.Action.KEEP_PREVIOUS, decision.action)
        assertTrue(decision.reason.contains("lost"))
    }

    @Test
    fun firstUsableSnapshotIsAdopted() {
        val decision = SwapDecision.decide(previous = null, incoming = report(2_000))
        assertEquals(SwapDecision.Action.APPLY, decision.action)
    }

    @Test
    fun modestGrowthIsApplied() {
        val decision = SwapDecision.decide(previous = report(1_000), incoming = report(1_400))
        assertEquals(SwapDecision.Action.APPLY, decision.action)
        assertTrue(decision.changed)
    }

    @Test
    fun scheduleIsClampedToWorkManagerBounds() {
        assertEquals(AutoUpdateSchedule.MIN_HOURS, AutoUpdateSchedule.plan(1).intervalHours)
        assertEquals(AutoUpdateSchedule.MAX_HOURS, AutoUpdateSchedule.plan(10_000).intervalHours)
    }

    @Test
    fun constrainedDeviceSyncsLessOften() {
        val plan = AutoUpdateSchedule.plan(
            requestedHours = 6,
            constraints = AutoUpdateSchedule.Constraints(batteryPercent = 10),
        )
        assertEquals(12, plan.intervalHours)
        assertTrue(plan.requiresCharging)
        assertTrue(AutoUpdateSchedule.describe(plan).contains("charging"))
    }

    @Test
    fun meteredNetworkStretchesToAtLeastADay() {
        val plan = AutoUpdateSchedule.plan(6, AutoUpdateSchedule.Constraints(metered = true))
        assertEquals(24, plan.intervalHours)
    }

    @Test
    fun parseBudgetIsBoundedAndReportsTruncation() {
        val (kept, truncated) = SourceParseBudget.apply(entryCount = 10_000_000, maxHeapBytes = 256L * 1024 * 1024)
        assertTrue(truncated)
        assertTrue(kept in SourceParseBudget.MIN_ENTRIES..SourceParseBudget.MAX_ENTRIES)

        val (small, smallTruncated) = SourceParseBudget.apply(entryCount = 100, maxHeapBytes = 256L * 1024 * 1024)
        assertEquals(100, small)
        assertFalse(smallTruncated)
    }

    @Test
    fun conflictsAreClassified() {
        val report = ListConflictReport.analyse(
            bundledBlocks = setOf("ads.example.com", "tracker.example.net"),
            bundledAllows = setOf("video.example.org"),
            userBlocks = setOf("ads.example.com", "video.example.org", "news.example.com"),
            userAllows = setOf("tracker.example.net"),
        )
        assertEquals(1, report.userWins.size)
        assertEquals(1, report.duplicates.size)
        assertEquals(1, report.ineffective.size)
        assertTrue(report.summary.contains("override"))
    }

    @Test
    fun noConflictsIsStatedPlainly() {
        val report = ListConflictReport.analyse(emptySet(), emptySet(), emptySet(), emptySet())
        assertEquals("No conflicts between your rules and the bundled lists.", report.summary)
    }
}
