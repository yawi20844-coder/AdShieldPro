package com.adshield.pro.core.intel

import com.adshield.pro.engine.dns.DnsPacketCodec

/**
 * Extracts the CNAME chain from a real upstream DNS answer, so [CnameAnalyzer] can run on traffic
 * that actually happened instead of on hand-built observations.
 *
 * Why this matters for a DNS-only blocker: the entire premise of the app is that on-device DNS is
 * all it sees. A tracker that hides behind a first-party-looking name (`metrics.shop.example` →
 * `shop-example.tracker-vendor.com`) is invisible to a hostname blocklist — the name the app
 * queries is innocent. The CNAME target is the only place the vendor appears, and it is in the
 * answer we already have in hand. Before this, the analyzer had no production caller: it could
 * describe cloaking perfectly and never see it.
 *
 * Deliberately Android-free and allocation-conscious: this runs on the per-answer path.
 */
object CnameChainExtractor {

    /** A chain longer than this is treated as hostile/abusive rather than followed. */
    const val MAX_CHAIN_LENGTH = 12

    data class Extracted(
        /** Aliases in wire order, starting with the immediate CNAME target. */
        val chain: List<String>,
        /** True when the answer also contained the final A/AAAA record. */
        val hasTerminalAddress: Boolean
    )

    private const val TYPE_CNAME = 5
    private const val TYPE_A = 1
    private const val TYPE_AAAA = 28

    /**
     * Walks the answer section and returns the CNAME chain reachable from [queriedHost].
     *
     * Returns null when the answer contains no CNAME at all — the common case, and the caller must
     * not treat that as "clean", only as "nothing to analyse".
     *
     * Compression, cross-record pointers and loops are handled by [DnsPacketCodec.readNameAt]; a
     * malformed answer yields null rather than a partial chain.
     */
    fun extract(response: ByteArray, queriedHost: String): Extracted? {
        if (response.size < 12) return null
        val anCount = u16(response, 6)
        if (anCount <= 0) return null
        val qdCount = u16(response, 4)

        // Map owner-name (lowercase) -> CNAME target, plus which targets terminate in an address.
        val ownerToTarget = LinkedHashMap<String, String>()
        val terminalOwners = HashSet<String>()

        var cursor = 12
        repeat(qdCount) {
            val q = DnsPacketCodec.readNameAt(response, cursor) ?: return null
            cursor = q.nextOffset + 4
            if (cursor > response.size) return null
        }

        repeat(anCount) {
            val owner = DnsPacketCodec.readNameAt(response, cursor) ?: return null
            var pos = owner.nextOffset
            if (pos + 10 > response.size) return null
            val type = u16(response, pos)
            val rdLen = u16(response, pos + 8)
            val rdataStart = pos + 10
            if (rdataStart + rdLen > response.size) return null

            when (type) {
                TYPE_CNAME -> {
                    val target = DnsPacketCodec.readNameAt(response, rdataStart) ?: return null
                    ownerToTarget[owner.name.lowercase()] = target.name.lowercase()
                }
                TYPE_A, TYPE_AAAA -> terminalOwners += owner.name.lowercase()
            }
            cursor = rdataStart + rdLen
        }

        if (ownerToTarget.isEmpty()) return null

        // Follow the chain from the queried name. A name whose owner is not in the map simply has no
        // alias, which is not a failure.
        val chain = ArrayList<String>(4)
        var current = queriedHost.trimEnd('.').lowercase()
        val seen = HashSet<String>()
        while (true) {
            val next = ownerToTarget[current] ?: break
            if (!seen.add(next)) return null                 // loop: refuse to report a bogus chain
            chain += next
            if (chain.size > MAX_CHAIN_LENGTH) return null   // abusive chain: refuse
            current = next
        }
        if (chain.isEmpty()) return null

        return Extracted(chain = chain, hasTerminalAddress = terminalOwners.contains(current))
    }

    /** Builds the observation [CnameAnalyzer] expects. */
    fun toObservation(
        response: ByteArray,
        queriedHost: String,
        observedAtMs: Long
    ): CnameAnalyzer.ChainObservation? {
        val extracted = extract(response, queriedHost) ?: return null
        return CnameAnalyzer.ChainObservation(
            queriedHost = queriedHost,
            observedAtMs = observedAtMs,
            chain = extracted.chain
        )
    }

    /** Name that a blocklist should match on when a chain leaves the site (null when it does not). */
    fun trackableVendorHost(extracted: Extracted): String? =
        extracted.chain.lastOrNull()

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
}
