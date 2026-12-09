package com.adshield.pro.core.evidence

import com.adshield.pro.core.util.ByteFormat
import com.adshield.pro.core.util.CanonicalJson

/**
 * TAMPER-EVIDENT EVIDENCE RECEIPTS.
 *
 * Almost every security product tells you what it found and asks you to trust it. This module makes
 * each finding independently checkable *offline, by someone who does not trust the app*:
 *
 *  - Every receipt is a hash-chained record: `linkHash = SHA-256(previousHash || payload)`.
 *  - Removing, reordering or editing any receipt breaks the chain at a point you can name.
 *  - An optional keyed tag (HMAC-SHA256) lets a device prove the chain came from *that* install
 *    without revealing the key.
 *
 * Honest boundaries, stated in code because they are easy to overclaim:
 *  - This is **integrity**, not authenticity of the underlying observation. A receipt proves "the
 *    app recorded this and has not altered it since"; it does not prove the domain was malicious.
 *  - The HMAC key establishes origin only against someone who does not hold the key. If the device
 *    is rooted and the key is extracted, receipts from that device can be forged. There is no
 *    hardware attestation here, so this is never described as "non-repudiable".
 *  - Verification requires only SHA-256/HMAC, so a third party can check a receipt with a shell
 *    command, not a copy of this app.
 *  - Verifying WITH a key requires every link to carry a tag for that key. A missing tag is a
 *    failure, not a skip: otherwise deleting one field from each link would turn a keyed chain into
 *    an unkeyed one that still verified, and the origin claim would be trivially forgeable.
 */
object EvidenceReceipts {

    data class Receipt(
        /** Monotonic sequence within the chain; a gap means something was removed. */
        val sequence: Int,
        /** Canonical JSON payload of the finding. */
        val payload: String,
        /** Hash of the previous link; the genesis link uses 64 zeroes. */
        val previousHash: String,
        /** Hash of this link. */
        val linkHash: String,
        /** Optional keyed tag binding the link to a device key. */
        val keyedTag: String? = null
    ) {
        fun canonical(): String = CanonicalJson.obj(
            "schema" to CanonicalJson.quote("omnishield.receipt.v1"),
            "seq" to CanonicalJson.num(sequence),
            "prev" to CanonicalJson.quote(previousHash),
            "payload" to CanonicalJson.quote(payload),
            "tag" to CanonicalJson.quote(keyedTag ?: "")
        )

        fun toJson(): String = CanonicalJson.obj(
            "schema" to CanonicalJson.quote("omnishield.receipt.v1"),
            "seq" to CanonicalJson.num(sequence),
            "prev" to CanonicalJson.quote(previousHash),
            "link" to CanonicalJson.quote(linkHash),
            "tag" to CanonicalJson.quote(keyedTag ?: ""),
            "payload" to CanonicalJson.quote(payload)
        )
    }

    data class Verification(
        val valid: Boolean,
        val checkedLinks: Int,
        val firstBrokenSequence: Int?,
        val reason: String
    )

    const val GENESIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000"

    const val MAX_CHAIN_LENGTH = 5_000

    /**
     * Appends a finding to the chain.
     *
     * @param key optional device key for the keyed tag. Supply a real one from Android Keystore in
     *        production; tests use a fixed key so the chain is reproducible.
     */
    fun append(chain: List<Receipt>, finding: Finding, key: ByteArray? = null): Receipt {
        require(chain.size < MAX_CHAIN_LENGTH) {
            "receipt chain is bounded at $MAX_CHAIN_LENGTH links; rotate the chain"
        }
        val previous = chain.lastOrNull()?.linkHash ?: GENESIS_HASH
        val sequence = (chain.lastOrNull()?.sequence ?: -1) + 1
        val payload = CanonicalJson.obj(
            "engine" to CanonicalJson.quote(finding.engineId),
            "subject" to CanonicalJson.quote(finding.subject),
            "severity" to CanonicalJson.quote(finding.severity.name),
            "confidence" to CanonicalJson.num(finding.confidence),
            "action" to CanonicalJson.quote(finding.recommendedAction.name),
            "claim" to CanonicalJson.quote(finding.claimType.name),
            "observedAtMs" to CanonicalJson.num(finding.detectedAtMs),
            "evidence" to CanonicalJson.num(finding.evidence.size)
        )
        val linkHash = hash(previous + "|" + payload)
        val tag = key?.let { hmacTag(it, linkHash) }
        return Receipt(sequence, payload, previous, linkHash, tag)
    }

    /**
     * Recomputes the whole chain. Returns the exact link where integrity first fails so the caller
     * can name it instead of showing a vague "corrupted" state.
     */
    fun verify(chain: List<Receipt>, key: ByteArray? = null): Verification {
        var expectedPrevious = GENESIS_HASH
        for ((index, receipt) in chain.withIndex()) {
            if (receipt.sequence != index) {
                return Verification(false, index, receipt.sequence, "sequence gap or reorder at link $index")
            }
            if (receipt.previousHash != expectedPrevious) {
                return Verification(false, index, receipt.sequence, "broken back-link at link $index")
            }
            val recomputed = hash(receipt.previousHash + "|" + receipt.payload)
            if (recomputed != receipt.linkHash) {
                return Verification(false, index, receipt.sequence, "payload was modified at link $index")
            }
            if (key != null) {
                val tag = receipt.keyedTag
                    ?: return Verification(
                        false,
                        index,
                        receipt.sequence,
                        "keyed tag missing at link $index: the chain cannot be attributed to this device key"
                    )
                if (hmacTag(key, receipt.linkHash) != tag) {
                    return Verification(false, index, receipt.sequence, "keyed tag mismatch at link $index")
                }
            }
            expectedPrevious = receipt.linkHash
        }
        return Verification(true, chain.size, null, "chain intact")
    }

    /**
     * Detects truncation that a chain alone cannot see: if someone rewrites history by dropping the
     * tail, every remaining link still verifies. A published checkpoint hash is the only way to
     * detect that, so callers are told this explicitly.
     */
    fun verifyAgainstCheckpoint(chain: List<Receipt>, checkpointHash: String): Verification {
        val base = verify(chain)
        if (!base.valid) return base
        val head = chain.lastOrNull()?.linkHash ?: GENESIS_HASH
        return if (head == checkpointHash) {
            Verification(true, chain.size, null, "chain matches published checkpoint")
        } else {
            Verification(false, chain.size, chain.lastOrNull()?.sequence, "chain head does not match checkpoint (tail may have been dropped)")
        }
    }

    /** JSON export that a third party can verify with any SHA-256 implementation. */
    fun export(chain: List<Receipt>): String = CanonicalJson.obj(
        "schema" to CanonicalJson.quote("omnishield.receipt-chain.v1"),
        "length" to CanonicalJson.num(chain.size),
        "algorithm" to CanonicalJson.quote("sha256"),
        "keyed" to CanonicalJson.bool(chain.any { it.keyedTag != null }),
        "links" to CanonicalJson.arr(chain.map { it.canonical() })
    )

    private fun hash(text: String): String = ByteFormat.sha256Hex(text)

    private fun hmacTag(key: ByteArray, message: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
        return ByteFormat.toHex(mac.doFinal(message.toByteArray(Charsets.UTF_8)))
    }
}
