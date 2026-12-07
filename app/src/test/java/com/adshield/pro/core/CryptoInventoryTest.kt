package com.adshield.pro.core

import com.adshield.pro.core.crypto.CryptoInventory
import com.adshield.pro.core.crypto.CryptoInventory.Purpose
import com.adshield.pro.core.crypto.CryptoInventory.QuantumRisk
import com.adshield.pro.core.crypto.CryptoInventory.Usage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the cryptographic inventory's verdicts and advice.
 *
 * Two defects pinned, both measured against the old classify():
 *
 * 1. MD5, SHA-1, DES and RC4 were labelled `NOT_CRYPTO` - "Not a cryptographic primitive".
 *    They are cryptographic primitives; they are broken ones. The label said "not our problem"
 *    about every deprecated algorithm in the inventory, which is the opposite of the finding
 *    the evidence record is attached to.
 *
 * 2. The replacement advice was a single fixed sentence naming AES-256-GCM. For RSA-1024 and
 *    for SHA-1 the inventory told the operator to "use AES", which is a confidentiality cipher.
 *    Following that advice replaces a signature scheme with a symmetric key. Advice in an audit
 *    tool must be safe to act on, so it now names a replacement of the same primitive class.
 */
class CryptoInventoryTest {

    private fun assess(alg: String, bits: Int? = null, purpose: Purpose = Purpose.DATA_AT_REST) =
        CryptoInventory.classify(Usage("test-key", alg, purpose, bits), todayMs = 1_000L)

    @Test
    fun deprecatedPrimitivesAreNotLabelledNotCrypto() {
        for (alg in listOf("MD5", "SHA-1", "SHA1", "DES", "RC4", "3DES")) {
            val a = assess(alg)
            assertTrue("$alg must be flagged deprecated", a.deprecated)
            assertFalse(
                "$alg is a cryptographic primitive, just a broken one",
                a.quantumRisk == QuantumRisk.NOT_CRYPTO
            )
        }
    }

    @Test
    fun aDeprecatedHashIsNotToldToUseACipher() {
        val advice = assess("SHA-1", purpose = Purpose.HASHING).recommendation
        assertTrue("must name a hash replacement, was: $advice", advice.contains("SHA-256"))
        assertFalse("a hash must never be replaced with a cipher, was: $advice", advice.contains("AES"))
    }

    @Test
    fun deprecatedPasswordHashingGetsKdfAdvice() {
        val advice = assess("MD5", purpose = Purpose.HASHING).recommendation
        assertTrue("must warn that a plain hash is not password storage, was: $advice",
            advice.contains("KDF") || advice.contains("Argon2"))
    }

    @Test
    fun anUndersizedRsaKeyIsToldToUseAKeyAlgorithmNotACipher() {
        val advice = assess("RSA", bits = 1024).recommendation
        assertTrue("must name RSA-3072+/ECDSA, was: $advice",
            advice.contains("RSA-3072") || advice.contains("ECDSA"))
        assertFalse("a key algorithm must not be replaced with a cipher, was: $advice", advice.contains("AES-256-GCM"))
    }

    @Test
    fun aDeprecatedCipherIsToldToUseAuthenticatedEncryption() {
        val advice = assess("DES").recommendation
        assertTrue("must name AES-GCM, was: $advice", advice.contains("AES-256-GCM"))
        assertTrue("must require authentication, was: $advice", advice.contains("authenticated"))
    }

    @Test
    fun keySizeDeterminesDeprecationForRsaAndEc() {
        assertTrue("RSA-1024 is below policy", assess("RSA", 1024).deprecated)
        assertFalse("RSA-4096 meets policy", assess("RSA", 4096).deprecated)
        assertTrue("EC-224 is below policy", assess("EC", 224).deprecated)
        assertFalse("ECDSA-256 meets policy", assess("ECDSA", 256).deprecated)
    }

    @Test
    fun publicKeyAlgorithmsAreQuantumVulnerable() {
        for (alg in listOf("RSA", "ECDSA", "X25519", "DH", "Diffie-Hellman")) {
            assertEquals(
                "$alg falls to Shor's algorithm",
                QuantumRisk.QUANTUM_VULNERABLE,
                assess(alg, 4096, Purpose.TRANSPORT_KEX).quantumRisk
            )
        }
    }

    @Test
    fun postQuantumAlgorithmsAreRecognised() {
        for (alg in listOf("ML-KEM-768", "ML-DSA-65", "SLH-DSA-SHA2-128s", "Kyber1024")) {
            assertEquals("$alg resists Shor", QuantumRisk.QUANTUM_SAFE, assess(alg, null, Purpose.TRANSPORT_KEX).quantumRisk)
        }
    }

    @Test
    fun symmetricKeySizeDeterminesTheQuantumVerdict() {
        assertEquals(QuantumRisk.QUANTUM_SAFE, assess("AES", 256).quantumRisk)
        assertEquals(QuantumRisk.QUANTUM_WEAKENED, assess("AES", 128).quantumRisk)
        assertEquals(QuantumRisk.QUANTUM_SAFE, assess("ChaCha20", 256).quantumRisk)
    }

    @Test
    fun aQuantumVulnerableTransportKeyGetsHybridAdvice() {
        val advice = assess("X25519", 256, Purpose.TRANSPORT_KEX).recommendation
        assertTrue("must name a hybrid KEX, was: $advice", advice.contains("ML-KEM") || advice.contains("hybrid"))
    }

    @Test
    fun signingAdviceNeverClaimsPostQuantumApkSigningExists() {
        val advice = assess("RSA", 4096, Purpose.SIGNING).recommendation
        assertFalse(
            "Android APK signing is not post-quantum today; the inventory must not imply it is",
            advice.contains("PQ-signed") && !advice.contains("Do NOT")
        )
    }

    @Test
    fun keyAgeIsMeasuredFromTheLaterOfCreationAndRotation() {
        val day = 86_400_000L
        val descriptor = CryptoInventory.KeyDescriptor(
            label = "app keys",
            keys = listOf(
                CryptoInventory.KeyRecord(
                    alias = "old", algorithm = "AES",
                    createdAtMs = 0L, lastRotatedMs = null, rotationIntervalDays = 30, extractable = false
                ),
                CryptoInventory.KeyRecord(
                    alias = "fresh", algorithm = "AES",
                    createdAtMs = 0L, lastRotatedMs = 100 * day, rotationIntervalDays = 30, extractable = false
                )
            ),
            algorithms = emptyList(),
            hardwareBacked = true
        )
        val a = CryptoInventory.assess(descriptor, 120 * day)
        val aliases = a.keyFindings.map { it.alias }
        assertTrue("the never-rotated key is overdue", aliases.contains("old"))
        assertFalse("the recently rotated key is not", aliases.contains("fresh"))
    }

    @Test
    fun extractableKeyMaterialIsReported() {
        val descriptor = CryptoInventory.KeyDescriptor(
            label = "keys",
            keys = listOf(
                CryptoInventory.KeyRecord(
                    alias = "soft", algorithm = "RSA",
                    createdAtMs = 0L, lastRotatedMs = 0L, rotationIntervalDays = 365, extractable = true
                )
            ),
            algorithms = emptyList(),
            hardwareBacked = false
        )
        val a = CryptoInventory.assess(descriptor, 1_000L)
        assertTrue(
            "an extractable key must be reported as not hardware-confined",
            a.keyFindings.any { it.issue.contains("Extractable") }
        )
        assertTrue(
            "the summary must say keys are software-only",
            a.summary.contains("software-only")
        )
    }

    @Test
    fun theSummaryCountsDeprecatedAndQuantumVulnerableUsages() {
        val descriptor = CryptoInventory.KeyDescriptor(
            label = "mixed",
            keys = emptyList(),
            algorithms = listOf(
                Usage("tls", "X25519", Purpose.TRANSPORT_KEX, 256),
                Usage("hash", "SHA-1", Purpose.HASHING)
            ),
            hardwareBacked = true
        )
        val a = CryptoInventory.assess(descriptor, 1_000L)
        assertTrue("summary must count the deprecated usage", a.summary.contains("1 deprecated"))
        assertTrue("summary must count the quantum-vulnerable usage", a.summary.contains("1 quantum-vulnerable"))
    }
}
