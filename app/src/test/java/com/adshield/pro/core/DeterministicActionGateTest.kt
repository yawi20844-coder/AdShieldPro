package com.adshield.pro.core

import com.adshield.pro.core.agents.AgentCapabilities
import com.adshield.pro.core.agents.AgentId
import com.adshield.pro.core.agents.AgentSpec
import com.adshield.pro.core.agents.DeterministicActionGate
import com.adshield.pro.core.evidence.ClaimType
import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource
import com.adshield.pro.core.evidence.Finding
import com.adshield.pro.core.evidence.RecommendedAction
import com.adshield.pro.core.evidence.Severity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the deterministic gate that turns an agent recommendation into an
 * automatic action.
 *
 * Defect pinned: the contract says an auto action requires "at least two INDEPENDENT
 * OBSERVED/DERIVED evidence records". The code counted records, not sources, so a single feed
 * that listed a domain twice satisfied it - measured: support=2, gate passed, auto-block
 * authorized from one source family. Repeating yourself is not corroboration.
 *
 * Everything else in this gate is also pinned here, because it is the last checkpoint before the
 * platform acts without a human: capability, action type, claim type, confidence band, and the
 * contradiction budget.
 */
class DeterministicActionGateTest {

    private val sentinel = AgentSpec(
        id = AgentId.SENTINEL,
        description = "test",
        capabilities = AgentCapabilities(canReadDnsMetadata = true, canAutoBlock = true)
    )

    private fun record(
        source: EvidenceSource,
        polarity: EvidencePolarity = EvidencePolarity.SUPPORTS,
        kind: EvidenceKind = EvidenceKind.OBSERVED,
        weight: Double = 0.9,
        summary: String = "signal"
    ) = EvidenceRecord(kind, source, summary, "detail", polarity, weight, 0L, "x.example")

    private fun finding(
        evidence: List<EvidenceRecord>,
        action: RecommendedAction = RecommendedAction.AUTO_BLOCK,
        claim: ClaimType = ClaimType.SPECIFIC
    ) = Finding(
        id = "f1", engineId = "SENTINEL", title = "t", subject = "x.example",
        severity = Severity.CRITICAL, evidence = evidence,
        recommendedAction = action, detectedAtMs = 0L, claimType = claim
    )

    @Test
    fun oneSourceRepeatingItselfDoesNotAuthorizeAnAutoBlock() {
        val sameFeed = listOf(
            record(EvidenceSource.BUNDLED_CURATED_FEED, summary = "listed as phishing"),
            record(EvidenceSource.BUNDLED_CURATED_FEED, summary = "listed as phishing (second entry)")
        )
        assertNull(
            "a feed listing a domain twice is still one claim",
            DeterministicActionGate.authorize(finding(sameFeed), sentinel)
        )
    }

    @Test
    fun twoIndependentSourcesDoAuthorize() {
        val independent = listOf(
            record(EvidenceSource.BUNDLED_CURATED_FEED, summary = "listed as phishing"),
            record(EvidenceSource.URL_STRUCTURE_HEURISTIC, summary = "credentials in URL")
        )
        val authorized = DeterministicActionGate.authorize(finding(independent), sentinel)
        assertNotNull("feed + independent structure signal may act", authorized)
        assertTrue(
            "the reason must name the independent sources so the decision is auditable",
            authorized!!.reason.contains("independentSources=2")
        )
    }

    @Test
    fun anAgentWithoutTheCapabilityCanNeverAct() {
        val limited = AgentSpec(AgentId.PHANTOM, "test", AgentCapabilities(canReadPackages = true))
        assertNull(
            DeterministicActionGate.authorize(
                finding(listOf(
                    record(EvidenceSource.BUNDLED_CURATED_FEED),
                    record(EvidenceSource.URL_STRUCTURE_HEURISTIC)
                )),
                limited
            )
        )
    }

    @Test
    fun anAgentCannotEscalateARecommendationIntoAnAction() {
        val recommendOnly = finding(
            listOf(
                record(EvidenceSource.BUNDLED_CURATED_FEED),
                record(EvidenceSource.URL_STRUCTURE_HEURISTIC)
            ),
            action = RecommendedAction.RECOMMEND_BLOCK
        )
        assertNull(
            "only AUTO_BLOCK findings may pass the gate",
            DeterministicActionGate.authorize(recommendOnly, sentinel)
        )
    }

    @Test
    fun aCategoricalClaimNeverAuthorizesAnAction() {
        val categorical = finding(
            listOf(
                record(EvidenceSource.BUNDLED_CURATED_FEED),
                record(EvidenceSource.URL_STRUCTURE_HEURISTIC)
            ),
            claim = ClaimType.CATEGORICAL
        )
        assertNull(
            "'this is a dynamic-DNS name' is true of thousands of sites",
            DeterministicActionGate.authorize(categorical, sentinel)
        )
    }

    @Test
    fun contradictingEvidenceBlocksTheAction() {
        val contradicted = listOf(
            record(EvidenceSource.BUNDLED_CURATED_FEED),
            record(EvidenceSource.URL_STRUCTURE_HEURISTIC),
            record(EvidenceSource.USER_MAINTAINED_LIST, polarity = EvidencePolarity.CONTRADICTS, summary = "allowlisted")
        )
        assertNull(
            "a user allowlist must not be overridden by the gate",
            DeterministicActionGate.authorize(finding(contradicted), sentinel)
        )
    }

    @Test
    fun aHypothesisAloneIsNotCountedAsAnIndependentSource() {
        val hypothesisOnly = listOf(
            record(EvidenceSource.HOSTNAME_HEURISTIC, kind = EvidenceKind.HYPOTHESIS),
            record(EvidenceSource.HOSTNAME_HEURISTIC, kind = EvidenceKind.HYPOTHESIS)
        )
        assertNull(
            "hypotheses justify investigation, not action",
            DeterministicActionGate.authorize(finding(hypothesisOnly), sentinel)
        )
    }

    @Test
    fun lowConfidenceNeverReachesTheGate() {
        val weak = listOf(
            record(EvidenceSource.URL_STRUCTURE_HEURISTIC, weight = 0.2, summary = "plaintext http"),
            record(EvidenceSource.URL_STRUCTURE_HEURISTIC, weight = 0.2, summary = "long url")
        )
        assertNull(
            "two weak signals from one source do not clear the band",
            DeterministicActionGate.authorize(finding(weak), sentinel)
        )
    }

    @Test
    fun noEvidenceMeansNoAction() {
        assertNull(DeterministicActionGate.authorize(finding(emptyList()), sentinel))
    }
}
