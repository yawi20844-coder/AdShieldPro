package com.adshield.pro.core

import com.adshield.pro.core.dns.QueryBudgetGovernor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R20-01 / EV-014 - app-level DNS request budgets.
 *
 * The invariants that matter:
 *  - overflowing traffic is never hard-denied (that reads as "DNS is down"),
 *  - the first query for a name is always answered,
 *  - state cannot grow without bound,
 *  - a backwards clock cannot mint free budget.
 */
class QueryBudgetGovernorTest {

    private fun governor(burst: Int = 3, rate: Double = 0.0, repeats: Int = 3) =
        QueryBudgetGovernor(burstPerUid = burst, refillPerSecond = rate, repeatsPerWindow = repeats)

    @Test
    fun burstIsSpentThenTrafficIsCoalesced() {
        val g = governor(burst = 3)
        assertEquals(QueryBudgetGovernor.Verdict.ALLOW, g.admit(1001, "ads.example.com", 0).verdict)
        assertEquals(QueryBudgetGovernor.Verdict.ALLOW, g.admit(1001, "ads.example.com", 10).verdict)
        assertEquals(QueryBudgetGovernor.Verdict.ALLOW, g.admit(1001, "ads.example.com", 20).verdict)
        val overflow = g.admit(1001, "ads.example.com", 30)
        assertEquals(QueryBudgetGovernor.Verdict.COALESCE, overflow.verdict)
        assertTrue("overflow must explain itself", overflow.reason.contains("budget"))
    }

    @Test
    fun refillRestoresBudgetOverTime() {
        val g = governor(burst = 2, rate = 1.0)
        g.admit(1001, "a.example.com", 0)
        g.admit(1001, "b.example.com", 0)
        assertEquals(QueryBudgetGovernor.Verdict.COALESCE, g.admit(1001, "c.example.com", 0).verdict)
        assertEquals(QueryBudgetGovernor.Verdict.ALLOW, g.admit(1001, "c.example.com", 1_500).verdict)
    }

    @Test
    fun firstQueryForANameIsNeverSuppressed() {
        val g = governor(burst = 50, repeats = 1)
        val first = g.admit(1001, "tracker.example.com", 0)
        assertEquals(QueryBudgetGovernor.Verdict.ALLOW, first.verdict)
        assertEquals(1, first.repeatsInWindow)
    }

    @Test
    fun repeatStormIsSuppressedAfterTheAllowance() {
        val g = governor(burst = 50, repeats = 3)
        val verdicts = (0 until 5).map { g.admit(1001, "loop.example.com", it.toLong()).verdict }
        assertEquals(
            listOf(
                QueryBudgetGovernor.Verdict.ALLOW,
                QueryBudgetGovernor.Verdict.ALLOW,
                QueryBudgetGovernor.Verdict.ALLOW,
                QueryBudgetGovernor.Verdict.SUPPRESS,
                QueryBudgetGovernor.Verdict.SUPPRESS,
            ),
            verdicts,
        )
    }

    @Test
    fun repeatWindowResetsAfterTheWindowElapses() {
        val g = governor(burst = 50, repeats = 2)
        g.admit(1001, "x.example.com", 0)
        g.admit(1001, "x.example.com", 100)
        assertEquals(QueryBudgetGovernor.Verdict.SUPPRESS, g.admit(1001, "x.example.com", 200).verdict)
        assertEquals(QueryBudgetGovernor.Verdict.ALLOW, g.admit(1001, "x.example.com", 2_500).verdict)
    }

    @Test
    fun differentNamesAndAppsHaveIndependentBudgets() {
        val g = governor(burst = 2)
        g.admit(1001, "a.example.com", 0)
        g.admit(1001, "b.example.com", 0)
        assertEquals(QueryBudgetGovernor.Verdict.ALLOW, g.admit(1002, "a.example.com", 0).verdict)
        assertEquals(QueryBudgetGovernor.Verdict.ALLOW, g.admit(1003, "c.example.com", 0).verdict)
    }

    @Test
    fun namesAreCaseAndTrailingDotInsensitive() {
        val g = governor(burst = 50, repeats = 1)
        g.admit(1001, "Ads.Example.COM.", 0)
        assertEquals(QueryBudgetGovernor.Verdict.SUPPRESS, g.admit(1001, "ads.example.com", 10).verdict)
    }

    @Test
    fun backwardsClockDoesNotMintBudget() {
        val g = governor(burst = 2, rate = 10.0)
        g.admit(1001, "a.example.com", 5_000)
        g.admit(1001, "b.example.com", 5_000)
        // Clock jumps back: refill must not happen, and the bucket stays empty.
        assertEquals(QueryBudgetGovernor.Verdict.COALESCE, g.admit(1001, "c.example.com", 1_000).verdict)
    }

    @Test
    fun trackedStateStaysBounded() {
        val g = QueryBudgetGovernor(burstPerUid = 5, maxTrackedUids = 4, maxTrackedRepeats = 8)
        for (uid in 1..40) {
            g.admit(uid, "host$uid.example.com", uid.toLong())
        }
        assertTrue("uid map must stay bounded, was ${g.trackedApps()}", g.trackedApps() <= 4)
        assertTrue("repeat map must stay bounded, was ${g.trackedRepeatWindows()}", g.trackedRepeatWindows() <= 8)
    }

    @Test
    fun forgetClearsOneAppOnly() {
        val g = governor(burst = 1)
        g.admit(1001, "a.example.com", 0)
        g.admit(1002, "a.example.com", 0)
        g.forget(1001)
        assertEquals(QueryBudgetGovernor.Verdict.ALLOW, g.admit(1001, "a.example.com", 0).verdict)
        assertEquals(QueryBudgetGovernor.Verdict.COALESCE, g.admit(1002, "a.example.com", 0).verdict)
    }

    @Test
    fun unattributedTrafficSharesOneBudget() {
        val g = governor(burst = 1)
        assertEquals(QueryBudgetGovernor.Verdict.ALLOW, g.admit(QueryBudgetGovernor.UNATTRIBUTED_UID, "a.example.com", 0).verdict)
        assertEquals(QueryBudgetGovernor.Verdict.COALESCE, g.admit(QueryBudgetGovernor.UNATTRIBUTED_UID, "b.example.com", 0).verdict)
    }
}
