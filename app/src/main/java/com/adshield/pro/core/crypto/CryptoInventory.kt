package com.adshield.pro.core.crypto

import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource

/**
 * Cryptographic agility and post-quantum readiness assessment.
 *
 * This is an *inventory and migration-planning* engine. It reads declared algorithm usage
 * (from code inventory, resolver configuration and key descriptors) and reports:
 *  - deprecated / weak algorithms in use
 *  - key lifecycle data (created, expires, rotated-in) and rotation debt
 *  - which parts of the app are quantum-vulnerable (all classic public-key crypto is)
 *  - which are quantum-safe (symmetric ≥256-bit, SHA-2/3) and which need hybrid KEX/PQ
 *    signature migration under NIST FIPS 203 (ML-KEM), 204 (ML-DSA), 205 (SLH-DSA)
 *
 * It never claims quantum resistance for code that does not implement PQ algorithms.
 */
object CryptoInventory {

    enum class Purpose(val label: String) {
        TRANSPORT_KEX("Transport key exchange"),
        TRANSPORT_AUTH("Transport authentication"),
        SIGNING("Application signing"),
        DATA_AT_REST("Data at rest encryption"),
        HASHING("Integrity hashing"),
        MAC("Message authentication"),
        KEY_DERIVATION("Key derivation"),
        RANDOM("Randomness")
    }

    data class Usage(
        val label: String,
        val algorithm: String,
        val purpose: Purpose,
        val keyBits: Int? = null,
        val location: String = ""
    )

    data class KeyRecord(
        val alias: String,
        val algorithm: String,
        val createdAtMs: Long,
        val lastRotatedMs: Long? = null,
        val rotationIntervalDays: Int = 365,
        val extractable: Boolean = false,
        val userAuthenticationRequired: Boolean = false
    )

    data class KeyDescriptor(
        val label: String,
        val algorithms: List<Usage>,
        val keys: List<KeyRecord> = emptyList(),
        /** Keystore hardware backing, when known. */
        val hardwareBacked: Boolean? = null
    )

    enum class QuantumRisk(val label: String) {
        QUANTUM_VULNERABLE("Vulnerable to Shor's algorithm"),
        QUANTUM_WEAKENED("Weakened (needs larger parameters)"),
        QUANTUM_SAFE("Symmetric — Grover halves security margin"),
        NOT_CRYPTO("Not a cryptographic primitive")
    }

    data class AlgorithmAssessment(
        val usage: Usage,
        val quantumRisk: QuantumRisk,
        val deprecated: Boolean,
        val recommendation: String
    )

    data class Assessment(
        val descriptor: KeyDescriptor,
        val algorithms: List<AlgorithmAssessment>,
        val keyFindings: List<KeyFinding>,
        val evidence: List<EvidenceRecord>,
        val summary: String
    )

    data class KeyFinding(
        val alias: String,
        val issue: String,
        val ageDays: Long,
        val overdueByDays: Long,
        val detail: String
    )

    private val DEPRECATED = setOf("md5", "sha1", "sha-1", "des", "3des", "rc2", "rc4", "blowfish")
    private val CLASSIC_PUBLIC_KEY = setOf("rsa", "ecdsa", "ec", "ecdh", "dsa", "dh", "diffie-hellman", "x25519")

    fun classify(usage: Usage, todayMs: Long): AlgorithmAssessment {
        val alg = usage.algorithm.lowercase().replace("_", "-")
        val bits = usage.keyBits
        val deprecated = DEPRECATED.any { alg.contains(it) } ||
            (bits != null && alg.contains("rsa") && bits < 2048) ||
            (bits != null && alg.contains("ec") && bits < 256)
        val quantumRisk = when {
            CLASSIC_PUBLIC_KEY.any { alg.contains(it) } || alg.contains("rsa") ->
                if (alg == "x25519" || alg.startsWith("ml") || alg.contains("kyber")) {
                    if (alg.startsWith("ml") || alg.contains("kyber")) QuantumRisk.QUANTUM_SAFE
                    else QuantumRisk.QUANTUM_VULNERABLE
                } else QuantumRisk.QUANTUM_VULNERABLE
            alg.contains("ml-kem") || alg.contains("mlkem") || alg.contains("ml-dsa") || alg.contains("mldsa") ||
                alg.contains("slh-dsa") || alg.contains("sphincs") || alg.contains("kyber") -> QuantumRisk.QUANTUM_SAFE
            alg.contains("aes") -> if (bits != null && bits < 256) QuantumRisk.QUANTUM_WEAKENED else QuantumRisk.QUANTUM_SAFE
            alg.contains("chacha20") -> QuantumRisk.QUANTUM_SAFE
            alg.contains("sha-2") || alg.contains("sha256") || alg.contains("sha-256") ||
                alg.contains("sha-3") || alg.contains("sha384") || alg.contains("sha-384") ||
                alg.contains("sha512") || alg.contains("sha-512") -> QuantumRisk.QUANTUM_SAFE
            deprecated -> QuantumRisk.NOT_CRYPTO
            else -> QuantumRisk.QUANTUM_WEAKENED
        }
        val recommendation = when {
            deprecated -> "Replace: deprecated algorithm. Use AES-256-GCM for confidentiality, " +
                "SHA-256/384 for integrity, and RSA-3072+ or ECDSA P-256+ only where interoperability requires it."
            alg.contains("aes") && bits != null && bits < 256 ->
                "Upgrade to AES-256-GCM for a post-quantum symmetric margin."
            quantumRisk == QuantumRisk.QUANTUM_VULNERABLE && usage.purpose == Purpose.TRANSPORT_KEX ->
                "Plan hybrid key exchange (X25519MLKEM768 / ML-KEM-768 + X25519) once the TLS stack ships it. " +
                    "Android's Conscrypt support must be verified per API level before enabling."
            quantumRisk == QuantumRisk.QUANTUM_VULNERABLE && usage.purpose == Purpose.TRANSPORT_AUTH ->
                "Plan hybrid signature migration (ML-DSA) for long-lived identities; TLS certificate migration " +
                    "depends on the DoH/DoT provider, which is out of app control."
            quantumRisk == QuantumRisk.QUANTUM_VULNERABLE && usage.purpose == Purpose.SIGNING ->
                "Android APK signing is RSA/EC based. PQ signing support must come from the platform; " +
                    "track Android's APK signature scheme roadmap. Do NOT claim PQ-signed APKs today."
            quantumRisk == QuantumRisk.QUANTUM_SAFE -> "Keep. Verify key size stays at/above policy."
            else -> "Review at next rotation."
        }
        return AlgorithmAssessment(usage, quantumRisk, deprecated, recommendation)
    }

    fun assess(descriptor: KeyDescriptor, todayMs: Long): Assessment {
        val assessments = descriptor.algorithms.map { classify(it, todayMs) }
        val keyFindings = ArrayList<KeyFinding>()
        val evidence = ArrayList<EvidenceRecord>()

        for (key in descriptor.keys) {
            val last = key.lastRotatedMs ?: key.createdAtMs
            val ageMs = (todayMs - last).coerceAtLeast(0)
            val ageDays = ageMs / 86_400_000L
            val overdue = ageDays - key.rotationIntervalDays
            if (overdue > 0) {
                keyFindings.add(
                    KeyFinding(
                        alias = key.alias,
                        issue = "Rotation overdue",
                        ageDays = ageDays,
                        overdueByDays = overdue,
                        detail = "Key '${key.alias}' (${key.algorithm}) is $ageDays days old; policy is " +
                            "${key.rotationIntervalDays} days. Overdue by $overdue days."
                    )
                )
                evidence.add(
                    EvidenceRecord(
                        kind = EvidenceKind.OBSERVED,
                        source = EvidenceSource.CRYPTO_AUDIT,
                        summary = "Key rotation debt: ${key.alias}",
                        detail = "Age $ageDays days vs ${key.rotationIntervalDays}-day policy.",
                        polarity = EvidencePolarity.SUPPORTS,
                        weight = 0.5,
                        observedAtMs = todayMs,
                        subject = key.alias
                    )
                )
            }
            if (key.extractable) {
                keyFindings.add(
                    KeyFinding(
                        alias = key.alias,
                        issue = "Extractable key",
                        ageDays = ageDays,
                        overdueByDays = 0,
                        detail = "Key material for '${key.alias}' is marked extractable in software. Prefer " +
                            "non-extractable hardware-backed keys (Android Keystore StrongBox/TEE) for signing and envelope keys."
                    )
                )
                evidence.add(
                    EvidenceRecord(
                        kind = EvidenceKind.OBSERVED,
                        source = EvidenceSource.CRYPTO_AUDIT,
                        summary = "Extractable key: ${key.alias}",
                        detail = "Key is not confined to secure hardware.",
                        polarity = EvidencePolarity.SUPPORTS,
                        weight = 0.6,
                        observedAtMs = todayMs,
                        subject = key.alias
                    )
                )
            }
        }

        for (a in assessments.filter { it.deprecated }) {
            evidence.add(
                EvidenceRecord(
                    kind = EvidenceKind.OBSERVED,
                    source = EvidenceSource.CRYPTO_AUDIT,
                    summary = "Deprecated algorithm: ${a.usage.algorithm}",
                    detail = "${a.usage.label} uses ${a.usage.algorithm} (${a.usage.purpose.label}). ${a.recommendation}",
                    polarity = EvidencePolarity.SUPPORTS,
                    weight = 0.75,
                    observedAtMs = todayMs,
                    subject = a.usage.label
                )
            )
        }

        val pqVulnerable = assessments.count { it.quantumRisk == QuantumRisk.QUANTUM_VULNERABLE }
        val summary = buildString {
            append(descriptor.label).append(": ")
            append(assessments.size).append(" algorithm usages, ")
            append(assessments.count { it.deprecated }).append(" deprecated, ")
            append(pqVulnerable).append(" quantum-vulnerable public-key usages, ")
            append(keyFindings.size).append(" key lifecycle finding(s). ")
            append(when (descriptor.hardwareBacked) {
                true -> "Keys report hardware backing."
                false -> "Keys are software-only — no hardware protection reported."
                null -> "Hardware backing unknown."
            })
        }

        return Assessment(descriptor, assessments, keyFindings, evidence, summary)
    }

    /**
     * Migration plan in dependency order. Every step states its verification requirement —
     * a plan entry without a test is not a plan.
     */
    data class MigrationStep(
        val order: Int,
        val change: String,
        val rationale: String,
        val verifier: String,
        val rollback: String
    )

    fun migrationPlan(assessment: Assessment): List<MigrationStep> = buildList {
        val deprecated = assessment.algorithms.filter { it.deprecated }
        if (deprecated.isNotEmpty()) {
            add(
                MigrationStep(
                    1,
                    "Replace deprecated primitives: ${deprecated.map { it.usage.algorithm }.distinct().joinToString()}",
                    "Deprecated algorithms fail modern security baselines and are disallowed by stores.",
                    "Unit test asserting no production code path references the removed algorithm names.",
                    "Keep the old codec behind a feature flag for one release; revert flag on failure."
                )
            )
        }
        if (assessment.keyFindings.any { it.issue == "Extractable key" }) {
            add(
                MigrationStep(
                    next(),
                    "Move signing/envelope keys into Android Keystore with hardware backing.",
                    "Software-extractable keys can be exfiltrated with the app data.",
                    "Instrumented test: key generator returns hardware-backed key or explicit software fallback warning.",
                    "Keep previous key version alongside new key for verification of old artifacts."
                )
            )
        }
        if (assessment.keyFindings.any { it.issue == "Rotation overdue" }) {
            add(
                MigrationStep(
                    next(),
                    "Rotate overdue keys and enforce rotation scheduling.",
                    "Rotation bounds the impact window of an undetected key compromise.",
                    "Audit test: simulated clock beyond policy triggers rotation-required finding.",
                    "Retain old public keys for verification only; never re-use them for new signatures."
                )
            )
        }
        if (assessment.algorithms.any { it.quantumRisk == QuantumRisk.QUANTUM_VULNERABLE }) {
            add(
                MigrationStep(
                    next(),
                    "Add crypto-agility seam: algorithm identifiers + versioned envelopes, defaulting to current algorithms.",
                    "Post-quantum migration requires replacing algorithms without breaking stored data.",
                    "Round-trip test: envelope written with v1 (classic) reads after v2 (hybrid) is enabled.",
                    "Version field in envelopes; readers keep v1 support for the full retention window."
                )
            )
            add(
                MigrationStep(
                    next(),
                    "Evaluate ML-KEM hybrid key exchange for transport when Android Conscrypt/OkHttp expose it.",
                    "Store-now-decrypt-later attacks target captured traffic; hybrid KEX is the migration path.",
                    "Integration test against a TLS server advertising X25519MLKEM768; verify negotiated group.",
                    "Fall back to X25519 automatically; the agility seam selects by server capability."
                )
            )
        }
        if (isEmpty()) {
            add(
                MigrationStep(
                    1,
                    "No migration required by current inventory.",
                    "No deprecated primitives or overdue keys were found in the declared inventory.",
                    "Re-run the inventory at every release; add signatures for new algorithm usage.",
                    "Not applicable."
                )
            )
        }
    }

    private fun MutableList<MigrationStep>.next(): Int = size + 1
}
