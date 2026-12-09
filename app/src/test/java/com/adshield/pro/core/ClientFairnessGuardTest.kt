package com.adshield.pro.core

import com.adshield.pro.core.dns.ClientFairnessGuard
import com.adshield.pro.core.dns.ClientFairnessGuard.Admission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for finding F-01: the DNS path bounded *total* concurrency but not per-client
 * concurrency, so one app could hold every slot and give every other app SERVFAIL.
 */
class ClientFairnessGuardTest {

    private fun guard(
        maxInFlight: Int = 20,
        perClientCap: Int = 5,
        reserved: Int = 5,
        idleEvictionMs: Long = 60_000L,
        maxTrackedClients: Int = 64
    ) = ClientFairnessGuard(maxInFlight, perClientCap, reserved, idleEvictionMs, maxTrackedClients)

    @Test
    fun oneNoisyClientCannotStarveANewcomer() {
        val g = guard()
        // The noisy client is allowed above its soft cap only while a reserve exists for others.
        var granted = 0
        repeat(40) {
            val d = g.admit("com.noisy", 1_000L + it)
            if (d.admission == Admission.ALLOW) granted++ else assertTrue(d.reason.isNotEmpty())
        }
        assertEquals("noisy client must stop at ceiling minus reserve", 15, granted)
        val newcomer = g.admit("com.browser", 2_000L)
        assertEquals("the reserve must still admit another app", Admission.ALLOW, newcomer.admission)
        assertNotNull(newcomer.token)
    }

    @Test
    fun aClientAtItsSoftCapIsRefusedOnceTheReserveIsConsumed() {
        val g = guard()
        repeat(5) { assertEquals(Admission.ALLOW, g.admit("com.a", 100L + it).admission) }
        // 15 free above nothing: the reserve (5) is still intact, so exceeding the cap is allowed.
        repeat(10) { assertEquals(Admission.ALLOW, g.admit("com.a", 200L + it).admission) }
        val refused = g.admit("com.a", 300L)
        assertEquals(Admission.CLIENT_SATURATED, refused.admission)
        assertNull(refused.token)
        assertEquals(1L, g.rejectionsFor("com.a"))
    }

    @Test
    fun theGlobalCeilingIsReportedSeparatelyFromClientSaturation() {
        val g = guard(maxInFlight = 6, perClientCap = 4, reserved = 1)
        repeat(3) { assertEquals(Admission.ALLOW, g.admit("com.a", 1L).admission) }
        repeat(3) { assertEquals(Admission.ALLOW, g.admit("com.b", 1L).admission) }
        val d = g.admit("com.c", 1L)
        assertEquals(Admission.GLOBAL_SATURATED, d.admission)
        assertTrue("the reason must say which ceiling was hit", d.reason.contains("global ceiling"))
    }

    @Test
    fun aStaleTokenCannotReleaseSomeoneElsesSlot() {
        val g = guard()
        val stale = g.admit("com.a", 1_000L)
        assertTrue(g.release("com.a", stale.token))
        val current = g.admit("com.a", 1_001L)
        assertNotNull(current.token)
        // The stale query finishes late and tries to release again: it must be a no-op.
        assertFalse("a double release must not free the replacement", g.release("com.a", stale.token))
        assertEquals("the replacement still owns its slot", 1, g.inFlightFor("com.a", 1_002L))
        assertEquals(1, g.inFlight(1_002L))
    }

    @Test
    fun releaseIsIdempotentAndSafeForAnUnknownClient() {
        val g = guard()
        val d = g.admit("com.a", 1L)
        assertTrue(g.release("com.a", d.token))
        assertFalse(g.release("com.a", d.token))
        assertFalse(g.release("com.never-seen", 42L))
        assertFalse("null token must be rejected rather than counted", g.release("com.a", null))
        assertEquals(0, g.inFlight(2L))
    }

    @Test
    fun anEmptyClientKeyIsRefusedRatherThanPooledIntoOneBucket() {
        val g = guard()
        val d = g.admit("", 1L)
        assertEquals(Admission.CLIENT_SATURATED, d.admission)
        assertTrue("the reason must explain the refusal", d.reason.contains("no client identity"))
        assertEquals(0, g.inFlight(1L))
    }

    @Test
    fun idleClientsAreForgottenButLiveSlotsNeverAre() {
        val g = guard(idleEvictionMs = 1_000L)
        val live = g.admit("com.live", 0L)
        val idle = g.admit("com.idle", 0L)
        assertTrue(g.release("com.idle", idle.token))
        assertEquals(0, g.inFlightFor("com.idle", 20L))
        // After the idle window the empty client disappears, but the live slot is untouched.
        assertEquals(1, g.inFlight(5_000L))
        assertTrue(g.busiestClients(5_000L).none { it.first == "com.idle" })
        assertTrue("the live client must still be listed", g.busiestClients(5_000L).any { it.first == "com.live" })
        assertTrue(g.release("com.live", live.token))
    }

    @Test
    fun theTrackedClientMapIsBoundedUnderManyDistinctIdentities() {
        val g = guard(maxTrackedClients = 8, idleEvictionMs = 10L)
        repeat(200) { i ->
            val d = g.admit("com.app$i", 1_000L + i)
            g.release("com.app$i", d.token)
        }
        val listed = g.busiestClients(5_000L, limit = 50)
        assertTrue("the snapshot must stay small, was ${listed.size}", listed.size <= 8)
    }

    @Test
    fun busiestClientsIsRankedAndDeterministic() {
        val g = guard()
        repeat(3) { g.admit("com.a", 1L) }
        g.admit("com.b", 1L)
        g.admit("com.c", 1L)
        g.admit("com.c", 1L)
        val ranked = g.busiestClients(2L)
        assertEquals(listOf("com.a" to 3, "com.c" to 2, "com.b" to 1), ranked)
    }

    @Test
    fun clearDropsEverySlot() {
        val g = guard()
        g.admit("com.a", 1L)
        g.admit("com.b", 1L)
        g.clear()
        assertEquals(0, g.inFlight(2L))
        assertEquals(0, g.inFlightFor("com.a", 2L))
    }

    @Test
    fun invalidConstructionIsRejectedInsteadOfSilentlyDisabled() {
        var threw = false
        try {
            ClientFairnessGuard(maxInFlight = 10, perClientCap = 2, reservedSlots = 10)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue("a reserve equal to the ceiling would disable the guard", threw)
    }

    @Test
    fun defaultsScaleWithTheCeiling() {
        assertEquals(2, ClientFairnessGuard.defaultPerClientCap(4))
        assertEquals(24, ClientFairnessGuard.defaultPerClientCap(96))
        assertEquals(1, ClientFairnessGuard.defaultReservedSlots(4))
        assertEquals(24, ClientFairnessGuard.defaultReservedSlots(96))
        // Constructing with the defaults must always be valid.
        ClientFairnessGuard()
    }
}
