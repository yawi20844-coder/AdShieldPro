package com.adshield.pro.core

import com.adshield.pro.core.federated.ShareGate
import com.adshield.pro.core.federated.ShareCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * EV-012 — the client-side share gate. Pins the privacy contract: consent is mandatory,
 * the local threshold gates everything, and the payload type cannot carry anything but
 * (domain, shape label).
 */
class ShareGateTest {

    @Test
    fun nothingIsSharedWithoutConsent() {
        val decisions = ShareGate.evaluate(
            listOf(ShareCandidate("beacon.evil.example", "regular-interval", 50)),
            consent = false
        )
        assertFalse(decisions.single().share)
        assertNull("no payload may exist without consent", decisions.single().payload)
    }

    @Test
    fun localThresholdGatesSharing() {
        val decisions = ShareGate.evaluate(
            listOf(
                ShareCandidate("beacon.evil.example", "regular-interval", 4),
                ShareCandidate("beacon2.evil.example", "regular-interval", 5)
            ),
            consent = true
        )
        assertFalse("one sighting is noise", decisions[0].share)
        assertTrue("at threshold it becomes reportable", decisions[1].share)
    }

    @Test
    fun payloadCarriesExactlyDomainAndShape() {
        val decisions = ShareGate.evaluate(
            listOf(ShareCandidate("beacon.evil.example", "regular-interval", 50)),
            consent = true
        )
        val payload = decisions.single().payload!!
        assertEquals("beacon.evil.example", payload.domain)
        assertEquals("regular-interval", payload.shapeLabel)
        // Compile-time truth: SharePayload has exactly two fields, so nothing else can leak.
    }

    @Test
    fun freeTextShapeLabelsAreRefused() {
        val decisions = ShareGate.evaluate(
            listOf(ShareCandidate("beacon.evil.example", "seen at user's home 03:15", 50)),
            consent = true
        )
        assertFalse("shape labels are coarse tokens, not a side channel", decisions.single().share)
    }
}
