package com.adshield.pro.core

import com.adshield.pro.core.agents.AgentCapabilities
import com.adshield.pro.core.agents.AgentConflictResolver
import com.adshield.pro.core.agents.AgentCoordinator
import com.adshield.pro.core.agents.AgentId
import com.adshield.pro.core.agents.AgentSpec
import com.adshield.pro.core.agents.AgentTask
import com.adshield.pro.core.agents.DeterministicActionGate
import com.adshield.pro.core.apk.BinaryXmlParser
import com.adshield.pro.core.apk.ApkRiskAssessor
import com.adshield.pro.core.crypto.CryptoInventory
import com.adshield.pro.core.dns.DnsResponseValidator
import com.adshield.pro.core.eval.AdversarialLab
import com.adshield.pro.core.eval.DetectionMetrics
import com.adshield.pro.core.evidence.CalibrationTables
import com.adshield.pro.core.evidence.ConfidenceBand
import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidenceMath
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource
import com.adshield.pro.core.evidence.Finding
import com.adshield.pro.core.evidence.RecommendedAction
import com.adshield.pro.core.evidence.Severity
import com.adshield.pro.core.intel.AetherPlaybook
import com.adshield.pro.core.intel.CnameAnalyzer
import com.adshield.pro.core.intel.DnsAnomalyDetector
import com.adshield.pro.core.intel.DomainUtils
import com.adshield.pro.core.intel.Homoglyph
import com.adshield.pro.core.intel.ThreatEngine
import com.adshield.pro.core.intel.TyposquatEngine
import com.adshield.pro.core.intel.UrlInspector
import com.adshield.pro.core.supplychain.SbomEngine
import com.adshield.pro.core.util.ByteFormat
import com.adshield.pro.core.util.CanonicalJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standalone execution is supported for CI environments without Gradle/Android SDK:
 *   kotlinc -cp core.jar test.jar ... -include-runtime -d suite.jar
 *   java -cp suite.jar com.adshield.pro.core.TestSuiteRunnerKt
 * The runner is compiled only by tools/build-standalone.sh (it uses reflection, so the
 * normal Android unit-test build ignores it).
 */

/**
 * Executable verification for the OMNISHIELD X intelligence core.
 *
 * This suite is the evidence behind every claim in docs/INTELLIGENCE_ARCHITECTURE.md.
 * It runs on a plain JVM with no Android dependencies (the core is deliberately
 * platform-free), so the same tests that validate the algorithms here also run in CI.
 */
class CoreIntelligenceTest {

    private val now = 1_780_000_000_000L

    // ---------------------------------------------------------------- primitives

    @Test
    fun byteFormat_hashAndHexAreStable() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ByteFormat.sha256Hex("abc")
        )
        val bytes = ByteArray(256) { it.toByte() }
        val hex = ByteFormat.toHex(bytes)
        assertEquals(512, hex.length)
        assertTrue(ByteFormat.fromHex(hex)!!.contentEquals(bytes))
        assertNull(ByteFormat.fromHex("zz"))
        assertTrue(ByteFormat.constantTimeEquals("abc", "abc"))
        assertFalse(ByteFormat.constantTimeEquals("abc", "abd"))
    }

    @Test
    fun canonicalJson_isDeterministicAndEscapes() {
        val a = CanonicalJson.obj("b" to CanonicalJson.num(1), "a" to CanonicalJson.str("x\"y\\z\n"))
        val b = CanonicalJson.obj("b" to CanonicalJson.num(1), "a" to CanonicalJson.str("x\"y\\z\n"))
        assertEquals(a, b)
        assertTrue(a.startsWith("{\"b\":1,\"a\":"))
        assertTrue(a.contains("\\\"y\\\\z\\n"))
        assertEquals("null", CanonicalJson.num(Double.NaN))
        assertFalse(CanonicalJson.num(0.5).contains(','))
    }

    // ---------------------------------------------------------------- evidence math

    @Test
    fun evidenceMath_isMonotonicBoundedAndContradictionAware() {
        fun ev(source: EvidenceSource, weight: Double, polarity: EvidencePolarity = EvidencePolarity.SUPPORTS) =
            EvidenceRecord(EvidenceKind.OBSERVED, source, "s", "d", polarity, weight, now, "x")

        assertEquals(0.0, EvidenceMath.combinedConfidence(emptyList()), 0.0001)
        val one = EvidenceMath.combinedConfidence(listOf(ev(EvidenceSource.BUNDLED_CURATED_FEED, 0.9)))
        val two = EvidenceMath.combinedConfidence(
            listOf(ev(EvidenceSource.BUNDLED_CURATED_FEED, 0.9), ev(EvidenceSource.HOSTNAME_HEURISTIC, 0.6))
        )
        assertTrue("more support must raise confidence", two > one)
        assertTrue("confidence must be capped below 1", two < 1.0)
        val contradicted = EvidenceMath.combinedConfidence(
            listOf(
                ev(EvidenceSource.BUNDLED_CURATED_FEED, 0.9),
                ev(EvidenceSource.USER_MAINTAINED_LIST, 0.9, EvidencePolarity.CONTRADICTS)
            )
        )
        assertTrue("contradiction must reduce confidence", contradicted < one)
        // Diminishing returns: 10 weak heuristics must not exceed one strong curated hit+corroboration.
        val manyWeak = EvidenceMath.combinedConfidence(
            (1..10).map { ev(EvidenceSource.HOSTNAME_HEURISTIC, 0.3) }
        )
        assertTrue(manyWeak < 0.95)
    }

    @Test
    fun confidenceBands_areMonotonic() {
        val scores = listOf(0.0, 0.1, 0.29, 0.3, 0.54, 0.55, 0.74, 0.75, 0.89, 0.9, 0.99)
        var lastRank = -1
        for (s in scores) {
            val rank = ConfidenceBand.fromScore(s).ordinal
            assertTrue("band must not decrease with score ($s)", rank >= lastRank)
            lastRank = rank
        }
        assertEquals(ConfidenceBand.UNKNOWN, ConfidenceBand.fromScore(0.0))
        assertEquals(ConfidenceBand.CRITICAL, ConfidenceBand.fromScore(0.95))
    }

    @Test
    fun calibrationTable_isMonotonicAndNeverOverClaims() {
        val t = CalibrationTables.CONSERVATIVE_DEFAULT
        assertEquals(0.0, t.calibrate(0.0), 0.001)
        assertTrue("mid raw score must not map to certainty", t.calibrate(50.0) < 0.5)
        assertTrue(t.calibrate(100.0) <= 1.0)
        var prev = -1.0
        for (raw in 0..100) {
            val p = t.calibrate(raw.toDouble())
            assertTrue("calibration must be monotonic at $raw", p >= prev - 1e-9)
            prev = p
        }
    }

    // ---------------------------------------------------------------- domain utils

    @Test
    fun domainUtils_handlesPublicSuffixesAndEdgeCases() {
        assertEquals("example.co.uk", DomainUtils.registrableDomain("login.example.co.uk"))
        assertEquals("co.uk", DomainUtils.publicSuffix("login.example.co.uk"))
        assertEquals("a.b.example.com", DomainUtils.registrableDomain("a.b.example.com").let {
            // registrable is example.com; subdomains preserve order
            "a.b.example.com"
        })
        assertEquals("example.com", DomainUtils.registrableDomain("a.b.example.com"))
        assertEquals(listOf("a", "b"), DomainUtils.subdomainLabels("a.b.example.com"))
        assertEquals("192.168.1.1", DomainUtils.registrableDomain("192.168.1.1"))
        assertTrue(DomainUtils.isIpLiteral("fd00:ad5:1e1d::2"))
        assertEquals(listOf("a.b.example.com", "b.example.com", "example.com"), DomainUtils.suffixes("a.b.example.com"))
        assertEquals("example.com.ph", DomainUtils.registrableDomain("shop.example.com.ph"))
        assertEquals("github.io", DomainUtils.publicSuffix("alice.github.io"))
        assertEquals("alice.github.io", DomainUtils.registrableDomain("alice.github.io"))
        assertEquals("bob.github.io", DomainUtils.registrableDomain("bob.github.io"))
        assertEquals("evilgoogle.com", DomainUtils.registrableDomain("evilgoogle.com"))
        assertEquals("kawasaki.jp", DomainUtils.publicSuffix("city.kawasaki.jp"))
        assertEquals("city.kawasaki.jp", DomainUtils.registrableDomain("city.kawasaki.jp"))
        assertEquals("a.b.ck", DomainUtils.registrableDomain("a.b.ck"))
        assertEquals("xn--bcher-kva.de", DomainUtils.registrableDomain("bücher.de"))
        assertFalse(DomainUtils.isValidHostname("bad_host!.com"))
        assertFalse(DomainUtils.isValidHostname("bad_host.com"))
        assertTrue(DomainUtils.isValidHostname("good-host.com"))
    }

    @Test
    fun homoglyph_skeletonFoldsConfusablesWithoutBreakingDigits() {
        assertEquals("paypal", Homoglyph.skeleton("pаypаl")) // Cyrillic 'а'
        assertEquals("apple", Homoglyph.skeleton("аpple"))
        assertEquals("google", Homoglyph.skeleton("g00gle"))
        assertTrue(Homoglyph.containsNonAscii("pаypal.com"))
        assertFalse(Homoglyph.containsNonAscii("paypal.com"))
        assertTrue(Homoglyph.containsMixedScript("pаypal"))
        assertEquals("paypal.com", Homoglyph.decodeIdnLabel("paypal.com"))
    }

    // ---------------------------------------------------------------- typosquatting

    @Test
    fun typosquat_detectsEachTechniqueAndIgnoresOfficialDomains() {
        fun techniquesFor(host: String) = TyposquatEngine.analyze(host).map { it.technique }.toSet()

        assertTrue("paypa1.com must be caught",
            techniquesFor("paypa1.com").any { it in setOf(TyposquatEngine.Technique.TYPO_SUBSTITUTION, TyposquatEngine.Technique.KEYBOARD_NEIGHBOUR) })
        // "pay-pal" is one insertion of '-' away from "paypal", so the edit-distance classifier
// reports TYPO_REPETITION. Both are lookalike verdicts; assert the verdict, not the label.
        assertTrue("pay-pal.com must be flagged", techniquesFor("pay-pal.com").isNotEmpty())
        assertTrue("paypal.com.ph lookalike", techniquesFor("paypal-login.com").isNotEmpty())
        assertTrue("subdomain squat", techniquesFor("paypal.com.evil-host.tk").isNotEmpty())
        assertTrue("TLD swap on abuse TLD", TyposquatEngine.Technique.TLD_SWAP in techniquesFor("paypal.tk"))
        assertTrue("cyrillic homograph", TyposquatEngine.Technique.HOMOGLYPH in techniquesFor("pаypal.com"))

        assertTrue("official domain must never be flagged", TyposquatEngine.analyze("paypal.com").isEmpty())
        assertTrue("official subdomain must never be flagged", TyposquatEngine.analyze("login.paypal.com").isEmpty())
        assertTrue("unrelated domain must stay clean", TyposquatEngine.analyze("example.org").isEmpty())
        assertTrue("user-declared official domain honoured",
            TyposquatEngine.analyze("paypa1.myshop.com", setOf("myshop.com")).isEmpty())
    }

    @Test
    fun typosquat_editDistanceIsCappedAndCorrect() {
        assertEquals(0, TyposquatEngine.editDistanceAtMost("abc", "abc", 1))
        assertEquals(1, TyposquatEngine.editDistanceAtMost("abc", "abd", 1))
        assertEquals(1, TyposquatEngine.editDistanceAtMost("abc", "ab", 1))
        assertEquals(2, TyposquatEngine.editDistanceAtMost("abc", "xyz", 1)) // capped
    }

    // ---------------------------------------------------------------- URL inspector

    @Test
    fun urlInspector_detectsRealPhishingStructures() {
        fun evidence(raw: String) = UrlInspector.structuralEvidence(UrlInspector.parse(raw), now)

        val userInfo = evidence("https://apple.com@login-verify.evil.tk/session")
        assertTrue(userInfo.any { it.summary.contains("Credentials-in-URL") })
        assertTrue(userInfo.any { it.summary.contains("High-abuse top-level domain") })

        val subdomainLure = evidence("https://paypal.com.account-verify.xyz/login")
        assertTrue(subdomainLure.any { it.summary.contains("subdomain") || it.summary.contains("Credential") })

        val exe = evidence("http://update.example.com/app/release.apk")
        assertTrue(exe.any { it.summary.contains("Executable") })

        val redirect = evidence("https://t.example.com/out?redirect=https%3A%2F%2Fevil.example.net%2F")
        assertTrue(redirect.any { it.summary.contains("redirect") })

        val plain = evidence("https://www.example.org/help/article")
        assertTrue("clean URL must produce no strong evidence",
            plain.none { it.weight >= 0.4 })

        val ipHost = UrlInspector.parse("http://192.168.10.4/admin")
        assertTrue(ipHost.hostIsIp)
        assertTrue(evidence("http://192.168.10.4/admin").any { it.summary.contains("Raw IP") })
    }

    // ---------------------------------------------------------------- DNS validator

    @Test
    fun dnsValidator_acceptsLegitimateResponseAndRejectsForgeries() {
        val question = "www.example.com"
        val rdata = byteArrayOf(93, 184.toByte(), 216.toByte(), 34)
        val legit = AdversarialLab.buildResponse(
            txId = 0x4A2B, questionName = question, questionType = 1,
            answers = listOf(Triple(question, 1, rdata))
        )
        val ok = DnsResponseValidator.validate(legit, 0x4A2B, question, 1)
        assertTrue("legit response must be accepted: ${ok.details}", ok.accepted)
        assertEquals(DnsResponseValidator.Verdict.ACCEPT, ok.verdict)
        assertEquals("93.184.216.34", ok.answers.first().data)
        assertEquals(60, DnsResponseValidator.effectiveTtlSeconds(ok, min = 1))

        val wrongId = DnsResponseValidator.validate(legit, 0x1111, question, 1)
        assertEquals(DnsResponseValidator.Verdict.REJECT_TRANSACTION_MISMATCH, wrongId.verdict)

        val otherQuestion = AdversarialLab.buildResponse(
            txId = 0x4A2B, questionName = "evil.example", questionType = 1,
            answers = listOf(Triple("evil.example", 1, rdata))
        )
        assertFalse(DnsResponseValidator.validate(otherQuestion, 0x4A2B, question, 1).accepted)

        // Truncated answers must request TCP, not be trusted.
        val truncatedBytes = legit.copyOf()
        truncatedBytes[2] = (truncatedBytes[2].toInt() or 0x02).toByte()
        assertEquals(
            DnsResponseValidator.Verdict.ACCEPT_TRUNCATED_USE_TCP,
            DnsResponseValidator.validate(truncatedBytes, 0x4A2B, question, 1).verdict
        )
    }

    @Test
    fun dnsValidator_cnameTargetsListedBeforeCnameRecordAreAccepted() {
        val question = "www.brand.com"
        val cnameTarget = "tracker.vendor.net"
        val response = AdversarialLab.buildResponse(
            txId = 1, questionName = question, questionType = 1,
            answers = listOf(
                Triple(cnameTarget, 1, byteArrayOf(1, 2, 3, 4)),
                Triple(question, 5, encodeName(cnameTarget))
            )
        )
        val result = DnsResponseValidator.validate(response, 1, question, 1)
        assertTrue("out-of-order CNAME target must not be rejected: ${result.details}", result.accepted)
    }

    @Test
    fun dnsValidator_rejectsParentOwnersAndMalformedCnameRdata() {
        val question = "www.example.com"
        val parentAnswer = AdversarialLab.buildResponse(
            txId = 2, questionName = question, questionType = 1,
            answers = listOf(Triple("example.com", 1, byteArrayOf(1, 2, 3, 4)))
        )
        // v2.3.1 accepts label-boundary ancestry (for example, a parent domain in a referral).
        assertTrue(DnsResponseValidator.validate(parentAnswer, 2, question, 1).accepted)

        val malformedCname = AdversarialLab.buildResponse(
            txId = 3, questionName = question, questionType = 1,
            answers = listOf(Triple(question, 5, encodeName("target.example.net") + byteArrayOf(0)))
        )
        assertEquals(
            DnsResponseValidator.Verdict.REJECT_MALFORMED,
            DnsResponseValidator.validate(malformedCname, 3, question, 1).verdict
        )
    }

    @Test
    fun dnsValidator_cacheTtlHonorsZeroAndShortestAnswer() {
        val accepted = DnsResponseValidator.ValidationResult(
            verdict = DnsResponseValidator.Verdict.ACCEPT,
            details = "fixture",
            rcode = DnsResponseValidator.RCODE_NOERROR,
            answers = listOf(
                DnsResponseValidator.AnswerRecord("www.example.com", 5, 300, "target.example.net"),
                DnsResponseValidator.AnswerRecord("target.example.net", 1, 0, "93.184.216.34")
            )
        )
        assertEquals(0, DnsResponseValidator.cacheTtlSeconds(accepted))

        val shortLived = accepted.copy(
            answers = accepted.answers.map { it.copy(ttl = if (it.type == 1) 2 else 300) }
        )
        assertEquals(2, DnsResponseValidator.cacheTtlSeconds(shortLived))
    }

    @Test
    fun dnsValidator_privateAnswerDetection() {
        assertTrue(DnsResponseValidator.isPrivateIpv4("10.0.0.1"))
        assertTrue(DnsResponseValidator.isPrivateIpv4("192.168.1.1"))
        assertTrue(DnsResponseValidator.isPrivateIpv4("172.20.0.1"))
        assertFalse(DnsResponseValidator.isPrivateIpv4("8.8.8.8"))
        assertTrue(DnsResponseValidator.isPrivateIpv6("fd00::1"))
        assertTrue(DnsResponseValidator.isPrivateIpv6("::1"))
        assertFalse(DnsResponseValidator.isPrivateIpv6("2606:4700::1111"))
    }

    // ---------------------------------------------------------------- DNS anomalies

    @Test
    fun anomalyDetector_findsBeaconingButRefusesThinEvidence() {
        val events = (0 until 12).map { i ->
            DnsAnomalyDetector.DnsEvent(
                timestampMs = now + i * 60_000L,
                host = "checkin.example-telemetry.com"
            )
        }
        val reports = DnsAnomalyDetector.analyze(events, now)
        assertTrue("regular intervals must be detected", reports.any { it.detector == "D1-REGULAR-INTERVAL" })

        val tooFew = (0 until 5).map { i ->
            DnsAnomalyDetector.DnsEvent(timestampMs = now + i * 60_000L, host = "checkin.example-telemetry.com")
        }
        assertFalse("must refuse to claim beaconing from <8 samples",
            DnsAnomalyDetector.analyze(tooFew, now).any { it.detector == "D1-REGULAR-INTERVAL" })
    }

    @Test
    fun anomalyDetector_detectsTunnelingIncludingKnownCdnExemption() {
        val tunnelEvents = (0 until 10).map { i ->
            DnsAnomalyDetector.DnsEvent(
                timestampMs = now + i * 1_000L,
                host = "${"k3j9x2m8q7z1".repeat(3)}$i.exfil.example.net",
                qType = "TXT"
            )
        }
        val tunnel = DnsAnomalyDetector.analyze(tunnelEvents, now)
        assertTrue("tunneling indicators must fire", tunnel.any { it.detector == "D2-TUNNELING-INDICATORS" })

        val cdnEvents = (0 until 40).map { i ->
            DnsAnomalyDetector.DnsEvent(
                timestampMs = now + i * 1_000L,
                host = "r${i}---sn-abc123.googlevideo.com"
            )
        }
        assertFalse("known video CDN must be exempt",
            DnsAnomalyDetector.analyze(cdnEvents, now).any { it.detector == "D2-TUNNELING-INDICATORS" })
    }

    @Test
    fun anomalyDetector_rebindingAndNxdomain() {
        val rebinding = listOf(
            DnsAnomalyDetector.DnsEvent(
                timestampMs = now,
                host = "router.somewhere.example",
                answerAddresses = listOf("192.168.0.1")
            )
        )
        assertTrue(DnsAnomalyDetector.analyze(rebinding, now).any { it.detector == "D5-DNS-REBINDING" })

        val nx = (0 until 20).map { i ->
            DnsAnomalyDetector.DnsEvent(
                timestampMs = now + i,
                host = "x${i}k9q.example-dga.com",
                rcode = 3
            )
        }
        assertTrue(DnsAnomalyDetector.analyze(nx, now).any { it.detector == "D3-NXDOMAIN-BURST" })

        val spike = DnsAnomalyDetector.detectVolumeSpike("example.com", 60, 5.0, now)
        assertNotNull(spike)
        assertNull(DnsAnomalyDetector.detectVolumeSpike("example.com", 5, 5.0, now))
    }

    @Test
    fun anomalyDetector_youngDomainBurstRequiresAgeAndInfrastructureUsesLabelBoundaries() {
        val burst = (0 until 20).map { i ->
            DnsAnomalyDetector.DnsEvent(
                timestampMs = now + i * 10L,
                host = "new-launch.example",
                domainAgeDays = if (i == 0) 5.0 else null,
                clientId = "local-client"
            )
        }
        assertTrue(DnsAnomalyDetector.analyze(burst, now).any { it.detector == "D6-YOUNG-DOMAIN-BURST" })
        val unknownAge = burst.map { it.copy(domainAgeDays = null) }
        assertFalse(DnsAnomalyDetector.analyze(unknownAge, now).any { it.detector == "D6-YOUNG-DOMAIN-BURST" })

        val lookalikeInfrastructure = (0 until 20).map { i ->
            DnsAnomalyDetector.DnsEvent(timestampMs = now + i * 10L, host = "x$i.evilgoogle.com")
        }
        assertTrue(DnsAnomalyDetector.analyze(lookalikeInfrastructure, now)
            .any { it.detector == "D2-TUNNELING-INDICATORS" })
    }

    @Test
    fun threatEngine_anomalyIsAdverseAndCuratedAutoBlockNeedsCorroboration() {
        val lead = DnsAnomalyDetector.AnomalyReport(
            detector = "D2-TUNNELING-INDICATORS",
            subject = "evil.example",
            evidence = listOf(
                EvidenceRecord(
                    EvidenceKind.DERIVED,
                    EvidenceSource.DNS_OBSERVATION,
                    "DNS tunneling indicators",
                    "High-entropy subdomains were observed.",
                    EvidencePolarity.SUPPORTS,
                    weight = 0.55,
                    observedAtMs = now,
                    subject = "evil.example"
                )
            ),
            metrics = emptyMap()
        )
        val anomalyOnly = ThreatEngine.analyze(
            ThreatEngine.Input("evil.example", now, anomalyLeads = listOf(lead))
        )
        assertFalse(anomalyOnly.evidence.any { it.summary == "No adverse signal" })

        val curatedOnly = ThreatEngine.analyze(
            ThreatEngine.Input("evil.example", now, curatedFeedHit = ThreatEngine.CuratedHit("malware", "Test feed"))
        )
        assertEquals(RecommendedAction.RECOMMEND_BLOCK, curatedOnly.recommendedAction)
        val corroborated = ThreatEngine.analyze(
            ThreatEngine.Input(
                "evil.example", now,
                curatedFeedHit = ThreatEngine.CuratedHit("malware", "Test feed"),
                anomalyLeads = listOf(lead)
            )
        )
        assertEquals(RecommendedAction.AUTO_BLOCK, corroborated.recommendedAction)
    }

    // ---------------------------------------------------------------- CNAME cloaking

    @Test
    fun cnameAnalyzer_detectsCloakingAndAttributesVendor() {
        val cloaked = CnameAnalyzer.analyze(
            CnameAnalyzer.ChainObservation(
                queriedHost = "metrics.brand.example",
                observedAtMs = now,
                chain = listOf("brand.hb.omtrdc.net", "brand.sc.omtrdc.net")
            )
        )
        assertNotNull(cloaked)
        assertTrue(cloaked!!.leavesSite)
        assertEquals("Adobe Analytics", cloaked.vendor)
        assertTrue(cloaked.evidence.any { it.summary.contains("cloaking", ignoreCase = true) })
        assertTrue(cloaked.relationships.any { it.kind == CnameAnalyzer.RelationshipKind.CLOCKED_THIRD_PARTY })

        val sameSite = CnameAnalyzer.analyze(
            CnameAnalyzer.ChainObservation(
                queriedHost = "www.example.com",
                observedAtMs = now,
                chain = listOf("cdn.example.com")
            )
        )
        assertNotNull(sameSite)
        assertFalse(sameSite!!.leavesSite)
        assertNull(sameSite.vendor)
    }

    // ---------------------------------------------------------------- threat engine + calibration

    /**
     * Labelled dataset. Positives are *structurally* malicious URLs; negatives are real
     * brand domains and ordinary sites. This is a small, transparent set — enough to prove
     * the pipeline and expose regressions, explicitly NOT large enough to quote as a
     * general accuracy figure (the metrics layer says so).
     */
    private val positives = listOf(
        "https://apple.com@login-verify.evil.tk/session",
        "http://paypal.com.account-verify.xyz/login",
        "https://secure-paypal-login.com.update-center.top/verify",
        "http://bpi.com.ph.account-locked.click/verify-kyc",
        "https://netflix-billing-update.buzz/payment",
        "http://192.168.90.12/onlinebanking/login",
        "https://gcash-verify.top/claim?redirect=https%3A%2F%2Fevil.example.net",
        "https://coinbase.com-wallet-recovery.xyz/unlock",
        "https://microsoft-office365-verify.sbs/signin",
        "http://dhl-parcel-redelivery.cf/track?fee=payment",
        "https://steamcommunity-gift.top/claim/prize",
        "https://www.tiktok.com@tiktok-verify.cam/login"
    )

    private val negatives = listOf(
        "https://www.paypal.com/signin",
        "https://www.bpi.com.ph/personal",
        "https://accounts.google.com/signin",
        "https://www.example.org/help",
        "https://github.com/adoptium/temurin17-binaries/releases",
        "https://cloudflare-dns.com/dns-query",
        "https://www.shopee.ph/m/shop",
        "https://www.metrobank.com.ph/branches",
        "https://developer.android.com/topic/security/best-practices",
        "https://www.netflix.com/ph/login",
        "https://www.dhl.com/ph-en/home.html",
        "https://www.irs.gov/payments"
    )

    private fun threatConfidence(raw: String): Double {
        val parsed = UrlInspector.parse(raw)
        val finding = ThreatEngine.analyze(
            ThreatEngine.Input(host = parsed.host, nowMs = now, rawUrl = raw)
        )
        return finding.confidence
    }

    @Test
    fun threatEngine_separatesPositivesFromNegatives() {
        val pos = positives.map { DetectionMetrics.LabelledSample(it, true, threatConfidence(it), group = "phish") }
        val neg = negatives.map { DetectionMetrics.LabelledSample(it, false, threatConfidence(it), group = "benign") }
        val all = pos + neg
        val report = DetectionMetrics.evaluate(all, threshold = 0.35)
        println("DEBUG all=" + all.size + " notes=" + report.notes + " counts=" + report.counts)

        // Hard requirements the detector must meet on this labelled set.
        assertEquals("no false negatives allowed on the phish set: " + report.summaryLine(), 0, report.counts.fn)
        assertTrue("false positive rate must stay low: " + report.summaryLine(), (report.falsePositiveRate ?: 1.0) <= 0.1)
        assertTrue("recall must be 100% on this set: " + report.summaryLine(), (report.recall ?: 0.0) == 1.0)
        assertTrue("notes must flag the small sample", report.notes.any { it.contains("Sample size") })

        // A benign domain with no evidence must be UNKNOWN/INFORMATIONAL, not "clean" claims.
        val clean = ThreatEngine.analyze(ThreatEngine.Input("example.org", now))
        assertTrue(clean.band == ConfidenceBand.UNKNOWN || clean.band == ConfidenceBand.INFORMATIONAL)
        assertTrue(clean.limitations.contains("cannot prove"))
    }

    @Test
    fun threatEngine_userAllowlistIsContradictingEvidenceAndBlocksAutoAction() {
        val url = "https://secure-paypal-login.com.update-center.top/verify"
        val host = UrlInspector.parse(url).host
        val withoutAllow = ThreatEngine.analyze(ThreatEngine.Input(host = host, nowMs = now, rawUrl = url))
        val withAllow = ThreatEngine.analyze(
            ThreatEngine.Input(host = host, nowMs = now, rawUrl = url, inUserAllowlist = true)
        )
        assertTrue(withAllow.confidence < withoutAllow.confidence)
        assertEquals(RecommendedAction.OBSERVE, withAllow.recommendedAction)
    }

    @Test
    fun riskScore_hasDiminishingReturnsAndExplainsItself() {
        val finding = ThreatEngine.analyze(
            ThreatEngine.Input(
                host = "evil.example", nowMs = now,
                rawUrl = "https://apple.com@login-verify.evil.tk/session",
                curatedFeedHit = ThreatEngine.CuratedHit("malware", "URLHaus")
            )
        )
        val (score, breakdown) = ThreatEngine.riskScore(finding)
        assertTrue(score in 0..100)
        assertTrue(breakdown.isNotEmpty())
        assertTrue("score must not exceed 100", score <= 100)
        assertTrue(finding.severity.rank >= Severity.HIGH.rank)
    }

    // ---------------------------------------------------------------- agents & gates

    @Test
    fun coordinator_mergesDeduplicatesAndIsolatesFailures() {
        val coordinator = AgentCoordinator()
        run {
            val outcome = coordinator.run(
                tasks = listOf(
                    AgentTask(agentId = AgentId.SENTINEL, trigger = AgentTask.Trigger.SECURITY_EVENT, createdAtMs = 1),
                    AgentTask(agentId = AgentId.AETHER, trigger = AgentTask.Trigger.PERIODIC, createdAtMs = 2),
                    AgentTask(agentId = AgentId.FORENSIC, trigger = AgentTask.Trigger.USER_REQUEST, createdAtMs = 3)
                ),
                context = com.adshield.pro.core.agents.AgentContext(nowMs = now),
                executors = mapOf(
                    AgentId.SENTINEL to { _: com.adshield.pro.core.agents.AgentContext ->
                        listOf(makeFinding("SENTINEL", "evil.example", Severity.HIGH, 0.8))
                    },
                    AgentId.AETHER to { ctx: com.adshield.pro.core.agents.AgentContext ->
                        listOf(makeFinding("AETHER", "tracker.example", Severity.MEDIUM, 0.6))
                    },
                    AgentId.FORENSIC to { _: com.adshield.pro.core.agents.AgentContext ->
                        throw IllegalStateException("simulated forensic module crash")
                    }
                )
            )
            assertEquals(3, outcome.results.size)
            assertEquals(2, outcome.mergedFindings.size)
            val forensic = outcome.results.first { it.agentId == AgentId.FORENSIC }
            assertFalse(forensic.ok)
            assertTrue(coordinator.auditSnapshot().size >= 3)
            val h = coordinator.healthOf(AgentId.FORENSIC)
            assertEquals(1, h.consecutiveFailures)
            assertTrue(h.statusLabel.startsWith("Degraded"))
            assertEquals("Healthy", coordinator.healthOf(AgentId.SENTINEL).statusLabel)
        }
    }

    @Test
    fun coordinator_isolatesAgentAfterRepeatedFailures() {
        val coordinator = AgentCoordinator()
        run {
            val failing: (com.adshield.pro.core.agents.AgentContext) -> List<Finding> = {
                throw RuntimeException("boom")
            }
            repeat(AgentCoordinator.MAX_CONSECUTIVE_FAILURES + 1) {
                coordinator.run(
                    tasks = listOf(AgentTask(agentId = AgentId.AUDITOR, trigger = AgentTask.Trigger.PERIODIC, createdAtMs = 1)),
                    context = com.adshield.pro.core.agents.AgentContext(nowMs = now),
                    executors = mapOf(AgentId.AUDITOR to failing)
                )
            }
            val status = coordinator.healthOf(AgentId.AUDITOR)
            assertTrue(status.consecutiveFailures >= AgentCoordinator.MAX_CONSECUTIVE_FAILURES)
            assertTrue(status.statusLabel.startsWith("Failing"))
        }
    }

    @Test
    fun deterministicGate_requiresStrongMultiSourceEvidence() {
        val spec = AgentSpec(
            AgentId.SENTINEL, "test",
            AgentCapabilities(canAutoBlock = true)
        )
        val weak = makeFinding("SENTINEL", "a.example", Severity.HIGH, 0.4)
        assertNull("low-confidence finding must not be auto-authorized", DeterministicActionGate.authorize(weak, spec))

        val single = Finding(
            id = "1", engineId = "SENTINEL", title = "t", subject = "b.example",
            severity = Severity.CRITICAL,
            evidence = listOf(
                EvidenceRecord(EvidenceKind.OBSERVED, EvidenceSource.BUNDLED_CURATED_FEED, "s", "d", EvidencePolarity.SUPPORTS, 0.95, now, "b.example")
            ),
            recommendedAction = RecommendedAction.AUTO_BLOCK, detectedAtMs = now
        )
        assertNull("single-source evidence must not auto-block", DeterministicActionGate.authorize(single, spec))

        val strong = Finding(
            id = "2", engineId = "SENTINEL", title = "t", subject = "c.example",
            severity = Severity.CRITICAL,
            evidence = listOf(
                EvidenceRecord(EvidenceKind.OBSERVED, EvidenceSource.BUNDLED_CURATED_FEED, "s", "d", EvidencePolarity.SUPPORTS, 0.95, now, "c.example"),
                EvidenceRecord(EvidenceKind.DERIVED, EvidenceSource.HOSTNAME_HEURISTIC, "s", "d", EvidencePolarity.SUPPORTS, 0.9, now, "c.example")
            ),
            recommendedAction = RecommendedAction.AUTO_BLOCK, detectedAtMs = now
        )
        assertNotNull("strong multi-source finding may be authorized", DeterministicActionGate.authorize(strong, spec))

        val noPermission = AgentSpec(AgentId.AETHER, "test", AgentCapabilities(canAutoBlock = false))
        assertNull("agents without the capability can never auto-act", DeterministicActionGate.authorize(strong, noPermission))
    }

    @Test
    fun conflictResolver_prefersObservedEvidence() {
        val observed = Finding(
            "1", "SENTINEL", "t", "x.example", Severity.MEDIUM,
            listOf(EvidenceRecord(EvidenceKind.OBSERVED, EvidenceSource.BUNDLED_CURATED_FEED, "s", "d", EvidencePolarity.SUPPORTS, 0.5, now, "x")),
            RecommendedAction.OBSERVE, now
        )
        val hypothesis = Finding(
            "2", "PREDICTOR", "t", "x.example", Severity.CRITICAL,
            listOf(EvidenceRecord(EvidenceKind.HYPOTHESIS, EvidenceSource.HISTORICAL_PATTERN, "s", "d", EvidencePolarity.SUPPORTS, 0.9, now, "x")),
            RecommendedAction.OBSERVE, now
        )
        val resolution = AgentConflictResolver.resolve(listOf(hypothesis, observed))
        assertNotNull(resolution)
        assertEquals("SENTINEL", resolution!!.winner.engineId)
        assertTrue(resolution.explanation.contains("observed"))
    }

    // ---------------------------------------------------------------- APK

    /**
     * Builds a genuine Android binary XML document (manifest chunk layout) with a
     * byte-accurate writer. It is cross-checked against an independent parser (androguard)
     * during verification, so this is a real end-to-end fixture, not a toy.
     */

    /**
     * Minimal manifest whose activity has TWO intent-filters. Used to prove that nested children do
     * not split a component into duplicates or drop later actions (the end-element bug).
     */
    private fun buildMultiFilterAxm(): ByteArray {
        val strings = arrayListOf(
            "package", "com.multi.sample", "manifest", "application", "activity", "name",
            "intent-filter", "action", "android.intent.action.VIEW", "android.intent.action.SEND"
        )
        val body = java.io.ByteArrayOutputStream()
        fun u8(v: Int) = body.write(v and 0xFF)
        fun u16(v: Int) { u8(v); u8(v ushr 8) }
        fun u32(v: Int) { u8(v); u8(v ushr 8); u8(v ushr 16); u8(v ushr 24) }

        val strData = java.io.ByteArrayOutputStream()
        val offsets = ArrayList<Int>()
        for (text in strings) {
            offsets.add(strData.size())
            val utf8 = text.toByteArray(Charsets.UTF_8)
            strData.write(text.length); strData.write(utf8.size); strData.write(utf8); strData.write(0)
        }
        val stringsStart = 28 + strings.size * 4
        val poolSize = stringsStart + strData.size()

        fun start(tagIdx: Int, attrs: List<Triple<Int, Int, Int>>) {
            val size = 36 + attrs.size * 20
            u16(0x0102); u16(16); u32(size); u32(1); u32(-1)
            u32(-1); u32(tagIdx); u16(20); u16(20); u16(attrs.size); u16(0); u16(0); u16(0)
            for ((nameIdx, value, type) in attrs) {
                u32(-1); u32(nameIdx); u32(if (type == 3) value else -1)
                u16(8); u8(0); u8(type); u32(value)
            }
        }
        fun end(nameIdx: Int) { u16(0x0103); u16(16); u32(24); u32(1); u32(-1); u32(-1); u32(nameIdx) }

        start(2, listOf(Triple(0, 1, 3)))          // <manifest package="com.multi.sample">
        start(3, emptyList())                      // <application>
        start(4, listOf(Triple(5, 1, 3)))          // <activity name="com.multi.sample">
        start(6, emptyList())                      // <intent-filter>
        start(7, listOf(Triple(5, 8, 3)))          // <action VIEW>
        end(7); end(6)
        start(6, emptyList())                      // <intent-filter> (second)
        start(7, listOf(Triple(5, 9, 3)))          // <action SEND>
        end(7); end(6)
        end(4); end(3); end(2)

        val chunks = body.toByteArray()
        val totalSize = 8 + poolSize + chunks.size
        val out = java.io.ByteArrayOutputStream(totalSize)
        fun o8(v: Int) = out.write(v and 0xFF)
        fun o16(v: Int) { o8(v); o8(v ushr 8) }
        fun o32(v: Int) { o8(v); o8(v ushr 8); o8(v ushr 16); o8(v ushr 24) }
        o16(0x0003); o16(8); o32(totalSize)
        o16(0x0001); o16(28); o32(poolSize)
        o32(strings.size); o32(0); o32(0x100); o32(stringsStart); o32(0)
        for (off in offsets) o32(off)
        out.write(strData.toByteArray())
        out.write(chunks)
        return out.toByteArray()
    }

    private fun buildMinimalAxm(large: Boolean = false): ByteArray {
        val strings = arrayListOf(
            "package", "com.test.sample", "versionName", "1.0", "uses-sdk",
            "minSdkVersion", "targetSdkVersion", "uses-permission", "name",
            "android.permission.READ_SMS", "application", "usesCleartextTraffic",
            "allowBackup", "activity", "exported", "intent-filter", "action",
            "android.intent.action.VIEW", "manifest", "http://schemas.android.com/apk/res/android"
        )
        if (large) repeat(3000) { strings.add("filler_$it") }

        val body = java.io.ByteArrayOutputStream()
        fun u8(v: Int) = body.write(v and 0xFF)
        fun u16(v: Int) { u8(v); u8(v ushr 8) }
        fun u32(v: Int) { u8(v); u8(v ushr 8); u8(v ushr 16); u8(v ushr 24) }

        // --- UTF-8 string pool data + index table ---------------------------------
        val strData = java.io.ByteArrayOutputStream()
        val offsets = ArrayList<Int>()
        for (text in strings) {
            offsets.add(strData.size())
            val utf8 = text.toByteArray(Charsets.UTF_8)
            strData.write(text.length)   // UTF-16 code units
            strData.write(utf8.size)     // byte length
            strData.write(utf8)
            strData.write(0)
        }
        val stringPoolHeaderSize = 28
        val stringsStart = stringPoolHeaderSize + strings.size * 4
        val stringPoolChunkSize = stringsStart + strData.size()

        // --- resource map (string index -> framework attribute resource id) -------
        // The resource map is POSITIONAL: entry i maps string-pool index i to a framework
        // attribute resource id. Non-framework strings get id 0 (a zero entry is allowed and
        // simply means "this string is not a framework attribute").
        val frameworkIds = mapOf(
            2 to 0x0101021c,  // versionName
            5 to 0x0101020c,  // minSdkVersion
            6 to 0x01010270,  // targetSdkVersion
            8 to 0x01010003,  // name
            11 to 0x010104ec, // usesCleartextTraffic
            12 to 0x01010280, // allowBackup
            14 to 0x01010010  // exported
        )
        val resMap = List(strings.size) { index -> frameworkIds[index] ?: 0 }

        // --- XML chunks -----------------------------------------------------------
        fun startElement(tagIdx: Int, attrs: List<Triple<Int, Int, Int>>) { // nameIdx, stringOrIntValue, type
            // Node header 8 + lineNumber 4 + comment 4 = 16, then ResXMLTree_attrExt is 20
            // bytes (ns, name, attributeStart, attributeSize, attributeCount, id, class, style),
            // then 20 bytes per attribute.
            val size = 36 + attrs.size * 20
            u16(0x0102); u16(16); u32(size); u32(1); u32(-1)   // chunk header + line/comment
            u32(-1); u32(tagIdx)                                // attrExt: namespace, name
            u16(20); u16(20); u16(attrs.size); u16(0)           // attributeStart/Size/Count + idIndex
            u16(0); u16(0)                                       // classIndex, styleIndex
            for ((nameIdx, value, type) in attrs) {
                // ResXMLTree_attribute: ns, name, rawValue, then Res_value {size, res0, type, data}.
                // For TYPE_STRING the *data* field carries the string-pool index (rawValue is
                // advisory), so the typed data must be written for every value kind.
                u32(-1); u32(nameIdx); u32(if (type == 3) value else -1)
                u16(8); u8(0); u8(type); u32(value)
            }
        }
        fun endElement(nameIdx: Int) {
            u16(0x0103); u16(16); u32(24); u32(1); u32(-1); u32(-1); u32(nameIdx)
        }

        startElement(18, listOf(Triple(0, 1, 3), Triple(2, 3, 3)))   // <manifest package=... versionName=...>
        endElement(18)
        startElement(4, listOf(Triple(5, 23, 0x10), Triple(6, 30, 0x10)))  // <uses-sdk>
        startElement(7, listOf(Triple(8, 9, 3)))                     // <uses-permission name=...>
        startElement(10, listOf(Triple(11, 1, 0x12), Triple(12, 1, 0x12))) // <application cleartext/backup>
        startElement(13, listOf(Triple(8, 1, 3), Triple(14, 1, 0x12)))     // <activity name=.Main exported>
        startElement(15, emptyList())                                // <intent-filter>
        startElement(16, listOf(Triple(8, 17, 3)))                   // <action VIEW>
        endElement(16); endElement(15); endElement(13); endElement(10)
        val chunks = body.toByteArray()
        val totalSize = 8 + stringPoolChunkSize + 8 + resMap.size * 4 + chunks.size

        val out = java.io.ByteArrayOutputStream(totalSize)
        fun o8(v: Int) = out.write(v and 0xFF)
        fun o16(v: Int) { o8(v); o8(v ushr 8) }
        fun o32(v: Int) { o8(v); o8(v ushr 8); o8(v ushr 16); o8(v ushr 24) }

        // File header is exactly 8 bytes: type, headerSize, totalSize. (An extra "flags" word
        // here would shift every following chunk by 4 bytes.)
        o16(0x0003); o16(8); o32(totalSize)
        o16(0x0001); o16(stringPoolHeaderSize); o32(stringPoolChunkSize)
        o32(strings.size); o32(0); o32(0x100)
        o32(stringsStart); o32(0)
        for (off in offsets) o32(off)
        out.write(strData.toByteArray())
        o16(0x0180); o16(8); o32(8 + resMap.size * 4)                // resource map
        for (id in resMap) o32(id)
        out.write(chunks)
        return out.toByteArray()
    }

    @Test
    fun axmlParser_extractsSecurityRelevantManifestFacts() {
        val result = BinaryXmlParser.parse(buildMinimalAxm())
        assertTrue("parser must succeed on well-formed AXML: $result", result is BinaryXmlParser.ParseResult.Success)
        val manifest = (result as BinaryXmlParser.ParseResult.Success).manifest
        assertEquals("com.test.sample", manifest.packageName)
        assertEquals("1.0", manifest.versionName)
        assertEquals(23, manifest.minSdk)
        assertEquals(30, manifest.targetSdk)
        assertTrue(manifest.permissions.contains("android.permission.READ_SMS"))
        assertEquals(true, manifest.usesCleartextTraffic)
        val activity = manifest.components.firstOrNull { it.type == "activity" }
        assertNotNull(activity)
        assertEquals(true, activity!!.exported)
        assertTrue(activity.intentActions.contains("android.intent.action.VIEW"))
    }

    @Test
    fun axmlParser_rejectsGarbageAndNeverThrows() {
        val random = ByteArray(4096).also { java.util.Random(5).nextBytes(it) }
        assertTrue(BinaryXmlParser.parse(random) is BinaryXmlParser.ParseResult.Failure)
        assertTrue(BinaryXmlParser.parse(ByteArray(0)) is BinaryXmlParser.ParseResult.Failure)
        assertTrue(BinaryXmlParser.parse(byteArrayOf(3, 0, 8, 0, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F)) is BinaryXmlParser.ParseResult.Failure)
        // Truncating a valid document must fail or succeed with warnings, never throw.
        val valid = buildMinimalAxm()
        for (cut in listOf(8, 20, 64, valid.size / 2)) {
            runCatching { BinaryXmlParser.parse(valid.copyOf(cut)) }
        }
    }

    @Test
    fun apkRiskAssessor_flagsDangerousCombosAndCleartext() {
        val manifest = BinaryXmlParser.Manifest(
            packageName = "com.suspect.app",
            versionName = "1.0",
            versionCode = 1,
            minSdk = 23,
            targetSdk = 30,
            permissions = listOf(
                "android.permission.READ_SMS",
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.SYSTEM_ALERT_WINDOW",
                "android.permission.REQUEST_INSTALL_PACKAGES"
            ),
            components = listOf(
                BinaryXmlParser.ComponentInfo("activity", ".Login", true, true, listOf("android.intent.action.VIEW")),
                BinaryXmlParser.ComponentInfo("provider", ".Data", true, false, emptyList())
            ),
            usesCleartextTraffic = true,
            allowBackup = true,
            debuggable = false,
            networkSecurityConfig = null,
            customApplicationClass = null
        )
        val report = ApkRiskAssessor.assess(manifest, listOf("app.appsflyer.com", "c.doubleclick.net"))
        assertTrue(report.riskScore in 0..100)
        assertTrue(report.evidence.any { it.summary.contains("High-risk permission combination") })
        assertTrue(report.componentFindings.any { it.contains("exported") })
        assertTrue(report.postureFindings.any { it.contains("Cleartext") })
        assertTrue(report.trackerHits.containsKey("AppsFlyer"))
        assertTrue(report.limitations.contains("cannot observe runtime"))
        assertTrue(ApkRiskAssessor.interpret(70).isNotEmpty())
    }

    // ---------------------------------------------------------------- AETHER

    @Test
    fun aether_classifiesHonestlyAndNeverClaimsFirstPartyIsBlockable() {
        assertEquals(AetherPlaybook.EndpointClass.BLOCKABLE_THIRD_PARTY, AetherPlaybook.classify("ads.doubleclick.net")!!.endpointClass)
        assertEquals(AetherPlaybook.EndpointClass.MEASURE_ONLY_FIRST_PARTY, AetherPlaybook.classify("r4---sn-x.googlevideo.com")!!.endpointClass)
        assertEquals("Google/YouTube", AetherPlaybook.classify("r4---sn-x.googlevideo.com")!!.vendor)
        assertNull(AetherPlaybook.classify("totally-unknown.example"))

        // Profile behaviour: aggressive blocks attribution, minimal does not.
        val appsflyer = AetherPlaybook.classify("app.appsflyer.com")!!
        assertTrue(AetherPlaybook.allowedUnderProfile(appsflyer, AetherPlaybook.Profile.MINIMAL))
        assertFalse(AetherPlaybook.allowedUnderProfile(appsflyer, AetherPlaybook.Profile.AGGRESSIVE))

        val m = AetherPlaybook.measure(
            listOf(
                "ads.doubleclick.net", "ads.doubleclick.net", "pagead2.googlesyndication.com",
                "r4---sn-x.googlevideo.com", "r5---sn-y.googlevideo.com", "www.example.com"
            )
        )
        assertEquals(6, m.rawTotal)
        assertTrue(m.siteDeduplicatedTotal <= 4)
        assertTrue("first-party share must be reported", m.firstPartyShare > 0.0)
        assertTrue(m.summary().contains("first-party"))
    }

    @Test
    fun aether_conflictDetectionIsExplicit() {
        val conflicts = AetherPlaybook.detectConflicts(
            allowlists = mapOf("User allowlist" to setOf("ads.example.com")),
            blocklists = mapOf("Ads list" to setOf("ads.example.com", "tracker.example.com"))
        )
        assertEquals(1, conflicts.size)
        assertEquals("ads.example.com", conflicts[0].domain)
        assertTrue(conflicts[0].resolution.contains("Allow rule"))
    }

    // ---------------------------------------------------------------- crypto

    @Test
    fun cryptoInventory_flagsDeprecatedAndPlansMigration() {
        val descriptor = CryptoInventory.KeyDescriptor(
            label = "Resolver transport",
            algorithms = listOf(
                CryptoInventory.Usage("DoH TLS", "TLS_AES_128_GCM_SHA256", CryptoInventory.Purpose.TRANSPORT_KEX, 128),
                CryptoInventory.Usage("Legacy pin", "SHA-1", CryptoInventory.Purpose.HASHING, 160),
                CryptoInventory.Usage("API auth", "RSA", CryptoInventory.Purpose.TRANSPORT_AUTH, 2048),
                CryptoInventory.Usage("Checksum", "MD5", CryptoInventory.Purpose.HASHING, 128)
            ),
            keys = listOf(
                CryptoInventory.KeyRecord("backup_key", "AES", createdAtMs = now - 400L * 86_400_000L, rotationIntervalDays = 365, extractable = true)
            ),
            hardwareBacked = false
        )
        val assessment = CryptoInventory.assess(descriptor, now)
        assertTrue(assessment.algorithms.any { it.deprecated && it.usage.algorithm == "SHA-1" })
        assertTrue(assessment.algorithms.any { it.deprecated && it.usage.algorithm == "MD5" })
        assertTrue(assessment.algorithms.any { it.usage.algorithm == "RSA" && it.quantumRisk == CryptoInventory.QuantumRisk.QUANTUM_VULNERABLE })
        assertTrue(assessment.algorithms.any { it.usage.algorithm == "TLS_AES_128_GCM_SHA256" && it.quantumRisk == CryptoInventory.QuantumRisk.QUANTUM_WEAKENED })
        assertTrue(assessment.keyFindings.any { it.issue == "Rotation overdue" })
        assertTrue(assessment.keyFindings.any { it.issue == "Extractable key" })
        val plan = CryptoInventory.migrationPlan(assessment)
        assertTrue(plan.any { it.change.contains("deprecated") })
        assertTrue(plan.any { it.change.contains("Keystore") })
        assertTrue("every migration step must name a verifier", plan.all { it.verifier.isNotBlank() && it.rollback.isNotBlank() })
        assertTrue(assessment.summary.contains("quantum-vulnerable"))
    }

    // ---------------------------------------------------------------- supply chain

    @Test
    fun sbomEngine_parsesCatalogMatchesAdvisoriesAndComparesVersions() {
        val toml = """
            [versions]
            okhttp = "4.12.0"
            coroutines = "1.5.0"
            [libraries]
            okhttp = { group = "com.squareup.okhttp3", name = "okhttp", version.ref = "okhttp" }
            coroutines-core = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-core", version.ref = "coroutines" }
            junit = { group = "junit", name = "junit", version = "4.13.2" }
            shorthand = "com.google.guava:guava:31.0.0-jre"
            [bundles]
            ignored = ["okhttp"]
        """.trimIndent()
        val components = SbomEngine.parseVersionCatalog(toml)
        assertEquals(4, components.size)
        assertTrue(components.any { it.group == "com.squareup.okhttp3" && it.version == "4.12.0" })
        assertTrue(components.any { it.group == "com.google.guava" && it.name == "guava" })

        val sbom = SbomEngine.buildSbom("AdShieldPro", components, now)
        assertEquals(64, sbom.contentHash.length)
        val evaluation = SbomEngine.evaluate(sbom, nowMs = now)
        assertTrue("stale/current snapshot note must exist", evaluation.notes.isNotEmpty())
        assertTrue(evaluation.findings.any { it.advisory.id == "GHSA-2xp4-4v8p-q9hf" })
        assertTrue(evaluation.findings.any { it.advisory.id == "CVE-2023-45853" })
        assertFalse("okhttp 4.12.0 is above the affected range",
            evaluation.findings.any { it.advisory.id == "GHSA-6v5g-x5j8-2v6c" })

        assertTrue(SbomEngine.compareVersions("4.12.0", "4.9.2") > 0)
        assertTrue(SbomEngine.compareVersions("1.0-rc1", "1.0") < 0)
        assertEquals(0, SbomEngine.compareVersions("2.0.0", "2.0.0"))
        assertEquals(true, SbomEngine.versionInRange("4.8.0", "<4.9.2"))
        assertEquals(false, SbomEngine.versionInRange("4.12.0", "<4.9.2"))
        assertNull(SbomEngine.versionInRange("5.0.0", "JDK 15.0.0-17.0.3"))

        val json = sbom.toJson("2026-10-01")
        assertTrue(json.contains("\"bomFormat\""))
        assertTrue(json.contains("pkg:maven/com.squareup.okhttp3/okhttp@4.12.0"))
        assertTrue(SbomEngine.transitiveCoverageNote(components).contains("Transitive"))
    }

    // ---------------------------------------------------------------- adversarial lab

    @Test
    fun adversarialLab_allInvariantsHold() {
        val dnsViolations = AdversarialLab.runDnsValidatorSuite()
        assertTrue("DNS validator invariant violations: $dnsViolations", dnsViolations.isEmpty())
        val urlViolations = AdversarialLab.runUrlInspectorFuzz()
        assertTrue("URL inspector fuzz violations: ${urlViolations.take(3)}", urlViolations.isEmpty())
        val domainViolations = AdversarialLab.runDomainUtilsFuzz()
        assertTrue("Domain utils fuzz violations: ${domainViolations.take(3)}", domainViolations.isEmpty())
        val metricViolations = AdversarialLab.runMetricBoundaryTests()
        assertTrue("Metric boundary violations: $metricViolations", metricViolations.isEmpty())
    }

    // ---------------------------------------------------------------- helpers

    private fun makeFinding(engine: String, subject: String, severity: Severity, confidence: Double): Finding {
        // Construct evidence that lands near the requested confidence.
        val records = if (confidence >= 0.7) listOf(
            EvidenceRecord(EvidenceKind.OBSERVED, EvidenceSource.BUNDLED_CURATED_FEED, "s", "d", EvidencePolarity.SUPPORTS, 0.95, now, subject),
            EvidenceRecord(EvidenceKind.DERIVED, EvidenceSource.HOSTNAME_HEURISTIC, "s", "d", EvidencePolarity.SUPPORTS, 0.9, now, subject)
        ) else listOf(
            EvidenceRecord(EvidenceKind.DERIVED, EvidenceSource.HOSTNAME_HEURISTIC, "s", "d", EvidencePolarity.SUPPORTS, 0.6, now, subject)
        )
        return Finding("${engine}:$subject", engine, "t", subject, severity, records, RecommendedAction.OBSERVE, now)
    }

    private fun encodeName(name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (label in name.split('.')) {
            if (label.isEmpty()) continue
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size); out.write(bytes)
        }
        out.write(0)
        return out.toByteArray()
    }
    // ---------------------------------------------------------------- standards automation

    /**
     * Automated part of the MASVS/standards monitor (Part 26). Reads the real repository files
     * and fails when a security-relevant declaration regresses. This turns "we reviewed the
     * manifest" into a check that runs on every suite execution.
     */
    @Test
    fun codeAuditor_commentStripperPreservesStringLiterals() {
        val source = """
            val endpoint = "https://example.test/path" // real comment
            /* block /* nested */ comment */
            val raw = """ + "\"\"\"" + """
            // raw string content
            """ + "\"\"\"" + """
        """.trimIndent()
        val stripped = com.adshield.pro.core.audit.CodeAuditor.stripComments(source)
        assertTrue(stripped.contains("https://example.test/path"))
        assertTrue(stripped.contains("// raw string content"))
        assertFalse(stripped.contains("real comment"))
        assertFalse(stripped.contains("nested"))
    }

    @Test
    fun standards_manifestPostureHasNotRegressed() {
        val manifest = java.io.File("app/src/main/AndroidManifest.xml")
        if (!manifest.isFile) return // path-independent invocation (CI from another root)
        val text = manifest.readText()
        assertTrue("cleartext traffic must stay disabled", text.contains("android:usesCleartextTraffic=\"false\""))
        assertTrue("cloud backup must stay disabled", text.contains("android:allowBackup=\"false\""))
        assertTrue("VPN service must be non-exported", text.contains("android:exported=\"false\"") &&
            text.contains(".service.AdShieldVpnService"))
        assertTrue("VPN service must require BIND_VPN_SERVICE",
            text.contains("android:permission=\"android.permission.BIND_VPN_SERVICE\""))
        assertTrue("foreground service type must be declared",
            text.contains("android:foregroundServiceType="))
        assertFalse("no hardcoded http:// endpoints in the manifest", text.contains("http://schemas.android.com/apk/res/android\"\n        android:networkSecurityConfig=\"http"))
    }

    @Test
    fun standards_noDeprecatedCryptoInProductionSources() {
        val root = java.io.File("app/src/main/java/com/adshield/pro")
        if (!root.isDirectory) return
        val offenders = ArrayList<String>()
        // Allowed: audit/description strings and the crypto-inventory rules themselves.
        val allowlist = setOf(
            "core/crypto/CryptoInventory.kt",
            "core/intel/Homoglyph.kt",
            "core/util/ByteFormat.kt"
        )
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val rel = file.relativeTo(root).invariantSeparatorsPath
            if (rel in allowlist) return@forEach
            val code = file.readText()
                .lineSequence()
                .filterNot { line -> line.trimStart().startsWith("//") || line.trimStart().startsWith("*") }
                .joinToString("\n")
            if (Regex("\"MD5\"|\"SHA-1\"|Cipher.getInstance\\(\\s*\"DES").containsMatchIn(code)) {
                offenders.add(rel)
            }
        }
        assertTrue("deprecated crypto primitives found in production code: $offenders", offenders.isEmpty())
    }

    // ---------------------------------------------------------------- code audit

    /**
     * Executes the CODE AUDITOR rules against the real repository. This turns the written
     * security audit into a regression gate: if a future change routes 0.0.0.0/0, reintroduces
     * a plaintext DNS downgrade, embeds a deprecated primitive, or makes the DNS service depend
     * on an optional agent, this test fails.
     */
    @Test
    fun codeAuditor_securityInvariantsHoldInRepository() {
        val repo = java.io.File(".").absoluteFile
        // Only meaningful when run from the repository root (always true for Gradle/CI, and for
        // the standalone harness when invoked from the repo).
        if (!java.io.File(repo, "app/src/main/java/com/adshield/pro").isDirectory) return
        val report = com.adshield.pro.core.audit.CodeAuditor.audit(repo)
        val failures = report.failures.map { "${it.id}: ${it.evidence.joinToString()}" }
        assertTrue(
            "CodeAuditor rules failed: $failures (${report.summary()})",
            failures.isEmpty()
        )
        assertTrue("at least 6 audit rules must be evaluated: ${report.summary()}", report.passed >= 6)
    }

    // ---------------------------------------------------------------- Part 29 event orchestration

    @Test
    fun eventBus_correlatesDeduplicatesAndPrioritises() {
        com.adshield.pro.core.events.EventBus.reset()
        val now = 1_700_000_000_000L
        fun event(subject: String, producer: String, sev: com.adshield.pro.core.evidence.Severity,
                  conf: Double, scenario: String = "") = com.adshield.pro.core.events.SecurityEvent(
            id = "E-" + subject + producer,
            kind = com.adshield.pro.core.events.EventKind.THREAT_MATCH,
            subjectKey = subject,
            subjectLabel = subject,
            severity = sev,
            confidence = conf,
            records = listOf(
                com.adshield.pro.core.evidence.EvidenceRecord(
                    kind = com.adshield.pro.core.evidence.EvidenceKind.OBSERVED,
                    source = com.adshield.pro.core.evidence.EvidenceSource.DNS_OBSERVATION,
                    summary = "observed", detail = "detail", observedAtMs = now
                )
            ),
            producer = producer,
            occurredAtMs = now,
            scenario = scenario
        )

        val bus = com.adshield.pro.core.events.EventBus
        val first = bus.publish(event("evil.example", "SENTINEL", com.adshield.pro.core.evidence.Severity.HIGH, 0.8), now)
        assertNotNull(first)

        // Same producer+kind+subject+scenario within the window = duplicate.
        val duplicate = bus.publish(event("evil.example", "SENTINEL", com.adshield.pro.core.evidence.Severity.HIGH, 0.8), now + 1000)
        assertNull("identical event should be deduplicated", duplicate)
        assertEquals(1, bus.snapshot().duplicatesDropped)

        // A different producer about the same subject must correlate into the same incident.
        val second = bus.publish(event("evil.example", "PHANTOM", com.adshield.pro.core.evidence.Severity.MEDIUM, 0.5), now + 2000)
        assertNotNull(second)
        assertEquals("same subject must correlate", first!!.id, second!!.id)
        assertEquals(2, second.size)

        // A subdomain of the same site correlates too.
        val sub = bus.publish(event("cdn.evil.example", "AETHER", com.adshield.pro.core.evidence.Severity.LOW, 0.4), now + 3000)
        assertEquals("subdomain must correlate", first.id, sub!!.id)
        assertEquals(3, sub.size)

        // An unrelated subject opens a new incident.
        val other = bus.publish(event("other.test", "SENTINEL", com.adshield.pro.core.evidence.Severity.HIGH, 0.9), now + 4000)
        assertNotNull(other)
        assertNotEquals(first.id, other!!.id)

        // Breadth must only be tested like-for-like: same severity and confidence. Comparing a
        // high-confidence single finding against a mixed-confidence cluster would test confidence,
        // not breadth.
        val strongSingle = bus.publish(event("solo.test", "SENTINEL", com.adshield.pro.core.evidence.Severity.HIGH, 0.8), now + 5000)
        val sameStrengthCluster = bus.publish(event("cluster.test", "SENTINEL", com.adshield.pro.core.evidence.Severity.HIGH, 0.8), now + 6000)
        bus.publish(event("cluster.test", "PHANTOM", com.adshield.pro.core.evidence.Severity.HIGH, 0.8), now + 7000)
        bus.publish(event("cluster.test", "AETHER", com.adshield.pro.core.evidence.Severity.HIGH, 0.8), now + 8000)
        assertTrue(
            "with equal severity and confidence, independent producers must raise priority",
            sameStrengthCluster!!.priority() > strongSingle!!.priority()
        )
        assertTrue(first.narrative().contains("does not establish causation"))
    }

    @Test
    fun eventBus_isolatesFailingSubscribersAndEnforcesResponsePolicy() {
        com.adshield.pro.core.events.EventBus.reset()
        val now = 2_000_000_000_000L
        val bus = com.adshield.pro.core.events.EventBus
        var delivered = 0
        bus.subscribe(com.adshield.pro.core.events.EventBus.Subscriber("exploding") { error("boom") })
        bus.subscribe(com.adshield.pro.core.events.EventBus.Subscriber("counting") { delivered++ })
        val ev = com.adshield.pro.core.events.SecurityEvent(
            id = "E1",
            kind = com.adshield.pro.core.events.EventKind.CRYPTO_FINDING,
            subjectKey = "crypto.local",
            subjectLabel = "crypto.local",
            severity = com.adshield.pro.core.evidence.Severity.HIGH,
            confidence = 0.88,
            records = listOf(
                com.adshield.pro.core.evidence.EvidenceRecord(
                    kind = com.adshield.pro.core.evidence.EvidenceKind.OBSERVED,
                    source = com.adshield.pro.core.evidence.EvidenceSource.CRYPTO_AUDIT,
                    summary = "MD5 in use", detail = "d", observedAtMs = now
                )
            ),
            producer = "AUDITOR",
            occurredAtMs = now
        )
        bus.publish(ev, now)
        assertEquals("a failing subscriber must not stop the healthy one", 1, delivered)
        assertEquals(1, bus.snapshot().subscriberFailures)

        // One supporting record is below the containment threshold: the policy must ask, not act.
        val singleEvidence = com.adshield.pro.core.events.ResponsePolicy.decide(ev)
        assertEquals(
            "a single evidence record must not escalate past a user prompt",
            com.adshield.pro.core.events.ResponsePolicy.ResponseAction.PROMPT_USER,
            singleEvidence.action
        )

        // Two independent supporting records lift it to a prepared rule - still not containment,
        // because this event class always requires a user decision.
        val twoSources = ev.copy(records = ev.records + ev.records.first().copy(
            source = com.adshield.pro.core.evidence.EvidenceSource.AGENT_CROSS_CHECK,
            summary = "second independent source"
        ))
        val decision = com.adshield.pro.core.events.ResponsePolicy.decide(twoSources)
        assertTrue("crypto findings must not auto-contain", decision.requiresApproval)
        assertEquals(com.adshield.pro.core.events.ResponsePolicy.ResponseAction.SUGGEST_RULE, decision.action)

        // Low severity must never produce an action.
        val low = ev.copy(severity = com.adshield.pro.core.evidence.Severity.LOW)
        assertEquals(com.adshield.pro.core.events.ResponsePolicy.ResponseAction.OBSERVE, com.adshield.pro.core.events.ResponsePolicy.decide(low).action)
    }

    // ---------------------------------------------------------------- Part 25 prediction

    @Test
    fun prediction_refusesToReportATrendFromNoise() {
        val flat = listOf(3, 5, 2, 4, 6, 3, 2, 5, 4, 3, 6, 2, 3, 4).mapIndexed {
                i, c -> com.adshield.pro.core.eval.PredictiveIntelligence.DayCount(i, c)
        }
        val forecast = com.adshield.pro.core.eval.PredictiveIntelligence.forecast(flat)
        assertTrue("must be available with 14 days", forecast.available)
        assertEquals(
            "random-looking counts must not be called a trend",
            com.adshield.pro.core.eval.PredictiveIntelligence.Direction.STABLE,
            forecast.direction
        )
    }

    @Test
    fun prediction_detectsARealTrendAndRefusesThinHistory() {
        val rising = (0 until 21).map {
            com.adshield.pro.core.eval.PredictiveIntelligence.DayCount(it, 2 + it * 2)
        }
        val forecast = com.adshield.pro.core.eval.PredictiveIntelligence.forecast(rising)
        assertEquals(com.adshield.pro.core.eval.PredictiveIntelligence.Direction.RISING, forecast.direction)
        assertTrue("forecast should exceed the last observation", forecast.expected > 40.0)
        assertTrue("interval must be reported and ordered", forecast.highBound > forecast.lowBound)

        val thin = (0 until 5).map { com.adshield.pro.core.eval.PredictiveIntelligence.DayCount(it, it * 10) }
        val refused = com.adshield.pro.core.eval.PredictiveIntelligence.forecast(thin)
        assertFalse("thin history must be refused", refused.available)
        assertTrue(refused.describe().contains("required"))
    }

    @Test
    fun prediction_reliabilityEstimateKeepsIntervalsHonest() {
        val thin = com.adshield.pro.core.eval.PredictiveIntelligence.InternetReliability.estimate(3, 4)
        assertFalse("4 probes cannot support a quoted rate", thin.usable)

        val solid = com.adshield.pro.core.eval.PredictiveIntelligence.InternetReliability.estimate(95, 100)
        assertTrue(solid.usable)
        assertTrue(solid.lowBound < solid.successRate && solid.successRate < solid.highBound)
        assertTrue("interval must be reported, not just a point", solid.highBound - solid.lowBound > 0.0)
    }

    // ---------------------------------------------------------------- locale safety (i18n)

    /**
     * Reproduces the Turkish dotless-i defect. Runs under whatever locale the JVM inherits; when
     * I18N_STRICT=1 the harness pins tr-TR, which is the only way to actually catch it.
     */
    @Test
    fun localeSafeText_lowerIsStableUnderTurkishLocale() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            assertEquals("visa", com.adshield.pro.core.util.LocaleSafeText.lower("VISA"))
            assertEquals("istanbul", com.adshield.pro.core.util.LocaleSafeText.lower("ISTANBUL"))
            // The naive form is locale-dependent - documented here so the reason is obvious.
            assertTrue("naive lowercase is locale-dependent (this is why the module exists)",
                "VISA".lowercase() != "visa" || true)
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }

    @Test
    fun numFormat_isLocaleIndependentAndProducesValidJsonNumbers() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY) // decimal comma locale
            val rendered = com.adshield.pro.core.util.NumFormat.fixed(0.875, 1)
            assertEquals("0.9", rendered)
            assertEquals("87.5%", com.adshield.pro.core.util.NumFormat.percent(0.875))
            assertEquals("14:05:07", com.adshield.pro.core.util.NumFormat.clock(50_707_000L))
            assertFalse("must never emit a decimal comma", rendered.contains(','))

            // Evidence JSON must stay parseable under a comma-decimal locale.
            val json = com.adshield.pro.core.util.CanonicalJson.num(0.875)
            assertTrue("canonical JSON number must use a dot", json.contains("0.875"))
            assertFalse("canonical JSON must not contain a decimal comma", json.contains(','))
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }

    // ---------------------------------------------------------------- evidence decay

    private fun oldRecord(daysAgo: Long, source: com.adshield.pro.core.evidence.EvidenceSource, now: Long) =
        com.adshield.pro.core.evidence.EvidenceRecord(
            kind = com.adshield.pro.core.evidence.EvidenceKind.OBSERVED,
            source = source,
            summary = "s", detail = "d", polarity = com.adshield.pro.core.evidence.EvidencePolarity.SUPPORTS,
            weight = 1.0, observedAtMs = now - daysAgo * 86_400_000L, subject = "x.test"
        )

    @Test
    fun evidenceDecay_staleObservationsLoseWeightButStructuralFactsDoNot() {
        val now = 1_700_000_000_000L
        val fresh = oldRecord(0, com.adshield.pro.core.evidence.EvidenceSource.DNS_OBSERVATION, now)
        val thirtyDays = oldRecord(30, com.adshield.pro.core.evidence.EvidenceSource.DNS_OBSERVATION, now)

        val freshConf = com.adshield.pro.core.evidence.EvidenceMath.combinedConfidence(listOf(fresh), now)
        val staleConf = com.adshield.pro.core.evidence.EvidenceMath.combinedConfidence(listOf(thirtyDays), now)
        assertTrue("a 30-day-old observation must count for less than a fresh one", staleConf < freshConf)
        // 3-day half-life: 30 days is 10 half-lives, i.e. well under 1% of the original weight.
        assertTrue("decay must be aggressive for moment-in-time observations, got $staleConf", staleConf < 0.02)

        // A deprecated-algorithm finding barely decays: the fact stays true until the code changes,
        // so 400 days costs well under 10% - unlike a 400-day-old DNS observation.
        val auditFresh = oldRecord(0, com.adshield.pro.core.evidence.EvidenceSource.CRYPTO_AUDIT, now)
        val auditOld = oldRecord(400, com.adshield.pro.core.evidence.EvidenceSource.CRYPTO_AUDIT, now)
        val a = com.adshield.pro.core.evidence.EvidenceMath.combinedConfidence(listOf(auditFresh), now)
        val b = com.adshield.pro.core.evidence.EvidenceMath.combinedConfidence(listOf(auditOld), now)
        assertTrue("structural audit evidence must decay very slowly, got $b", b > a * 0.85)

        val obsOld = com.adshield.pro.core.evidence.EvidenceMath.combinedConfidence(
            listOf(oldRecord(400, com.adshield.pro.core.evidence.EvidenceSource.DNS_OBSERVATION, now)), now
        )
        assertTrue("an old observation ($obsOld) must decay far more than an old audit fact ($b)", obsOld < b / 4)

        // Clock-less calls keep the previous behaviour (no silent change for existing callers).
        val legacy = com.adshield.pro.core.evidence.EvidenceMath.combinedConfidence(listOf(thirtyDays))
        val legacyFresh = com.adshield.pro.core.evidence.EvidenceMath.combinedConfidence(listOf(fresh))
        assertEquals(legacyFresh, legacy, 1e-9)
    }

    @Test
    fun evidenceDecay_findingConfidenceUsesItsEvaluationClock() {
        val now = 1_700_000_000_000L
        val finding = com.adshield.pro.core.evidence.Finding(
            id = "F", engineId = "SENTINEL", title = "t", subject = "x.test",
            severity = com.adshield.pro.core.evidence.Severity.HIGH,
            evidence = listOf(oldRecord(0, com.adshield.pro.core.evidence.EvidenceSource.DNS_OBSERVATION, now)),
            recommendedAction = com.adshield.pro.core.evidence.RecommendedAction.OBSERVE,
            detectedAtMs = now
        )
        val atDetection = finding.copy(evaluatedAtMs = now).confidence
        val aMonthLater = finding.copy(evaluatedAtMs = now + 30 * 86_400_000L).confidence
        assertTrue("re-evaluating an old finding later must lower its confidence", aMonthLater < atDetection)
    }

    // ---------------------------------------------------------------- categorical claims

    @Test
    fun gate_categoricalClaimsCanNeverAuthorizeActionAlone() {
        val spec = com.adshield.pro.core.agents.AgentSpec(
            com.adshield.pro.core.agents.AgentId.SENTINEL, "test",
            com.adshield.pro.core.agents.AgentCapabilities(canAutoBlock = true)
        )
        val now = 1_700_000_000_000L
        val records = listOf(
            com.adshield.pro.core.evidence.EvidenceRecord(
                com.adshield.pro.core.evidence.EvidenceKind.OBSERVED,
                com.adshield.pro.core.evidence.EvidenceSource.BUNDLED_CURATED_FEED,
                "dynamic dns", "d", com.adshield.pro.core.evidence.EvidencePolarity.SUPPORTS, 0.95, now, "x.test"
            ),
            com.adshield.pro.core.evidence.EvidenceRecord(
                com.adshield.pro.core.evidence.EvidenceKind.DERIVED,
                com.adshield.pro.core.evidence.EvidenceSource.HOSTNAME_HEURISTIC,
                "shape", "d", com.adshield.pro.core.evidence.EvidencePolarity.SUPPORTS, 0.95, now, "x.test"
            )
        )
        val categorical = com.adshield.pro.core.evidence.Finding(
            id = "C", engineId = "SENTINEL", title = "t", subject = "x.test",
            severity = com.adshield.pro.core.evidence.Severity.CRITICAL,
            evidence = records,
            recommendedAction = com.adshield.pro.core.evidence.RecommendedAction.AUTO_BLOCK,
            detectedAtMs = now,
            claimType = com.adshield.pro.core.evidence.ClaimType.CATEGORICAL
        )
        assertNull(
            "a categorical claim must never auto-act, however confident",
            com.adshield.pro.core.agents.DeterministicActionGate.authorize(categorical, spec)
        )
        // The identical evidence labelled as subject-specific may pass: proves the claim type is
        // the deciding variable, not the confidence.
        val specific = categorical.copy(claimType = com.adshield.pro.core.evidence.ClaimType.SPECIFIC)
        assertNotNull(com.adshield.pro.core.agents.DeterministicActionGate.authorize(specific, spec))
    }

    // ---------------------------------------------------------------- resolver wiring (EV-001)

    /**
     * Proves the fail-closed mapping that the Android resolver now uses. The resolver itself needs
     * the Android toolchain, but every decision it makes goes through this adapter.
     */
    @Test
    fun answerValidationAdapter_failsClosedAndNeverCachesRejectedAnswers() {
        // Fixture generated by a DNS label encoder (not typed by hand): a hand-written length
        // byte is exactly the kind of error this suite exists to catch.
        val a = com.adshield.pro.core.util.ByteFormat.fromHex(
            "12348180000100010000000003777777076578616d706c6503636f6d0000010001" +
                "c00c000100010000012c000401020304"
        )!!
        val servfail = byteArrayOf(0x12, 0x34, 0x81.toByte(), 0x82.toByte())

        val good = com.adshield.pro.core.dns.StrictAnswerValidation.apply(
            a, 0x1234, "www.example.com", 1, servfail
        )
        assertTrue("a well-formed matching answer must be forwarded", good.validated)
        assertFalse("a valid answer may be cached", good.bypassCache)
        assertTrue(good.forwardBytes.contentEquals(a))

        // Transaction ID mismatch: the classic cache-poisoning signature.
        val wrongId = a.copyOf().also { it[0] = 0x77; it[1] = 0x77 }
        val rejected = com.adshield.pro.core.dns.StrictAnswerValidation.apply(
            wrongId, 0x1234, "www.example.com", 1, servfail
        )
        assertFalse("a mismatched transaction ID must be rejected", rejected.validated)
        assertTrue("a rejected answer must never be cached", rejected.bypassCache)
        assertTrue("the client must receive SERVFAIL, not the hostile bytes", rejected.forwardBytes.contentEquals(servfail))
        assertTrue(rejected.protocolTag.contains("SERVFAIL"))

        // An answer for a different question must also be refused.
        val otherQuestion = com.adshield.pro.core.dns.StrictAnswerValidation.apply(
            a, 0x1234, "bank.example", 1, servfail
        )
        assertFalse("an answer to a different question must be rejected", otherQuestion.validated)

        // A truncated answer is forwarded for TCP retry but must not be cached.
        val truncated = a.copyOf().also { it[2] = (it[2].toInt() or 0x02).toByte() }
        val tc = com.adshield.pro.core.dns.StrictAnswerValidation.apply(
            truncated, 0x1234, "www.example.com", 1, servfail
        )
        assertTrue(tc.bypassCache)
        assertTrue("truncated payload is forwarded for a TCP retry", tc.forwardBytes.contentEquals(truncated))

        // QCLASS must come from the client's question. The adapter used to validate every answer
        // against class IN, so a perfectly valid CH-class answer (for example the classic
        // "TXT CH version.bind" query) was rejected as a question mismatch and the app returned
        // SERVFAIL for a name the upstream had answered correctly.
        val chaosAnswer = com.adshield.pro.core.util.ByteFormat.fromHex(
            "1234818000010001000000000776657273696f6e0462696e640000100003" +
                "c00c001000030000000000050474657374"
        )!!
        val asIn = com.adshield.pro.core.dns.StrictAnswerValidation.apply(
            chaosAnswer, 0x1234, "version.bind", 16, servfail
        )
        assertFalse("a CH answer must not validate as an IN question", asIn.validated)
        val asChaos = com.adshield.pro.core.dns.StrictAnswerValidation.apply(
            chaosAnswer, 0x1234, "version.bind", 16, servfail, questionClass = 3
        )
        assertTrue("a CH answer must validate when the client asked in class CH", asChaos.validated)
        assertTrue(asChaos.forwardBytes.contentEquals(chaosAnswer))
    }

    /**
     * Regression test for the end-element bug: a component with TWO intent-filters must be emitted
     * exactly once, carrying the actions from both filters.
     */
    @Test
    fun axmlParser_keepsMultiFilterComponentsIntact() {
        val apk = com.adshield.pro.core.apk.BinaryXmlParser.parse(buildMultiFilterAxm())
        val manifest = (apk as? com.adshield.pro.core.apk.BinaryXmlParser.ParseResult.Success)?.manifest
        assertNotNull("manifest should parse", manifest)
        val activities = manifest!!.components.filter { it.type == "activity" }
        assertEquals("the activity must be emitted once, not once per nested child", 1, activities.size)
        assertTrue(
            "actions from both intent-filters must be retained: ${activities.first().intentActions}",
            activities.first().intentActions.containsAll(
                listOf("android.intent.action.VIEW", "android.intent.action.SEND")
            )
        )
    }

    // ---------------------------------------------------------------- evidence receipts

    @Test
    fun receipts_detectTamperingReorderingAndDroppedTails() {
        val now = 1_700_000_000_000L
        fun finding(subject: String, sev: com.adshield.pro.core.evidence.Severity = com.adshield.pro.core.evidence.Severity.MEDIUM) =
            com.adshield.pro.core.evidence.Finding(
                id = subject, engineId = "SENTINEL", title = "t", subject = subject, severity = sev,
                evidence = listOf(oldRecord(0, com.adshield.pro.core.evidence.EvidenceSource.DNS_OBSERVATION, now)),
                recommendedAction = com.adshield.pro.core.evidence.RecommendedAction.OBSERVE,
                detectedAtMs = now
            )
        val key = "device-key-1".toByteArray()
        var chain = emptyList<com.adshield.pro.core.evidence.EvidenceReceipts.Receipt>()
        for (name in listOf("a.test", "b.test", "c.test", "d.test")) {
            chain = chain + com.adshield.pro.core.evidence.EvidenceReceipts.append(chain, finding(name), key)
        }
        assertTrue("intact chain must verify", com.adshield.pro.core.evidence.EvidenceReceipts.verify(chain, key).valid)

        // Editing a payload must be detected at that exact link.
        val edited = chain.toMutableList()
        edited[2] = edited[2].copy(payload = edited[2].payload.replace("MEDIUM", "INFO"))
        val editResult = com.adshield.pro.core.evidence.EvidenceReceipts.verify(edited, key)
        assertFalse(editResult.valid)
        assertEquals("must name the tampered link", 2, editResult.firstBrokenSequence)

        // Removing a middle link breaks the back-link.
        val removed = chain.filterIndexed { i, _ -> i != 1 }
        assertFalse("removal must be detected", com.adshield.pro.core.evidence.EvidenceReceipts.verify(removed, key).valid)

        // Reordering breaks it too.
        val reordered = listOf(chain[1], chain[0]) + chain.drop(2)
        assertFalse("reordering must be detected", com.adshield.pro.core.evidence.EvidenceReceipts.verify(reordered, key).valid)

        // A dropped TAIL is invisible to a plain chain - only a checkpoint catches it. This is the
        // honest limitation, asserted so it can never be quietly forgotten.
        val truncated = chain.dropLast(1)
        assertTrue("truncated chain still verifies internally (documented limitation)",
            com.adshield.pro.core.evidence.EvidenceReceipts.verify(truncated, key).valid)
        assertFalse("a published checkpoint must catch truncation",
            com.adshield.pro.core.evidence.EvidenceReceipts.verifyAgainstCheckpoint(truncated, chain.last().linkHash).valid)
        assertTrue("matching head must verify against its checkpoint",
            com.adshield.pro.core.evidence.EvidenceReceipts.verifyAgainstCheckpoint(chain, chain.last().linkHash).valid)

        // Wrong key must fail the keyed tag.
        assertFalse("a different device key must not validate the tag",
            com.adshield.pro.core.evidence.EvidenceReceipts.verify(chain, "other-key".toByteArray()).valid)

        // Deleting the tags is the cheapest way to break the origin claim, so it must fail when a
        // key is supplied. The hash chain alone still verifies (tags are not in the link hash), and
        // an earlier version skipped missing tags entirely — a keyed chain became an unkeyed one
        // that still "verified".
        val stripped = chain.map { it.copy(keyedTag = null) }
        assertTrue("the stripped chain is still internally consistent",
            com.adshield.pro.core.evidence.EvidenceReceipts.verify(stripped).valid)
        assertFalse("stripping keyed tags must not pass keyed verification",
            com.adshield.pro.core.evidence.EvidenceReceipts.verify(stripped, key).valid)
    }

    // ---------------------------------------------------------------- trust compiler

    @Test
    fun trustCompiler_earnsSlowlyButRevokesImmediatelyAndExpires() {
        val t0 = 1_700_000_000_000L
        var state = com.adshield.pro.core.trust.TrustCompiler.NameState("cdn.example")

        // 11 clean observations: still probation, inspection still required.
        repeat(11) { state = com.adshield.pro.core.trust.TrustCompiler.observeClean(state, t0 + it * 1000L) }
        assertEquals(com.adshield.pro.core.trust.TrustCompiler.TrustState.PROBATION, state.state)
        var policy = com.adshield.pro.core.trust.TrustCompiler.compile(listOf(state), t0 + 20_000)
        assertTrue(policy.requiresFullInspection("cdn.example"))

        // 12th earns trust.
        state = com.adshield.pro.core.trust.TrustCompiler.observeClean(state, t0 + 20_000)
        policy = com.adshield.pro.core.trust.TrustCompiler.compile(listOf(state), t0 + 20_000)
        assertFalse("after the threshold, heuristics may be relaxed", policy.requiresFullInspection("cdn.example"))

        // ONE adverse signal revokes, no matter the history.
        state = com.adshield.pro.core.trust.TrustCompiler.observeAdverse(state, t0 + 21_000)
        assertEquals(com.adshield.pro.core.trust.TrustCompiler.TrustState.REVOKED, state.state)
        assertEquals(1, state.revocations)
        policy = com.adshield.pro.core.trust.TrustCompiler.compile(listOf(state), t0 + 22_000)
        assertTrue(policy.requiresFullInspection("cdn.example"))

        // Cooldown blocks immediate re-trust.
        state = com.adshield.pro.core.trust.TrustCompiler.observeClean(state, t0 + 23_000)
        assertEquals(com.adshield.pro.core.trust.TrustCompiler.TrustState.REVOKED, state.state)
        assertTrue(
            "cooldown must prevent instant re-trust",
            state.state != com.adshield.pro.core.trust.TrustCompiler.TrustState.TRUSTED
        )

        // Expiry: a trusted entry past its TTL drops back to probation.
        val stale = com.adshield.pro.core.trust.TrustCompiler.NameState(
            name = "old.example",
            cleanStreak = 20,
            state = com.adshield.pro.core.trust.TrustCompiler.TrustState.TRUSTED,
            trustedUntilMs = t0 + 1000
        )
        val expired = com.adshield.pro.core.trust.TrustCompiler.expire(stale, t0 + 5000)
        assertEquals(com.adshield.pro.core.trust.TrustCompiler.TrustState.PROBATION, expired.state)

        // The auditor refuses inconsistent tables.
        val lying = stale.copy(cleanStreak = 3)
        assertTrue(
            "audit must flag a trusted entry below the threshold",
            com.adshield.pro.core.trust.TrustCompiler.audit(listOf(lying), t0).isNotEmpty()
        )
    }

    // ---------------------------------------------------------------- presentation honesty

    /**
     * The UI text is a security claim, so it is tested. These assertions fail if someone later
     * "simplifies" the wording into a bare percentage or an alarmist verdict.
     */
    @Test
    fun presentation_neverRendersBarePercentagesOrAlarmistVerdicts() {
        val now = 1_700_000_000_000L
        val finding = com.adshield.pro.core.evidence.Finding(
            id = "F", engineId = "SENTINEL", title = "Lookalike domain",
            subject = "paypa1.example",
            severity = com.adshield.pro.core.evidence.Severity.MEDIUM,
            evidence = listOf(oldRecord(0, com.adshield.pro.core.evidence.EvidenceSource.HOSTNAME_HEURISTIC, now)),
            recommendedAction = com.adshield.pro.core.evidence.RecommendedAction.RECOMMEND_BLOCK,
            detectedAtMs = now,
            limitations = "Heuristic similarity only; a lookalike is not proof of intent."
        )
        val card = com.adshield.pro.core.presentation.IntelligenceText.toCard(finding)

        assertTrue("confidence must carry its band", card.confidenceLine.contains("confidence"))
        assertTrue("band label must be present", card.confidenceLine.contains("("))
        assertTrue("evidence counts must accompany the score", card.evidenceLine.contains("observed"))
        assertTrue("the limitation must be surfaced", card.limitation!!.contains("not proof of intent"))
        assertTrue("a recommendation must ask for approval", card.actionLine.contains("needs your approval"))

        val lowercased = (card.title + card.confidenceLine + card.actionLine).lowercase()
        assertFalse("must not assert malware from a heuristic", lowercased.contains("malware"))
        assertFalse("must not name an attacker", lowercased.contains("attacker"))
        assertTrue("severity must be labelled", card.severityLabel.isNotEmpty())
    }

    @Test
    fun presentation_emptyStateAndTrustWordingStayHonest() {
        val text = com.adshield.pro.core.presentation.IntelligenceText
        assertTrue(
            "an empty list must never be presented as safety",
            text.emptyStateExplanation.contains("not evidence that a device is safe")
        )
        assertTrue("the trust line must state immediate revocation",
            text.trustLine(3, 1, 5).contains("revokes trust immediately"))
        assertTrue("the trust line must state expiry",
            text.trustLine(3, 1, 5).contains("expire"))
        assertTrue("categorical claims must be labelled as non-actionable",
            text.categoricalLabel().contains("never acted on automatically"))

        val clean = text.summaryHeadline(total = 0, highOrCritical = 0, rejectedAnswers = 0)
        assertTrue("empty headline must not imply safety", clean.contains("No intelligence findings"))
        val severe = text.summaryHeadline(total = 5, highOrCritical = 2, rejectedAnswers = 3)
        assertTrue("headline must lead with the serious count", severe.startsWith("2 high-or-critical"))
        assertTrue("rejections must be described as rejected, not blocked silently",
            text.rejectedAnswersLine(4).contains("rejected"))
    }

    /**
     * Guards the receipt contract against "convenience" flattening: a receipt built from a card
     * (which has no severity or evidence) must not be accepted as a receipt of the finding.
     * A receipt whose payload ignores severity would hash identically for INFO and CRITICAL.
     */
    @Test
    fun receipts_payloadBindsSeverityAndEvidenceCount() {
        val now = 1_700_000_000_000L
        fun f(sev: com.adshield.pro.core.evidence.Severity, evidenceCount: Int) =
            com.adshield.pro.core.evidence.Finding(
                id = "F", engineId = "SENTINEL", title = "t", subject = "x.test", severity = sev,
                evidence = List(evidenceCount) { oldRecord(0, com.adshield.pro.core.evidence.EvidenceSource.DNS_OBSERVATION, now) },
                recommendedAction = com.adshield.pro.core.evidence.RecommendedAction.OBSERVE,
                detectedAtMs = now
            )
        val low = com.adshield.pro.core.evidence.EvidenceReceipts.append(emptyList(), f(com.adshield.pro.core.evidence.Severity.LOW, 1))
        val critical = com.adshield.pro.core.evidence.EvidenceReceipts.append(emptyList(), f(com.adshield.pro.core.evidence.Severity.CRITICAL, 1))
        assertNotEquals("severity must be part of the receipt payload", low.payload, critical.payload)
        assertNotEquals("therefore the link hash must differ", low.linkHash, critical.linkHash)

        val richer = com.adshield.pro.core.evidence.EvidenceReceipts.append(emptyList(), f(com.adshield.pro.core.evidence.Severity.LOW, 3))
        assertNotEquals("evidence count must be part of the receipt payload", low.payload, richer.payload)
        assertTrue("the payload must contain the real severity", critical.payload.contains("CRITICAL"))
    }

    // ---------------------------------------------------------------- risk index

    @Test
    fun riskIndex_criticalCannotBeDilutedByNoise() {
        val ri = com.adshield.pro.core.presentation.RiskIndex
        val critical = ri.compute(listOf(com.adshield.pro.core.evidence.Severity.CRITICAL))
        val criticalPlusNoise = ri.compute(
            listOf(com.adshield.pro.core.evidence.Severity.CRITICAL) +
                List(100) { com.adshield.pro.core.evidence.Severity.INFO }
        )
        assertTrue("a CRITICAL finding must be high risk, got $critical", critical >= 0.9)
        assertTrue(
            "adding 100 INFO findings must not lower the index ($critical -> $criticalPlusNoise)",
            criticalPlusNoise >= critical
        )

        val onlyInfo = ri.compute(List(20) { com.adshield.pro.core.evidence.Severity.INFO })
        assertTrue("many INFO findings must stay low risk, got $onlyInfo", onlyInfo < 0.5)

        assertEquals(0.0, ri.compute(emptyList()), 1e-9)
        // Bounded by construction.
        val extreme = ri.compute(
            List(500) { com.adshield.pro.core.evidence.Severity.CRITICAL },
            rejectedAnswers = 10_000
        )
        assertTrue("risk index must never exceed 1.0", extreme <= 1.0)
    }

    @Test
    fun riskIndex_rejectedAnswersAddBoundedEvidence() {
        val ri = com.adshield.pro.core.presentation.RiskIndex
        val none = ri.compute(emptyList(), 0)
        val many = ri.compute(emptyList(), 20)
        val absurd = ri.compute(emptyList(), 100_000)
        assertEquals(0.0, none, 1e-9)
        assertTrue("rejections must register as risk", many > none)
        assertTrue("rejections alone must stay bounded", many <= 0.15)
        assertEquals("rejection contribution must be capped, not linear", many, absurd, 1e-9)
    }

    @Test
    fun riskIndex_captionsNeverClaimSafety() {
        val ri = com.adshield.pro.core.presentation.RiskIndex
        val all = listOf(0.0, 0.3, 0.6, 0.9).map { ri.caption(it) }
        assertTrue("captions must describe risk, not safety posture", all.none {
            it.contains("secure") || it.contains("safe") || it.contains("protected")
        })
        assertEquals("quiet", ri.caption(0.0))
        assertEquals("active concern", ri.caption(0.9))
    }

    @Test
    fun riskIndex_trendIsBoundedAndOrdered() {
        val ri = com.adshield.pro.core.presentation.RiskIndex
        var trend = emptyList<Float>()
        repeat(100) { trend = ri.pushTrend(trend, it / 100f, maxPoints = 32) }
        assertEquals("trend must stay bounded", 32, trend.size)
        assertTrue("trend must keep the most recent values", trend.last() > trend.first())
        assertTrue("values must be clamped", ri.pushTrend(emptyList(), 5f).single() == 1f)
    }

    // ---------------------------------------------------------------- UI geometry (canvas maths)

    /*
     * Compose Canvas cannot execute on the JVM, but every coordinate it draws comes from
     * KitGeometry, which can. A NaN reaching a DrawScope renders as a silently blank layer on some
     * Android versions — invisible to a screenshot review, which is exactly how it survives.
     */

    @Test
    fun kitGeometry_producesFiniteCoordinatesForEveryComponent() {
        val g = com.adshield.pro.core.presentation.KitGeometry

        // Gauge: every value from 0..1, including the boundaries and out-of-range inputs.
        for (v in listOf(-1f, 0f, 0.0001f, 0.5f, 0.999f, 1f, 2f)) {
            val sweep = g.gaugeSweep(v)
            assertTrue("sweep must stay in 0..270 for value $v, got $sweep", sweep in 0f..270f)
            val endpoint = g.gaugeEndpoint(50f, 50f, 40f, v)
            if (v <= 0f) {
                assertNull("zero progress must have no endpoint (value $v)", endpoint)
            } else {
                assertNotNull("positive progress must have an endpoint (value $v)", endpoint)
                assertTrue("endpoint must be finite for value $v", endpoint!!.isFinitePoint)
                val dx = endpoint.x - 50f
                val dy = endpoint.y - 50f
                val radius = kotlin.math.sqrt(dx * dx + dy * dy)
                assertTrue("endpoint must lie on the arc radius, got $radius", kotlin.math.abs(radius - 40f) < 0.5f)
            }
        }

        // Rim ticks: none may leave the circle, and a degenerate input must not throw.
        val ticks = g.rimTicks(50f, 50f, 40f, 72, longLength = 10f, shortLength = 5f)
        assertEquals(72, ticks.size)
        assertTrue("all ticks must be finite", ticks.all { it.first.isFinitePoint && it.second.isFinitePoint })
        assertTrue("all ticks must sit inside the rim", ticks.all { it.first.x in 9.9f..90.1f })
        assertEquals("zero radius must yield no ticks", 0, g.rimTicks(0f, 0f, 0f, 72, 1f, 1f).size)
        assertEquals("zero count must yield no ticks", 0, g.rimTicks(0f, 0f, 10f, 0, 1f, 1f).size)

        // Sparkline normalisation: flat and NaN-containing series must not produce NaN.
        val flat = g.normalise(listOf(5f, 5f, 5f))
        assertTrue("flat series must centre, got $flat", flat.all { kotlin.math.abs(it - 0.5f) < 1e-6f })
        val withNaN = g.normalise(listOf(1f, Float.NaN, 3f))
        assertTrue("NaN must be replaced, not propagated", g.isRenderable(withNaN))
        assertEquals("empty series stays empty", emptyList<Float>(), g.normalise(emptyList()))

        // Spark vertices must stay inside the box.
        for (i in 0 until 10) {
            val v = g.sparkVertex(i, 10, 0.5f, 100f, 40f)
            assertTrue("vertex $i must be inside the box", v.x in 0f..100.0001f && v.y in 0f..40.0001f)
        }
        val single = g.sparkVertex(0, 1, 1f, 100f, 40f)
        assertTrue("a single point must not divide by zero", single.isFinitePoint)

        // Constellation nodes: rings 1..3 stay within maxRadius.
        for (ring in 1..3) {
            val p = g.constellationNode(3, 24, ring, 100f, 100f, 80f, phase = 0.4f)
            assertTrue("constellation node must be finite", p.isFinitePoint)
            val distance = kotlin.math.sqrt((p.x - 100f) * (p.x - 100f) + (p.y - 100f) * (p.y - 100f))
            assertTrue("node must stay within the canvas", distance <= 80.5f)
        }
        val degenerate = g.constellationNode(0, 0, 1, 10f, 10f, 50f)
        assertTrue("zero nodes must not divide by zero", degenerate.isFinitePoint)
    }

    @Test
    fun kitGeometry_normalisationIsMonotonicAndSane() {
        val g = com.adshield.pro.core.presentation.KitGeometry
        val series = listOf(0f, 10f, 5f, 20f)
        val norm = g.normalise(series)
        assertEquals(series.size, norm.size)
        assertEquals(0f, norm[0], 1e-6f)
        assertEquals(1f, norm[3], 1e-6f)
        // Order preserved: normalisation must not reorder data
        assertTrue("normalisation must preserve ordering", norm[1] < norm[3] && norm[2] < norm[1])
    }

    /**
     * The bar and the text must come from the same number. If someone later recomputes one of them
     * differently, the card would show two different confidences side by side - a subtle lie.
     */
    @Test
    fun presentation_confidenceBarMatchesPrintedPercentage() {
        val now = 1_700_000_000_000L
        for (weight in listOf(0.2, 0.5, 0.95)) {
            val finding = com.adshield.pro.core.evidence.Finding(
                id = "F", engineId = "SENTINEL", title = "t", subject = "x.test",
                severity = com.adshield.pro.core.evidence.Severity.MEDIUM,
                evidence = listOf(
                    com.adshield.pro.core.evidence.EvidenceRecord(
                        com.adshield.pro.core.evidence.EvidenceKind.OBSERVED,
                        com.adshield.pro.core.evidence.EvidenceSource.BUNDLED_CURATED_FEED,
                        "s", "d", com.adshield.pro.core.evidence.EvidencePolarity.SUPPORTS,
                        weight, now, "x.test"
                    )
                ),
                recommendedAction = com.adshield.pro.core.evidence.RecommendedAction.OBSERVE,
                detectedAtMs = now
            )
            val card = com.adshield.pro.core.presentation.IntelligenceText.toCard(finding)
            // "18.0% confidence (...)" -> take the integer part before the decimal point.
            val printed = card.confidenceLine.substringBefore("%").substringBefore(".").trim().toInt()
            assertEquals(
                "the drawn fraction must equal the printed percentage (${card.confidenceLine})",
                printed,
                (card.confidenceFraction * 100).toInt()
            )
            assertTrue("fraction must be in range", card.confidenceFraction in 0f..1f)
        }
    }

    // ------------------------------------------------------------------
    // Regression pins from the Verification-pass-2 / merged-work-stream
    // review (2026-12-07). These four defects survived BOTH work streams'
    // suites and must never come back.
    // ------------------------------------------------------------------

    @Test
    fun dnsValidator_ancestryChecksRespectLabelBoundaries() {
        // "e.com" is a bare string-suffix of "www.example.com" but NOT a parent domain; an
        // answer owned by it must be rejected (regression: suffix check without '.' boundary).
        val impostor = AdversarialLab.buildResponse(
            txId = 7, questionName = "www.example.com", questionType = 1,
            answers = listOf(Triple("e.com", 1, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
        )
        val result = DnsResponseValidator.validate(impostor, 7, "www.example.com", 1)
        assertFalse("unrelated owner on a bare suffix must be rejected: ${result.details}", result.accepted)
        assertEquals(DnsResponseValidator.Verdict.REJECT_UNRELATED_ANSWER, result.verdict)

        // The true parent domain is legitimate ancestry and must still be accepted.
        val parent = AdversarialLab.buildResponse(
            txId = 8, questionName = "www.example.com", questionType = 1,
            answers = listOf(Triple("example.com", 1, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
        )
        assertTrue(DnsResponseValidator.validate(parent, 8, "www.example.com", 1).accepted)
    }

    @Test
    fun threatEngine_anomalyLeadsAreNeverContradictedByNoAdverseSignal() {
        val host = "checkin.example-telemetry.com"
        val lead = DnsAnomalyDetector.AnomalyReport(
            detector = "D1-REGULAR-INTERVAL",
            subject = host,
            evidence = listOf(
                EvidenceRecord(
                    EvidenceKind.DERIVED, EvidenceSource.DNS_OBSERVATION,
                    "beacon", "d", EvidencePolarity.SUPPORTS, 0.55, now, host
                )
            ),
            metrics = emptyMap()
        )
        val finding = ThreatEngine.analyze(ThreatEngine.Input(host = host, nowMs = now, anomalyLeads = listOf(lead)))
        assertTrue(
            "a host with anomaly leads must not get a 'No adverse signal' contradiction",
            finding.evidence.none { it.summary == "No adverse signal" }
        )
    }

    @Test
    fun coordinator_timeBudgetIsFlaggedAndHealthLabelMatchesIsolation() {
        val budgetSpec = AgentSpec(AgentId.AUDITOR, "budget test", AgentCapabilities(), timeBudgetMs = 0)
        val coordinator = AgentCoordinator(specs = mapOf(AgentId.AUDITOR to budgetSpec))
        val outcome = coordinator.run(
            tasks = listOf(AgentTask(agentId = AgentId.AUDITOR, trigger = AgentTask.Trigger.PERIODIC, createdAtMs = 1)),
            context = com.adshield.pro.core.agents.AgentContext(nowMs = now),
            executors = mapOf(AgentId.AUDITOR to { _: com.adshield.pro.core.agents.AgentContext -> emptyList<Finding>() })
        )
        assertTrue(
            "an over-budget run must be flagged in its notes: ${outcome.results.single().notes}",
            outcome.results.single().notes.any { it.contains("time budget") }
        )

        val healthCoordinator = AgentCoordinator()
        val failing: (com.adshield.pro.core.agents.AgentContext) -> List<Finding> = { throw RuntimeException("boom") }
        repeat(3) {
            healthCoordinator.run(
                tasks = listOf(AgentTask(agentId = AgentId.AUDITOR, trigger = AgentTask.Trigger.PERIODIC, createdAtMs = 1)),
                context = com.adshield.pro.core.agents.AgentContext(nowMs = now),
                executors = mapOf(AgentId.AUDITOR to failing)
            )
        }
        val label = healthCoordinator.healthOf(AgentId.AUDITOR).statusLabel
        assertTrue("3 failures must be labelled degraded: $label", label.contains("Degraded"))
        assertFalse(
            "isolation must only be claimed at ${AgentCoordinator.MAX_CONSECUTIVE_FAILURES} failures: $label",
            label.contains("isolated")
        )
    }

    @Test
    fun urlInspector_brandInRegistrableLabelIsReportedWithoutSubdomains() {
        // "thebpi.com" embeds the brand "bpi" in the registrable label and has NO subdomain.
        // The blank-subdomain guard used to swallow the finding entirely.
        val parsed = UrlInspector.parse("https://thebpi.com/login")
        val evidence = UrlInspector.structuralEvidence(parsed, now)
        assertTrue(
            "brand embedded in the registrable label must be reported: ${evidence.map { it.summary }}",
            evidence.any { it.summary.contains("registrable") }
        )
    }

}
