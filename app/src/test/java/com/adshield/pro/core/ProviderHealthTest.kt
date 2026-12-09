package com.adshield.pro.core

import com.adshield.pro.core.dns.DnsFailureDiagnostics
import com.adshield.pro.core.dns.ProviderHealth
import com.adshield.pro.core.dns.ProviderHealth.Health
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for EV-002 provider health intelligence.
 *
 * The feature exists because "the internet is slow" and "the resolver you picked is failing" look
 * identical to a user. These tests pin the properties that keep its labels honest:
 *
 *  - a verdict needs enough samples (no "Healthy" after two queries),
 *  - a success resets the consecutive-failure streak,
 *  - the EWMA converges toward recent latency and never leaves [-inf, +inf],
 *  - the observer is bounded and never mutates resolver behaviour,
 *  - stored failure text is a category, never a raw exception message.
 */
class ProviderHealthTest {

    private fun tracker() = ProviderHealth.Tracker(maxEndpoints = 4, alpha = 0.5)

    @Test
    fun aFreshEndpointIsNotCalledHealthy() {
        val t = tracker()
        t.recordSuccess("https://dns.example/dns-query", "DOH", 40, nowMs = 1_000)
        val snapshot = t.snapshot("https://dns.example/dns-query", "DOH")
        assertNotNull(snapshot)
        assertEquals(Health.INSUFFICIENT, snapshot!!.health)
        assertTrue("label must state the sample count", snapshot.describe().contains("1 ok"))
    }

    @Test
    fun enoughSuccessesProduceHealthyWithALatencyEstimate() {
        val t = tracker()
        repeat(ProviderHealth.MIN_SAMPLES_FOR_VERDICT) { i ->
            t.recordSuccess("1.1.1.1", "DOT", 50, nowMs = 1_000L + i)
        }
        val snapshot = t.snapshot("1.1.1.1", "DOT")!!
        assertEquals(Health.HEALTHY, snapshot.health)
        assertEquals(50.0, snapshot.latencyEwmaMs!!, 0.5)
        assertEquals(0, snapshot.consecutiveFailures)
    }

    @Test
    fun aSuccessResetsTheFailureStreak() {
        // A provider that fails twice then succeeds is not "degraded": streaks are consecutive.
        val t = tracker()
        t.recordFailure("9.9.9.9", "DOH", "timeout", 1_000)
        t.recordFailure("9.9.9.9", "DOH", "timeout", 2_000)
        t.recordSuccess("9.9.9.9", "DOH", 30, 3_000)
        val snapshot = t.snapshot("9.9.9.9", "DOH")!!
        assertEquals(0, snapshot.consecutiveFailures)
        assertEquals(2, snapshot.failures)
        assertEquals(1, snapshot.successes)
    }

    @Test
    fun consecutiveFailuresEscalateDegradedThenDown() {
        val t = tracker()
        repeat(ProviderHealth.DEGRADED_AFTER_FAILURES) {
            t.recordFailure("quad9.example", "DOH", "TLS/certificate error", 1_000L + it)
        }
        assertEquals(Health.DEGRADED, t.snapshot("quad9.example", "DOH")!!.health)
        repeat(ProviderHealth.DOWN_AFTER_FAILURES - ProviderHealth.DEGRADED_AFTER_FAILURES) {
            t.recordFailure("quad9.example", "DOH", "TLS/certificate error", 2_000L + it)
        }
        assertEquals(Health.DOWN, t.snapshot("quad9.example", "DOH")!!.health)
    }

    @Test
    fun slowButWorkingIsReportedSeparatelyFromFailure() {
        val t = tracker()
        repeat(ProviderHealth.MIN_SAMPLES_FOR_VERDICT) {
            t.recordSuccess("slow.example", "DOH", (ProviderHealth.SLOW_LATENCY_MS + 500).toInt(), 1_000L + it)
        }
        val snapshot = t.snapshot("slow.example", "DOH")!!
        assertEquals(Health.SLOW, snapshot.health)
        assertEquals(0, snapshot.consecutiveFailures)
        assertTrue("slow advice must not claim the provider is failing",
            snapshot.health.advice.contains("Usable"))
    }

    @Test
    fun theEwmaTracksRecentLatencyAndIsBounded() {
        val t = ProviderHealth.Tracker(alpha = 0.5)
        t.recordSuccess("a.example", "DOH", 100, 1_000)
        assertEquals(100.0, t.snapshot("a.example", "DOH")!!.latencyEwmaMs!!, 0.01)
        t.recordSuccess("a.example", "DOH", 300, 1_100)
        // alpha 0.5: 0.5*300 + 0.5*100 = 200
        assertEquals(200.0, t.snapshot("a.example", "DOH")!!.latencyEwmaMs!!, 0.01)
        assertTrue("EWMA must stay finite", t.snapshot("a.example", "DOH")!!.latencyEwmaMs!!.isFinite())
    }

    @Test
    fun failureCategoriesAreAFixedVocabularyNotRawMessages() {
        val t = tracker()
        val category = DnsFailureDiagnostics.categorize(java.net.SocketTimeoutException("private.example.com"))
        t.recordFailure("p.example", "DOH", category.name, 1_000)
        val snapshot = t.snapshot("p.example", "DOH")!!
        assertEquals("TIMEOUT", snapshot.lastFailureCategory)
        assertTrue("raw host must never be stored",
            !snapshot.describe().contains("private.example.com"))
    }

    @Test
    fun theTrackerIsBoundedAndEvictsLeastRecentlyUsed() {
        val t = ProviderHealth.Tracker(maxEndpoints = 3)
        t.recordSuccess("one.example", "DOH", 10, 1_000)
        t.recordSuccess("two.example", "DOH", 10, 2_000)
        t.recordSuccess("three.example", "DOH", 10, 3_000)
        t.recordSuccess("four.example", "DOH", 10, 4_000)
        assertEquals(3, t.size())
        assertNull("oldest endpoint must be evicted", t.snapshot("one.example", "DOH"))
        assertNotNull(t.snapshot("four.example", "DOH"))
    }

    @Test
    fun worstProblemPrefersDownOverSlowAndReturnsNullWhenEverythingIsFine() {
        val t = ProviderHealth.Tracker(maxEndpoints = 8)
        repeat(ProviderHealth.MIN_SAMPLES_FOR_VERDICT) { t.recordSuccess("fine.example", "DOH", 20, 1_000L + it) }
        assertNull("a healthy tracker has no problem to report", t.worstProblem())

        repeat(ProviderHealth.MIN_SAMPLES_FOR_VERDICT) {
            t.recordSuccess("slow.example", "DOT", (ProviderHealth.SLOW_LATENCY_MS + 100).toInt(), 2_000L + it)
        }
        assertEquals("slow.example", t.worstProblem()?.endpoint)

        repeat(ProviderHealth.DOWN_AFTER_FAILURES) { t.recordFailure("dead.example", "DOH", "NETWORK", 3_000L + it) }
        assertEquals("a dead provider outranks a slow one", "dead.example", t.worstProblem()?.endpoint)
    }

    @Test
    fun protocolIsNormalisedSoTheSameEndpointIsNotTrackedTwice() {
        val t = tracker()
        t.recordSuccess("dns.example", "doh", 10, 1_000)
        val snapshot = t.snapshot("dns.example", "DOH")
        assertNotNull("lower-case protocol must map to the same entry", snapshot)
        assertEquals("DOH", snapshot!!.protocol)
        assertEquals(1, t.size())
    }

    @Test
    fun theSettingsLineIsSilentWhenHealthyAndActionableWhenNot() {
        val t = ProviderHealth.Tracker(maxEndpoints = 8)
        assertNull("a brand-new install must not show a meaningless health line",
            ProviderHealth.settingsLine(t))

        repeat(ProviderHealth.MIN_SAMPLES_FOR_VERDICT) { t.recordSuccess("ok.example", "DOH", 25, 1_000L + it) }
        assertNull("a healthy provider produces no line at all", ProviderHealth.settingsLine(t))

        repeat(ProviderHealth.DOWN_AFTER_FAILURES) { t.recordFailure("dead.example", "DOT", "TIMEOUT", 2_000L + it) }
        val line = ProviderHealth.settingsLine(t)
        assertNotNull(line)
        assertTrue("line must name the endpoint: $line", line!!.contains("dead.example"))
        assertTrue("line must carry sample counts: $line", line.contains("failed"))
        assertTrue("line must give an action: $line", line.contains("Switch provider"))
    }

    @Test
    fun theObserverNeverChangesResolverBehaviour() {
        // A contract test: the tracker exposes no method that could reorder, disable, or switch a
        // provider. If this class ever gains one, this test's intent (and the Settings copy that
        // says "informational only") must be revisited deliberately.
        val methods = ProviderHealth.Tracker::class.java.declaredMethods.map { it.name }.toSet()
        val forbidden = setOf("switch", "failover", "promote", "disable", "select", "setProvider", "reorder")
        val offenders = methods.filter { m -> forbidden.any { f -> m.contains(f, ignoreCase = true) } }
        assertEquals("ProviderHealth must stay observational: $offenders", emptyList<String>(), offenders)
    }
}
