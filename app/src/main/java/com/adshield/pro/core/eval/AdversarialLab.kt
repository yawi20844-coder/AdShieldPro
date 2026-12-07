package com.adshield.pro.core.eval

import com.adshield.pro.core.dns.DnsResponseValidator

/**
 * Adversarial robustness lab.
 *
 * All generators here synthesise *harmless* bytes — no live attack is performed, no
 * network traffic is sent, and no payload is executable. The goal is to prove the parsers
 * and validators behave safely under hostile *structure*: truncation, pointer abuse,
 * length lies, randomness, and boundary values. Each case carries an explicit invariant.
 */
object AdversarialLab {

    data class Case(
        val name: String,
        val family: String,
        val payload: ByteArray,
        /** Human-readable property the implementation must satisfy. */
        val invariant: String
    )

    fun cases(): List<Case> = listOf(
        Case(
            "empty-packet", "dns-validator",
            ByteArray(0),
            "Must reject without throwing"
        ),
        Case(
            "11-byte-header", "dns-validator",
            ByteArray(11) { 0x41 },
            "Must reject (shorter than header) without throwing"
        ),
        Case(
            "pointer-loop-self", "dns-validator",
            dnsHeader(txId = 0x1234, qd = 1) + byteArrayOf(0xC0.toByte(), 0x0C) + qtypeClass(1, 1),
            "Compression pointer to itself must be rejected, never followed"
        ),
        Case(
            "pointer-forward", "dns-validator",
            dnsHeader(txId = 0x1234, qd = 1) + byteArrayOf(0xC0.toByte(), 0x20) + qtypeClass(1, 1),
            "Forward compression pointer must be rejected"
        ),
        Case(
            "label-length-lie", "dns-validator",
            dnsHeader(txId = 0x1234, qd = 1) + byteArrayOf(63) + ByteArray(4) + byteArrayOf(0) + qtypeClass(1, 1),
            "Label that overruns buffer must be rejected"
        ),
        Case(
            "answer-count-lie", "dns-validator",
            dnsHeader(txId = 0x1234, qd = 1, an = 0x7FFF) + qtypeClass(1, 1),
            "Absurd ANCOUNT must be rejected as malformed"
        ),
        Case(
            "question-mismatch", "dns-validator",
            buildResponse(txId = 0x1234, questionName = "evil.example", questionType = 1, answers = listOf(Triple("evil.example", 1, byteArrayOf(1, 2, 3, 4)))),
            "Answer echoing a different question must be rejected when it does not match"
        ),
        Case(
            "long-cname-chain", "dns-validator",
            buildResponse(
                txId = 0x1234, questionName = "a.tunnel.test", questionType = 1,
                answers = (1..12).map { Triple("a.tunnel.test", 5, encodeName("h$it.tunnel.test")) }
            ),
            "CNAME chain > 8 hops must be rejected"
        ),
        Case(
            "udp-oversize-header", "dns-validator",
            ByteArray(65535) { 0 },
            "Oversized zeroed packet must be rejected gracefully"
        ),
        Case(
            "random-512", "fuzz",
            randomBytes(512, seed = 7),
            "Random bytes must never throw out of the parser"
        ),
        Case(
            "random-4096", "fuzz",
            randomBytes(4096, seed = 11),
            "Random bytes must never throw out of the parser"
        ),
        Case(
            "all-0xFF", "fuzz",
            ByteArray(300) { 0xFF.toByte() },
            "All-ones packet must be rejected, not loop"
        )
    )

    /**
     * Runs the validator over every DNS-shaped case and returns the cases that violated
     * their invariant (empty list = pass). Any exception is a violation.
     */
    fun runDnsValidatorSuite(): List<String> {
        val violations = ArrayList<String>()
        for (c in cases()) {
            try {
                val r = DnsResponseValidator.validate(c.payload, 0x1234, "example.com", 1, allowNegative = true)
                val ok = when (c.name) {
                    "pointer-loop-self", "pointer-forward", "label-length-lie", "answer-count-lie" ->
                        !r.accepted
                    "question-mismatch" -> !r.accepted
                    "long-cname-chain" -> !r.accepted
                    "empty-packet", "11-byte-header", "udp-oversize-header", "all-0xFF" -> !r.accepted
                    "random-512", "random-4096" -> true // any verdict is acceptable, throwing is not
                    else -> true
                }
                if (!ok) violations.add("${c.name}: expected rejection but got ${r.verdict} (${r.details})")
            } catch (t: Throwable) {
                violations.add("${c.name}: threw ${t.javaClass.simpleName} — invariant '${c.invariant}' broken")
            }
        }
        return violations
    }

    /**
     * Property test for the URL inspector: for ANY string, parse+evidence must not throw
     * and must terminate. Uses random byte→char soup including control characters.
     */
    fun runUrlInspectorFuzz(iterations: Int = 400, seed: Long = 42): List<String> {
        val violations = ArrayList<String>()
        val rnd = java.util.Random(seed)
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789.-_:/?#@[]%&=+~!$'()*,; \u0000\u0007éñ中文а" +
            "\uD83D\uDE00"
        repeat(iterations) {
            val len = rnd.nextInt(180)
            val sb = StringBuilder(len)
            repeat(len) { sb.append(alphabet[rnd.nextInt(alphabet.length)]) }
            val input = sb.toString()
            try {
                val parsed = com.adshield.pro.core.intel.UrlInspector.parse(input)
                com.adshield.pro.core.intel.UrlInspector.structuralEvidence(parsed, 1L)
            } catch (t: Throwable) {
                violations.add("input[$len]=${input.take(60)} threw ${t.javaClass.simpleName}: ${t.message}")
            }
        }
        return violations
    }

    /** Property test for domain utilities with adversarial hostnames. */
    fun runDomainUtilsFuzz(iterations: Int = 300, seed: Long = 43): List<String> {
        val violations = ArrayList<String>()
        val rnd = java.util.Random(seed)
        val labels = listOf("a", "co", "uk", "xn--", "..", "-", "", "com", "paypal", "0", "255", "::1")
        repeat(iterations) {
            val parts = (0..rnd.nextInt(6)).map { labels[rnd.nextInt(labels.size)] }
            val host = parts.joinToString(if (rnd.nextBoolean()) "." else "")
            try {
                com.adshield.pro.core.intel.DomainUtils.registrableDomain(host)
                com.adshield.pro.core.intel.DomainUtils.subdomainLabels(host)
                com.adshield.pro.core.intel.DomainUtils.suffixes(host)
                com.adshield.pro.core.intel.TyposquatEngine.analyze(host)
            } catch (t: Throwable) {
                violations.add("host='${host.take(60)}' threw ${t.javaClass.simpleName}")
            }
        }
        return violations
    }

    /** Deterministic extreme-value property test for entropy and edit distance. */
    fun runMetricBoundaryTests(): List<String> {
        val violations = ArrayList<String>()
        val entropyCases = listOf("" to 0.0, "a" to 0.0, "aaaa" to 0.0)
        for ((s, expected) in entropyCases) {
            val e = com.adshield.pro.core.intel.DnsAnomalyDetector.shannonEntropy(s)
            if (kotlin.math.abs(e - expected) > 1e-9) violations.add("entropy('$s')=$e expected $expected")
        }
        val random = "a8f3k2m9q1z7x4c6".let { com.adshield.pro.core.intel.DnsAnomalyDetector.shannonEntropy(it) }
        if (random <= 3.0) violations.add("entropy of random-looking string too low: $random")
        if (com.adshield.pro.core.intel.TyposquatEngine.editDistanceAtMost("paypal", "paypal", 1) != 0) {
            violations.add("editDistance identical strings must be 0")
        }
        if (com.adshield.pro.core.intel.TyposquatEngine.editDistanceAtMost("paypal", "paypa1", 1) != 1) {
            violations.add("editDistance one substitution must be 1")
        }
        if (com.adshield.pro.core.intel.TyposquatEngine.editDistanceAtMost("paypal", "zzzzzz", 1) <= 1) {
            violations.add("editDistance far-apart strings must exceed cap")
        }
        return violations
    }

    // ---- byte builders -------------------------------------------------------

    private fun dnsHeader(txId: Int, qd: Int = 0, an: Int = 0, flags: Int = 0x8000): ByteArray = byteArrayOf(
        ((txId shr 8) and 0xFF).toByte(), (txId and 0xFF).toByte(),
        ((flags shr 8) and 0xFF).toByte(), (flags and 0xFF).toByte(),
        ((qd shr 8) and 0xFF).toByte(), (qd and 0xFF).toByte(),
        ((an shr 8) and 0xFF).toByte(), (an and 0xFF).toByte(),
        0, 0, 0, 0
    )

    private fun qtypeClass(type: Int, cls: Int): ByteArray = byteArrayOf(
        ((type shr 8) and 0xFF).toByte(), (type and 0xFF).toByte(),
        ((cls shr 8) and 0xFF).toByte(), (cls and 0xFF).toByte()
    )

    private fun encodeName(name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (label in name.trim('.').split('.')) {
            if (label.isEmpty()) continue
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        return out.toByteArray()
    }

    fun buildResponse(
        txId: Int,
        questionName: String,
        questionType: Int,
        answers: List<Triple<String, Int, ByteArray>>
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(dnsHeader(txId, qd = 1, an = answers.size))
        out.write(encodeName(questionName))
        out.write(qtypeClass(questionType, 1))
        for ((owner, type, rdata) in answers) {
            out.write(encodeName(owner))
            out.write(qtypeClass(type, 1))
            out.write(byteArrayOf(0, 0, 0, 60)) // TTL 60
            out.write(byteArrayOf(((rdata.size shr 8) and 0xFF).toByte(), (rdata.size and 0xFF).toByte()))
            out.write(rdata)
        }
        return out.toByteArray()
    }

    private fun randomBytes(size: Int, seed: Long): ByteArray {
        val b = ByteArray(size)
        java.util.Random(seed).nextBytes(b)
        return b
    }
}
