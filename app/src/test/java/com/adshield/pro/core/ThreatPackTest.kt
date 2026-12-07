package com.adshield.pro.core

import com.adshield.pro.core.intel.PhilippineThreatPack
import com.adshield.pro.core.intel.ThreatPackLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** EV-011 — threat pack: loader integrity, boundary-safe matching, brand watchlist. */
class ThreatPackTest {

    @Test
    fun loaderParsesAValidPackAndRejectsGarbage() {
        val pack = ThreatPackLoader.parse(
            """
            # fixture pack
            PACK:ci-fixture
            ASOF:1780000000000
            D:ads-network.example
            D:tracker-corp.test
            B:gcash
            """.trimIndent()
        )
        assertNotNull(pack)
        assertEquals("ci-fixture", pack!!.id)
        assertEquals(2, pack.domains.size)

        assertNull(ThreatPackLoader.parse("not a pack"))
        assertNull("missing ASOF is malformed", ThreatPackLoader.parse("PACK:x\nD:a.example\n"))
        assertNull("blank domain is malformed", ThreatPackLoader.parse("PACK:x\nASOF:1\nD:  \n"))
    }

    @Test
    fun packMatchingRespectsLabelBoundaries() {
        val pack = ThreatPackLoader.parse("PACK:x\nASOF:1\nD:ads-network.example\n")!!
        assertTrue(pack.containsHost("ads-network.example"))
        assertTrue(pack.containsHost("a.b.ads-network.example"))
        assertFalse("suffix collision is not membership", pack.containsHost("notads-network.example"))
        assertFalse(pack.containsHost("ads-network.example.evil.test"))
    }

    @Test
    fun phWatchlistMatchesTheRepoBrandSource() {
        assertTrue(PhilippineThreatPack.WATCHED_BRANDS.contains("gcash"))
        assertTrue(PhilippineThreatPack.WATCHED_BRANDS.contains("bpi"))
        assertFalse("global brands are not in the PH pack", PhilippineThreatPack.WATCHED_BRANDS.contains("paypal"))
    }

    @Test
    fun goldenRule_lookalikeIsALeadButTheBrandItselfNeverIs() {
        assertTrue(
            "a gcash lookalike must be a lead",
            PhilippineThreatPack.lookalikeLead("gcash-wallet.ph")
        )
        assertFalse(
            "gcash.com itself must never be a lead",
            PhilippineThreatPack.lookalikeLead("gcash.com")
        )
    }
}
