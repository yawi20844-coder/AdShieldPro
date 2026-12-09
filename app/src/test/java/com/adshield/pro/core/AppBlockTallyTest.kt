package com.adshield.pro.core

import com.adshield.pro.core.stats.AppBlockTally
import com.adshield.pro.core.stats.AppBlockTally.Tally
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for per-app blocking statistics.
 *
 * The behaviour being fixed: per-app numbers lived only in memory keyed by package, so a service
 * restart erased them and one failed label lookup renamed a known app to "Unattributed".
 */
class AppBlockTallyTest {

    @Test
    fun firstQueryCreatesATallyWithTheDisplayName() {
        val t = AppBlockTally.merge(null, "com.example.browser", "Browser", blocked = true)
        assertEquals("Browser", t.appName)
        assertEquals(1L, t.totalQueries)
        assertEquals(1L, t.blockedQueries)
    }

    @Test
    fun aMissingNameDoesNotEraseTheNameAlreadyLearned() {
        // The regression: the live map overwrote the label with "Unattributed" on a bad lookup.
        val known = Tally("com.example.browser", "Browser", totalQueries = 10, blockedQueries = 2)
        val merged = AppBlockTally.merge(known, "com.example.browser", appName = null, blocked = true)
        assertEquals("a known name must survive a failed lookup", "Browser", merged.appName)
        assertEquals(11L, merged.totalQueries)
        assertEquals(3L, merged.blockedQueries)
    }

    @Test
    fun aBlankNameFallsBackToTheStoredOneThenToThePackage() {
        val known = Tally("com.x", "X App", 1, 0)
        assertEquals("X App", AppBlockTally.merge(known, "com.x", "   ", false).appName)
        assertEquals("com.x", AppBlockTally.merge(null, "com.x", "", false).appName)
    }

    @Test
    fun blockRateIsZeroRatherThanNaNWhenNothingWasQueried() {
        val empty = Tally("com.x", "X", totalQueries = 0, blockedQueries = 0)
        assertEquals(0.0, empty.blockRate, 0.0001)
    }

    @Test
    fun rankingPutsRealAdLoadAboveATinyPerfectRatio() {
        // The bug a naive implementation has: 1/1 = 100% would outrank a browser with 9k blocked.
        val noise = Tally("com.tiny", "Tiny", totalQueries = 1, blockedQueries = 1)
        val browser = Tally("com.browser", "Browser", totalQueries = 20_000, blockedQueries = 9_000)
        assertEquals("volume of blocked queries wins", "com.browser", AppBlockTally.rank(listOf(noise, browser)).first().packageName)
    }

    @Test
    fun rankingIsDeterministicForEqualTallies() {
        val a = Tally("com.a", "A", 5, 2)
        val b = Tally("com.b", "B", 5, 2)
        assertEquals(listOf("com.a", "com.b"), AppBlockTally.rank(listOf(b, a)).map { it.packageName })
    }

    @Test
    fun worstOffendersHonourTheThresholdAndLimit() {
        val tallies = (1..10).map { Tally("com.app$it", "App $it", 100, it.toLong()) }
        val worst = AppBlockTally.worstOffenders(tallies, minBlocked = 5, limit = 3)
        assertEquals(3, worst.size)
        assertEquals("most blocked first", "com.app10", worst.first().packageName)
        assertTrue("only apps over the threshold", worst.all { it.blockedQueries >= 5 })
    }

    @Test
    fun overallRateIsNullWhenNothingWasMeasured() {
        assertEquals(null, AppBlockTally.overallBlockRate(emptyList()))
        val rate = AppBlockTally.overallBlockRate(
            listOf(Tally("a", "A", 3, 1), Tally("b", "B", 1, 1))
        )
        assertEquals("1+1 blocked of 4 total", 0.5, rate!!, 0.0001)
    }
}
