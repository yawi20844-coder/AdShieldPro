package com.adshield.pro.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import com.adshield.pro.core.presentation.IntelligenceText
import com.adshield.pro.ui.components.AnimatedCount
import com.adshield.pro.ui.components.BarMeter
import com.adshield.pro.ui.components.ConstellationNode
import com.adshield.pro.ui.components.ConicHalo
import com.adshield.pro.ui.components.MetricReadout
import com.adshield.pro.ui.components.RiskGauge
import com.adshield.pro.ui.components.ScanLinePanel
import com.adshield.pro.ui.components.SegmentedBar
import com.adshield.pro.ui.components.Sparkline
import com.adshield.pro.ui.components.StatusPill
import com.adshield.pro.ui.components.ThreatConstellation
import com.adshield.pro.ui.components.constellationNote
import com.adshield.pro.ui.components.riskTint
import com.adshield.pro.ui.theme.TextPrimaryDark
import com.adshield.pro.ui.theme.AlertRed
import com.adshield.pro.ui.theme.CyberCyan
import com.adshield.pro.ui.theme.EmeraldGlow
import com.adshield.pro.ui.theme.EmeraldPrimary
import com.adshield.pro.ui.theme.PurpleAccent
import com.adshield.pro.ui.theme.WarningAmber

/** Everything the intelligence surface renders, resolved off the main thread by the ViewModel. */
data class IntelligenceUiState(
    val findings: List<IntelligenceText.Card> = emptyList(),
    val highOrCritical: Int = 0,
    val rejectedAnswers: Long = 0,
    val acceptedAnswers: Long = 0,
    val validationActive: Boolean = true,
    val qnameCaseRandomisationActive: Boolean = true,
    /** Answers seen this session whose CNAME left the queried name's own site. */
    val cloakingObservations: Long = 0,
    /** Most recent such chain, if any, as "alias -> alias". Null until one is seen. */
    val lastCloakingChain: String? = null,
    /**
     * Behavioural anomaly leads found in this session's query stream (beaconing, tunnelling,
     * NXDOMAIN bursts). Each is a LEAD derived from timing/volume, never proof of compromise.
     */
    val anomalyLeads: Int = 0,
    /** Most recent anomaly lead, e.g. "D1-REGULAR-INTERVAL: host.example". */
    val lastAnomalyLead: String? = null,
    /** Answers that arrived carrying DNSSEC records. OBSERVATION, not verification. */
    val dnssecBearingAnswers: Long = 0,
    val edns0Active: Boolean = true,
    /** True once an upstream answered NOTIMP to an OPT-bearing query and we fell back. */
    val upstreamRejectedEdns: Boolean = false,
    val trustedNames: Int = 0,
    val revokedNames: Int = 0,
    val trustCandidates: Int = 0,
    val isAnalysing: Boolean = false,
    val lastRunLabel: String = "never",
    /** Rolling risk index history for the sparkline (bounded). */
    val riskTrend: List<Float> = emptyList(),
    /** Abstract relationship nodes for the constellation. */
    val constellation: List<ConstellationNode> = emptyList(),
    val auditTrail: List<AuditRow> = emptyList(),
    val researchNotes: List<ResearchNote> = emptyList(),
    val evolutionProposals: List<EvolutionProposalUi> = emptyList(),
    val health: List<AgentHealthUi> = emptyList()
) {
    data class AuditRow(val id: String, val agent: String, val outcome: String, val detail: String)
    data class ResearchNote(val id: String, val title: String, val status: String, val body: String)
    data class EvolutionProposalUi(val id: String, val title: String, val value: String, val risk: String)
    data class AgentHealthUi(val name: String, val state: String, val failures: Int)
}

/**
 * INTELLIGENCE — additive surface inside the existing navigation.
 *
 * Design constraints honoured: only the existing theme tokens (emerald/cyan/purple/amber/red),
 * the existing Card shape language (RoundedCornerShape(18.dp)), Material3 typography and the
 * existing icon set. No new bottom-nav tab, no palette change, no layout change to other screens.
 *
 * Honesty constraints honoured: every number is paired with its evidence counts; nothing renders a
 * "security score"; the empty state says an empty list is not proof of safety.
 */
/** Risk fraction for the gauge, computed from the same rules the core tests assert. */
private fun riskFraction(state: IntelligenceUiState): Float =
    com.adshield.pro.core.presentation.RiskIndex.compute(
        findings = state.findings.map { card ->
            com.adshield.pro.core.evidence.Severity.entries
                .firstOrNull { it.label == card.severityLabel }
                ?: com.adshield.pro.core.evidence.Severity.INFO
        },
        rejectedAnswers = state.rejectedAnswers
    ).toFloat()

private fun riskCaption(state: IntelligenceUiState): String =
    com.adshield.pro.core.presentation.RiskIndex.caption(riskFraction(state).toDouble())

@Composable
fun IntelligenceScreen(
    state: IntelligenceUiState,
    onToggleValidation: (Boolean) -> Unit,
    onToggleQnameCase: (Boolean) -> Unit,
    onRunAnalysis: () -> Unit,
    onExportReceipts: () -> Unit
) {
    var showAudit by remember { mutableStateOf(false) }
    var showResearch by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = "Intelligence",
                style = MaterialTheme.typography.headlineMedium
            )
            Text(
                text = "Evidence-based analysis running on this device",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ---- R12-09: what the evidence actually supports --------------------
        // Calibration is applied before the numbers are shown, so the screen cannot imply proof it
        // does not have. The vocabulary is fixed: observation, lead, indicative, confirmed.
        item {
            val evidence = com.adshield.pro.core.intel.ConfidenceCalibration.assess(
                com.adshield.pro.core.intel.ConfidenceCalibration.Evidence(
                    corroboratingSources = if (state.cloakingObservations > 0L) 1 else 0,
                    concreteFailures = if (state.rejectedAnswers > 0L) 1 else 0,
                    behaviouralSignals = state.anomalyLeads,
                )
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "What the evidence supports",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${evidence.band.label} (${evidence.score}/100)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = evidence.wording,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "These are this session's own observations. Nothing here is a claim that a site attacked you.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // ---- command deck ---------------------------------------------------
        // A single hero block that communicates state three ways at once: colour (risk tint),
        // shape (gauge sweep) and text (counts with evidence). Redundant encoding matters on a
        // security screen because colour alone fails for colour-blind users and in sunlight.
        item {
            Box(modifier = Modifier.fillMaxWidth()) {
                ConicHalo(
                    modifier = Modifier
                        .size(260.dp)
                        .align(Alignment.Center),
                    active = state.isAnalysing || state.highOrCritical > 0
                )
                ScanLinePanel(
                    modifier = Modifier.fillMaxWidth(),
                    active = state.isAnalysing,
                    tint = if (state.highOrCritical > 0) AlertRed else CyberCyan
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusPill(
                                text = when {
                                    state.isAnalysing -> "ANALYSING"
                                    state.highOrCritical > 0 -> "ATTENTION"
                                    else -> "MONITORING"
                                },
                                tint = when {
                                    state.isAnalysing -> CyberCyan
                                    state.highOrCritical > 0 -> AlertRed
                                    else -> EmeraldGlow
                                },
                                pulsing = state.isAnalysing || state.highOrCritical > 0
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = if (state.isAnalysing) "running" else state.lastRunLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier.size(132.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                RiskGauge(
                                    value = riskFraction(state),
                                    modifier = Modifier.fillMaxSize(),
                                    label = "RISK INDEX",
                                    caption = riskCaption(state)
                                )
                            }
                            Spacer(Modifier.width(18.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    MetricReadout(
                                        value = state.findings.size.toString(),
                                        label = "FINDINGS",
                                        tint = TextPrimaryDark
                                    )
                                    MetricReadout(
                                        value = state.highOrCritical.toString(),
                                        label = "HIGH+",
                                        tint = if (state.highOrCritical > 0) AlertRed else EmeraldGlow
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    MetricReadout(
                                        value = state.rejectedAnswers.toString(),
                                        label = "REJECTED",
                                        tint = CyberCyan
                                    )
                                    MetricReadout(
                                        value = state.trustedNames.toString(),
                                        label = "TRUSTED",
                                        tint = PurpleAccent
                                    )
                                }
                                BarMeter(
                                    fraction = if (state.findings.isEmpty()) 0f
                                    else state.highOrCritical.toFloat() / state.findings.size,
                                    tint = if (state.highOrCritical > 0) AlertRed else EmeraldPrimary,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        if (state.riskTrend.size >= 2) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "RISK HISTORY",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 9.sp,
                                    letterSpacing = 1.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Sparkline(
                                    points = state.riskTrend,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(38.dp),
                                    tint = riskTint(riskFraction(state))
                                )
                            }
                        }

                        if (state.findings.isEmpty()) {
                            Text(
                                text = IntelligenceText.emptyStateExplanation,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusPill(
                                text = if (state.validationActive) "ANSWER VALIDATION ON" else "VALIDATION OFF",
                                tint = if (state.validationActive) EmeraldPrimary else WarningAmber
                            )
                            Text(
                                text = if (state.isAnalysing) "Working…" else "RUN ANALYSIS",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                                color = if (state.isAnalysing) MaterialTheme.colorScheme.onSurfaceVariant else CyberCyan,
                                modifier = Modifier.clickable(enabled = !state.isAnalysing) { onRunAnalysis() }
                            )
                        }
                    }
                }
            }
        }

        // ---- constellation --------------------------------------------------
        if (state.constellation.isNotEmpty() || state.findings.isNotEmpty()) {
            item {
                ScanLinePanel(modifier = Modifier.fillMaxWidth(), active = false, tint = PurpleAccent) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Threat constellation",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                            StatusPill(
                                text = "${state.constellation.size} LINKED",
                                tint = PurpleAccent
                            )
                        }
                        Text(
                            text = "Abstract relationship view — related names and how strongly " +
                                "the evidence links them. Not a map, and not a claim of ownership.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        ThreatConstellation(
                            nodes = state.constellation,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                            active = state.isAnalysing
                        )
                        constellationNote(state.constellation.size)?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelSmall,
                                color = WarningAmber
                            )
                        }
                    }
                }
            }
        }

        // ---- answer validation ---------------------------------------------
        item {
            IntelligenceCard(
                icon = Icons.Default.Shield,
                tint = CyberCyan,
                title = "Hostile answer rejection",
                subtitle = "Validates every upstream DNS answer before it is cached or shown. " +
                    "A rejected answer returns SERVFAIL — never a silent fallback."
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (state.validationActive) "Active" else "Disabled",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.validationActive) EmeraldGlow else WarningAmber
                        )
                        Text(
                            text = "${state.acceptedAnswers} accepted · ${state.rejectedAnswers} rejected this session",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.validationActive,
                        onCheckedChange = onToggleValidation
                    )
                }
            }
        }

        // ---- QNAME 0x20 ------------------------------------------------------
        item {
            IntelligenceCard(
                icon = Icons.Default.Shield,
                tint = CyberCyan,
                title = "QNAME 0x20 randomisation",
                subtitle = "Sends each query with randomised letter case and requires the upstream " +
                    "to echo it exactly. An off-path spoofer must guess the transaction ID and " +
                    "every letter's case, so forged answers are refused even if TLS is terminated."
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (state.qnameCaseRandomisationActive) "Active" else "Disabled",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.qnameCaseRandomisationActive) EmeraldGlow else WarningAmber
                        )
                        Text(
                            text = "Case mismatch \u2192 SERVFAIL, never a trusted answer",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.qnameCaseRandomisationActive,
                        onCheckedChange = onToggleQnameCase
                    )
                }
            }
        }

        // ---- CNAME cloaking --------------------------------------------------
        item {
            IntelligenceCard(
                icon = Icons.Default.Shield,
                tint = if (state.cloakingObservations > 0) WarningAmber else CyberCyan,
                title = "CNAME cloaking watch",
                subtitle = "A first-party-looking name that resolves to a tracker is invisible to a " +
                    "hostname blocklist. Every answer's CNAME chain is inspected, so the vendor " +
                    "shows up in the only place it appears."
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        text = if (state.cloakingObservations > 0)
                            "${state.cloakingObservations} off-site alias chain(s) observed"
                        else "No off-site alias chains observed yet",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.cloakingObservations > 0) WarningAmber else EmeraldGlow
                    )
                    Text(
                        text = state.lastCloakingChain ?: "Nothing to report — this is not evidence of safety.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // ---- Behavioural anomaly leads ---------------------------------------
        item {
            IntelligenceCard(
                icon = Icons.Default.Shield,
                tint = if (state.anomalyLeads > 0) WarningAmber else CyberCyan,
                title = "Behavioural anomaly watch",
                subtitle = "Periodic check-ins, high-entropy subdomains and NXDOMAIN bursts are " +
                    "detected from the query stream itself, which is the only place they appear. " +
                    "These are leads from timing and volume, not proof of compromise."
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        text = if (state.anomalyLeads > 0)
                            "${state.anomalyLeads} behavioural lead(s) in the last 30 minutes"
                        else "No behavioural leads in the last 30 minutes",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.anomalyLeads > 0) WarningAmber else EmeraldGlow
                    )
                    Text(
                        text = state.lastAnomalyLead
                            ?: "Nothing to report — an idle stream cannot prove a device is clean.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // ---- EDNS0 / DNSSEC observation --------------------------------------
        item {
            IntelligenceCard(
                icon = Icons.Default.Shield,
                tint = CyberCyan,
                title = "Modern DNS transport (EDNS0)",
                subtitle = "Advertises a 1232-byte payload and asks upstreams for DNSSEC records. " +
                    "Without this, large legitimate answers are truncated and signature data is " +
                    "never returned at all."
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        text = when {
                            !state.edns0Active -> "EDNS0 disabled"
                            state.upstreamRejectedEdns -> "EDNS0 active — upstream refused it once, plain retry used"
                            else -> "EDNS0 active"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.edns0Active) EmeraldGlow else WarningAmber
                    )
                    Text(
                        text = "${state.dnssecBearingAnswers} answer(s) arrived with DNSSEC records. " +
                            "This is observation only — signatures are NOT cryptographically verified here.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // ---- trust ----------------------------------------------------------
        item {
            IntelligenceCard(
                icon = Icons.Default.VerifiedUser,
                tint = PurpleAccent,
                title = "Adaptive trust",
                subtitle = IntelligenceText.trustLine(
                    trusted = state.trustedNames,
                    revoked = state.revokedNames,
                    candidates = state.trustCandidates
                )
            )
        }

        // ---- findings -------------------------------------------------------
        if (state.findings.isNotEmpty()) {
            item {
                Text(
                    text = "Findings",
                    style = MaterialTheme.typography.titleMedium
                )
            }
            items(state.findings) { card ->
                FindingCard(card)
            }
        }

        // ---- audit trail ----------------------------------------------------
        if (state.auditTrail.isNotEmpty()) {
            item {
                IntelligenceCard(
                    icon = Icons.Default.Memory,
                    tint = EmeraldPrimary,
                    title = "Agent audit trail",
                    subtitle = "${state.auditTrail.size} recorded decision(s). Every automated " +
                        "action names the agent and the gate that allowed it.",
                    trailingIcon = if (showAudit) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    onClick = { showAudit = !showAudit }
                ) {
                    if (showAudit) {
                        state.auditTrail.take(25).forEach { row ->
                            Column(Modifier.padding(vertical = 4.dp)) {
                                Text(
                                    text = "${row.agent} — ${row.outcome}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = row.detail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // ---- agent health ---------------------------------------------------
        if (state.health.isNotEmpty()) {
            item {
                IntelligenceCard(
                    icon = Icons.Default.Report,
                    tint = WarningAmber,
                    title = "Module health",
                    subtitle = "A failing module is isolated automatically; DNS protection never depends on it."
                ) {
                    state.health.forEach { agent ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(agent.name, style = MaterialTheme.typography.bodySmall)
                            Text(
                                text = agent.state,
                                style = MaterialTheme.typography.labelSmall,
                                color = when {
                                    agent.failures == 0 -> EmeraldGlow
                                    agent.state.contains("isolated", ignoreCase = true) -> AlertRed
                                    else -> WarningAmber
                                }
                            )
                        }
                    }
                }
            }
        }

        // ---- research + evolution ------------------------------------------
        if (state.researchNotes.isNotEmpty()) {
            item {
                IntelligenceCard(
                    icon = Icons.Default.Lock,
                    tint = PurpleAccent,
                    title = "Security research",
                    subtitle = "${state.researchNotes.size} tracked item(s), legally accessible sources only.",
                    trailingIcon = if (showResearch) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    onClick = { showResearch = !showResearch }
                ) {
                    if (showResearch) {
                        state.researchNotes.forEach { note ->
                            Column(Modifier.padding(vertical = 4.dp)) {
                                Text(note.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = "${note.status} — ${note.body}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        if (state.evolutionProposals.isNotEmpty()) {
            item {
                Text("Proposed improvements", style = MaterialTheme.typography.titleMedium)
            }
            items(state.evolutionProposals) { proposal ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(proposal.title, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "${proposal.value} · risk ${proposal.risk}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Proposals are never applied automatically — they require approval.",
                            style = MaterialTheme.typography.labelSmall,
                            color = WarningAmber
                        )
                    }
                }
            }
        }

        // ---- export ---------------------------------------------------------
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Verifiable evidence export", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Findings are hash-chained. You can verify offline that a record was " +
                            "not altered after it was written.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Export receipts",
                        style = MaterialTheme.typography.labelLarge,
                        color = CyberCyan,
                        modifier = Modifier.clickable { onExportReceipts() }
                    )
                }
            }
        }

        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun IntelligenceCard(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    trailingIcon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable (() -> Unit)? = null
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = tint)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                if (trailingIcon != null) {
                    Icon(trailingIcon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            content?.invoke()
        }
    }
}

@Composable
private fun FindingCard(card: IntelligenceText.Card) {
    val tint = when (card.tone) {
        IntelligenceText.Tone.CRITICAL, IntelligenceText.Tone.HIGH -> AlertRed
        IntelligenceText.Tone.MEDIUM -> WarningAmber
        IntelligenceText.Tone.LOW -> CyberCyan
        IntelligenceText.Tone.INFO, IntelligenceText.Tone.CLEAN -> EmeraldPrimary
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(8.dp)
                        .background(tint, CircleShape)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = card.severityLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = tint,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = card.subject,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(text = card.confidenceLine, style = MaterialTheme.typography.labelSmall)
            // Confidence bar: the same number as the text above, drawn to scale so relative
            // strength is readable at a glance. Redundant encoding on purpose.
            BarMeter(
                fraction = card.confidenceFraction,
                tint = tint,
                height = 4.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
            )
            Text(
                text = card.evidenceLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(text = card.actionLine, style = MaterialTheme.typography.labelSmall, color = CyberCyan)
            if (card.isCategorical) {
                Text(
                    text = IntelligenceText.categoricalLabel(),
                    style = MaterialTheme.typography.labelSmall,
                    color = WarningAmber
                )
            }
            card.limitation?.let {
                Text(
                    text = "Limitation: $it",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
