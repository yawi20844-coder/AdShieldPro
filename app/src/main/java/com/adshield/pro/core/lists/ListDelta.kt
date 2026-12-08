package com.adshield.pro.core.lists

import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * EV-007 — Signed blocklist delta updates.
 *
 * The bundled curated feed is frozen at build time. This module defines the delta format,
 * its signature check and an atomic applier, so list freshness can travel through the
 * release channel the app already verifies instead of waiting for an app release.
 *
 * Threat model: a hostile delta's worst case is *overblocking* (never underblocking of
 * the security lists — those are additive-only in the pipeline), and it is bounded by:
 *  - a detached ECDSA P-256/SHA-256 signature over the canonical payload (bundled key),
 *  - expiry: a delta older than [maxAgeMs] is refused (a dead channel degrades back to
 *    the bundled snapshot instead of applying stale state forever),
 *  - the user allowlist (applied at lookup time by the consumer, always wins),
 *  - revert: [DeltaApplier.revertLast] restores the pre-apply snapshot.
 *
 * ECDSA P-256 is used deliberately: it verifies on Android API 29 and any JVM 17 without
 * extra libraries, unlike Ed25519 which is not uniformly available on API 29.
 */
data class ListDelta(
    val asOfMs: Long,
    val additions: Set<String>,
    val removals: Set<String>
) {
    /**
     * Canonical bytes: exactly what the signature covers. Deterministic by construction —
     * header first, then sorted "A:" lines, then sorted "R:" lines, LF endings, no spaces.
     */
    fun canonicalBytes(): ByteArray {
        val sb = StringBuilder()
        sb.append("LISTDELTA:1\nASOF:").append(asOfMs).append('\n')
        additions.map { it.trim().trimEnd('.').lowercase() }.sorted().forEach { sb.append("A:").append(it).append('\n') }
        removals.map { it.trim().trimEnd('.').lowercase() }.sorted().forEach { sb.append("R:").append(it).append('\n') }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun toSignedText(signatureBase64: String): String =
        String(canonicalBytes(), Charsets.UTF_8) + "SIG:" + signatureBase64 + "\n"

    companion object {
        /**
         * Parses the signed text format. Returns null on any structural problem — a
         * malformed delta must never reach the applier (parse failure = nothing applied).
         */
        fun parseSigned(text: String): Pair<ListDelta, String>? {
            val lines = text.split('\n').filter { it.isNotBlank() }
            if (lines.isEmpty() || lines[0] != "LISTDELTA:1") return null
            var asOfMs = -1L
            val additions = sortedSetOf<String>()
            val removals = sortedSetOf<String>()
            var sig: String? = null
            for (line in lines.drop(1)) {
                when {
                    line.startsWith("ASOF:") -> {
                        asOfMs = line.removePrefix("ASOF:").toLongOrNull() ?: return null
                        if (asOfMs < 0) return null
                    }
                    line.startsWith("A:") -> {
                        val d = line.removePrefix("A:").trim().trimEnd('.').lowercase()
                        if (d.isBlank()) return null
                        additions.add(d)
                    }
                    line.startsWith("R:") -> {
                        val d = line.removePrefix("R:").trim().trimEnd('.').lowercase()
                        if (d.isBlank()) return null
                        removals.add(d)
                    }
                    line.startsWith("SIG:") -> sig = line.removePrefix("SIG:")
                    else -> return null
                }
            }
            val signature = sig ?: return null
            if (asOfMs < 0) return null
            // Contradictory entry (same domain both added and removed) is malformed.
            if (additions.intersect(removals).isNotEmpty()) return null
            return ListDelta(asOfMs, additions, removals) to signature
        }
    }
}

/** Signature verification for deltas (detached ECDSA P-256 over the canonical bytes). */
object DeltaVerifier {
    fun verify(delta: ListDelta, signatureBase64: String, publicKey: PublicKey): Boolean {
        val sigBytes = try {
            Base64.getDecoder().decode(signatureBase64)
        } catch (e: IllegalArgumentException) {
            return false
        }
        return try {
            val sig = Signature.getInstance("SHA256withECDSA")
            sig.initVerify(publicKey)
            sig.update(delta.canonicalBytes())
            sig.verify(sigBytes)
        } catch (e: GeneralSecurityException) {
            false
        }
    }

    /** Parses a bundled X.509/SPKI EC public key (PEM body, base64). */
    fun publicKeyFromBase64(spkiBase64: String): PublicKey? = try {
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(spkiBase64)))
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}

data class DeltaApplyResult(
    val applied: Boolean,
    val reason: String,
    val resulting: Set<String>
)

/**
 * Atomic applier over a domain set (the bundled snapshot at boot). Keeps exactly one
 * level of undo — enough for "apply then revert on trouble", which is the operational
 * model (deltas are small and sequential).
 */
class DeltaApplier(initial: Set<String>, private val maxAgeMs: Long = 45L * 24 * 60 * 60 * 1000) {
    private var current: Set<String> = initial.map { normalize(it) }.toSet()
    private var previous: Set<String>? = null

    fun snapshot(): Set<String> = current

    fun apply(
        delta: ListDelta,
        signatureBase64: String,
        publicKey: PublicKey,
        nowMs: Long
    ): DeltaApplyResult {
        if (!DeltaVerifier.verify(delta, signatureBase64, publicKey)) {
            return DeltaApplyResult(false, "signature verification failed", current)
        }
        if (delta.asOfMs > nowMs + DAY_MS) {
            return DeltaApplyResult(false, "delta is dated in the future", current)
        }
        if (nowMs - delta.asOfMs > maxAgeMs) {
            return DeltaApplyResult(false, "delta expired (older than ${maxAgeMs / DAY_MS} days)", current)
        }
        previous = current
        val next = (current - delta.removals.map { normalize(it) }.toSet()) +
            delta.additions.map { normalize(it) }.toSet()
        current = next
        return DeltaApplyResult(true, "applied ${delta.additions.size} additions, ${delta.removals.size} removals", current)
    }

    fun revertLast(): Boolean {
        val prev = previous ?: return false
        current = prev
        previous = null
        return true
    }

    private fun normalize(d: String) = d.trim().trimEnd('.').lowercase()

    companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
