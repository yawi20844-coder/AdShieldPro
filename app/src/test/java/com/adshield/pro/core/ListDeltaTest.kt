package com.adshield.pro.core

import com.adshield.pro.core.lists.DeltaApplier
import com.adshield.pro.core.lists.DeltaVerifier
import com.adshield.pro.core.lists.ListDelta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * EV-007 — signed blocklist deltas. Pins: signature is mandatory, tampering fails,
 * expired deltas are refused, apply is atomic and revertible, and contradictory
 * payloads are malformed.
 */
class ListDeltaTest {

    private val now = 1_780_000_000_000L
    private val dayMs = 24L * 60 * 60 * 1000

    private fun ecKeys(): Pair<ECPrivateKey, ECPublicKey> {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        return kp.private as ECPrivateKey to kp.public as ECPublicKey
    }

    private fun sign(delta: ListDelta, key: ECPrivateKey): String {
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(key)
        s.update(delta.canonicalBytes())
        return Base64.getEncoder().encodeToString(s.sign())
    }

    @Test
    fun signedDeltaVerifiesAndApplies() {
        val (priv, pub) = ecKeys()
        val delta = ListDelta(now - dayMs, additions = setOf("ads.newtracker.example"), removals = setOf("old.example"))
        val sig = sign(delta, priv)

        assertTrue(DeltaVerifier.verify(delta, sig, pub))
        val applier = DeltaApplier(initial = setOf("old.example", "keep.example"))
        val result = applier.apply(delta, sig, pub, now)
        assertTrue(result.resulting.contains("ads.newtracker.example"))
        assertFalse(result.resulting.contains("old.example"))
        assertTrue(result.resulting.contains("keep.example"))
    }

    @Test
    fun tamperedPayloadIsRejected() {
        val (priv, pub) = ecKeys()
        val delta = ListDelta(now - dayMs, additions = setOf("ads.newtracker.example"), removals = emptySet())
        val sig = sign(delta, priv)

        val tampered = ListDelta(delta.asOfMs, additions = setOf("evil.example"), removals = emptySet())
        assertFalse("signature must cover the exact payload", DeltaVerifier.verify(tampered, sig, pub))

        val applier = DeltaApplier(initial = setOf("keep.example"))
        val r = applier.apply(tampered, sig, pub, now)
        assertFalse(r.applied)
        assertEquals(setOf("keep.example"), r.resulting)
    }

    @Test
    fun wrongKeyIsRejected() {
        val (priv, _) = ecKeys()
        val (_, otherPub) = ecKeys()
        val delta = ListDelta(now - dayMs, additions = setOf("ads.newtracker.example"), removals = emptySet())
        assertFalse(DeltaVerifier.verify(delta, sign(delta, priv), otherPub))
    }

    @Test
    fun expiredDeltaIsRefused() {
        val (priv, pub) = ecKeys()
        val old = ListDelta(now - 60 * dayMs, additions = setOf("ads.newtracker.example"), removals = emptySet())
        val applier = DeltaApplier(initial = setOf("keep.example"))
        val r = applier.apply(old, sign(old, priv), pub, now)
        assertFalse("a dead channel degrades to the bundled snapshot", r.applied)
        assertTrue(r.reason.contains("expired"))
    }

    @Test
    fun parseRejectsMalformedAndContradictoryDeltas() {
        val good = ListDelta(now, additions = setOf("a.example"), removals = setOf("b.example"))
        val roundTrip = ListDelta.parseSigned(good.toSignedText("AAAA"))
        assertNotNull(roundTrip)
        assertEquals(good.additions, roundTrip!!.first.additions)

        assertNull(ListDelta.parseSigned("not a delta"))
        assertNull("add+remove of the same domain is contradictory", ListDelta.parseSigned(
            "LISTDELTA:1\nASOF:$now\nA:c.example\nR:c.example\nSIG:AAAA\n"
        ))
        assertNull("missing signature is malformed", ListDelta.parseSigned(
            "LISTDELTA:1\nASOF:$now\nA:c.example\n"
        ))
    }

    @Test
    fun applyIsRevertible() {
        val (priv, pub) = ecKeys()
        val delta = ListDelta(now - dayMs, additions = setOf("ads.newtracker.example"), removals = emptySet())
        val applier = DeltaApplier(initial = setOf("keep.example"))
        applier.apply(delta, sign(delta, priv), pub, now)
        assertTrue(applier.revertLast())
        assertEquals(setOf("keep.example"), applier.snapshot())
        assertFalse("nothing to revert", applier.revertLast())
    }
}
