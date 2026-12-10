package com.adshield.pro.ui.viewmodel

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.adshield.pro.data.local.preferences.AppSettingsState
import com.adshield.pro.data.local.preferences.DarkThemePreference
import com.adshield.pro.data.local.preferences.UserPreferencesRepository
import com.adshield.pro.data.repository.AdShieldRepository
import com.adshield.pro.BuildConfig
import com.adshield.pro.domain.model.AppExclusionInfo
import com.adshield.pro.domain.model.AppDnsActivity
import com.adshield.pro.domain.model.BatteryMode
import com.adshield.pro.domain.model.BatteryThermalSnapshot
import com.adshield.pro.domain.model.CustomRule
import com.adshield.pro.domain.model.DeviceHealthAssessment
import com.adshield.pro.domain.model.DnsActivityRecord
import com.adshield.pro.domain.model.DnsProviderPreset
import com.adshield.pro.domain.model.DnsResolverConfig
import com.adshield.pro.domain.model.DomainBlockCount
import com.adshield.pro.domain.model.FilterEvaluationResult
import com.adshield.pro.domain.model.FilterListSource
import com.adshield.pro.domain.model.GameAppInfo
import com.adshield.pro.domain.model.GamingProfile
import com.adshield.pro.domain.model.JunkCleanMode
import com.adshield.pro.domain.model.JunkScanReport
import com.adshield.pro.domain.model.ProtectionMode
import com.adshield.pro.domain.model.RamOptimizationResult
import com.adshield.pro.domain.model.RamSnapshot
import com.adshield.pro.domain.model.RuleCategory
import com.adshield.pro.domain.model.RuleConflictReport
import com.adshield.pro.domain.model.RuleMatchType
import com.adshield.pro.domain.model.RuleType
import com.adshield.pro.domain.model.ResolverConfigValidator
import com.adshield.pro.domain.model.SmartBoostResult
import com.adshield.pro.domain.model.SourceEffectiveness
import com.adshield.pro.domain.model.StorageMetrics
import com.adshield.pro.domain.model.TimeBucketStat
import com.adshield.pro.domain.model.VpnRuntimeState
import com.adshield.pro.engine.browser.BrowserContentBlocker
import com.adshield.pro.engine.dns.UpstreamDnsResolver
import com.adshield.pro.engine.filter.FilterRuleEngine
import com.adshield.pro.engine.optimizer.RuleBasedOptimizationPredictor
import com.adshield.pro.engine.optimizer.SystemOptimizerEngine
import com.adshield.pro.service.AdShieldVpnService
import com.adshield.pro.ui.UpdatePromptActivity
import com.adshield.pro.update.GitHubReleaseClient
import com.adshield.pro.worker.FilterUpdateWorker
import com.adshield.pro.worker.SmartOptimizationWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import com.adshield.pro.core.presentation.IntelligenceText
import com.adshield.pro.core.service.VpnStartFailure
import com.adshield.pro.core.trust.TrustCompiler
import com.adshield.pro.ui.screens.IntelligenceUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject

enum class StatsChartRange(val label: String, val days: Int) {
    DAILY_7D("7 Days", 7),
    WEEKLY_14D("14 Days", 14),
    MONTHLY_30D("30 Days", 30)
}

@HiltViewModel
class AdShieldViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val repository: AdShieldRepository,
    private val preferencesRepository: UserPreferencesRepository,
    private val filterRuleEngine: FilterRuleEngine,
    private val upstreamDnsResolver: UpstreamDnsResolver,
    val browserContentBlocker: BrowserContentBlocker,
    private val optimizerEngine: SystemOptimizerEngine,
    private val adaptiveRulesCoordinator: com.adshield.pro.data.repository.AdaptiveRulesCoordinator
) : ViewModel() {

    val vpnState: StateFlow<VpnRuntimeState> = repository.vpnRuntimeState

    val settingsState: StateFlow<AppSettingsState> = repository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettingsState())

    val recentLogs: StateFlow<List<DnsActivityRecord>> = repository.recentLogsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val liveTopApps: StateFlow<List<AppDnsActivity>> = repository.liveTopAppsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val topBlockedDomains: StateFlow<List<DomainBlockCount>> = repository.topBlockedDomainsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val sourceEffectiveness: StateFlow<List<SourceEffectiveness>> = repository.sourceEffectivenessFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allTimeTotalQueries: StateFlow<Long> = repository.allTimeTotalQueriesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    val allTimeBlockedQueries: StateFlow<Long> = repository.allTimeBlockedQueriesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    val allTimeAllowedQueries: StateFlow<Long> = repository.allTimeAllowedQueriesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    val customRules: StateFlow<List<CustomRule>> = repository.customRulesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filterSources: StateFlow<List<FilterListSource>> = repository.filterSourcesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _selectedChartRange = MutableStateFlow(StatsChartRange.DAILY_7D)
    val selectedChartRange: StateFlow<StatsChartRange> = _selectedChartRange.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val chartBuckets: StateFlow<List<TimeBucketStat>> = _selectedChartRange
        .flatMapLatest { range -> repository.observeDailyChartBuckets(range.days) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _ruleConflicts = MutableStateFlow<List<RuleConflictReport>>(emptyList())
    val ruleConflicts: StateFlow<List<RuleConflictReport>> = _ruleConflicts.asStateFlow()

    private val _installedApps = MutableStateFlow<List<AppExclusionInfo>>(emptyList())
    val installedApps: StateFlow<List<AppExclusionInfo>> = _installedApps.asStateFlow()

    private val _isUpdatingFilters = MutableStateFlow(false)
    val isUpdatingFilters: StateFlow<Boolean> = _isUpdatingFilters.asStateFlow()

    private val _uiFeedbackMessage = MutableStateFlow<String?>(null)
    val uiFeedbackMessage: StateFlow<String?> = _uiFeedbackMessage.asStateFlow()

    val dnsDiagnostic: StateFlow<String?> = upstreamDnsResolver.lastDnsDiagnostic

    private val _isCheckingForUpdates = MutableStateFlow(false)
    val isCheckingForUpdates: StateFlow<Boolean> = _isCheckingForUpdates.asStateFlow()

    /** EV-006: learned rules (proposals + probation/promoted + full revert history). */
    val adaptiveRules: StateFlow<List<com.adshield.pro.core.rules.AdaptiveRule>> = adaptiveRulesCoordinator.rules

    /** EV-008: per-app privacy summary (memory-only window, 7-day retention in core). */
    private val _appPrivacySummaries =
        MutableStateFlow<List<com.adshield.pro.core.stats.AppSummary>>(emptyList())
    val appPrivacySummaries: StateFlow<List<com.adshield.pro.core.stats.AppSummary>> =
        _appPrivacySummaries.asStateFlow()

    /** EV-010: the honest coverage line — never claims to filter the whole device. */
    private val _bypassStatus = MutableStateFlow<String>("")
    val bypassStatus: StateFlow<String> = _bypassStatus.asStateFlow()

    private val _sandboxTestResult = MutableStateFlow<FilterEvaluationResult?>(null)
    val sandboxTestResult: StateFlow<FilterEvaluationResult?> = _sandboxTestResult.asStateFlow()


    // --- Phone Optimizer & AI Smart Boost Live States ---
    private val _ramSnapshot = MutableStateFlow(optimizerEngine.readRamSnapshot())
    val ramSnapshot: StateFlow<RamSnapshot> = _ramSnapshot.asStateFlow()

    private val _ramUsageTrend = MutableStateFlow(optimizerEngine.getRamUsageTrend())
    val ramUsageTrend: StateFlow<List<Float>> = _ramUsageTrend.asStateFlow()

    private val _storageMetrics = MutableStateFlow(optimizerEngine.readStorageMetrics())
    val storageMetrics: StateFlow<StorageMetrics> = _storageMetrics.asStateFlow()

    private val _batterySnapshot = MutableStateFlow(optimizerEngine.readBatteryThermalSnapshot())
    val batterySnapshot: StateFlow<BatteryThermalSnapshot> = _batterySnapshot.asStateFlow()

    private val _temperatureTrend = MutableStateFlow(optimizerEngine.getTemperatureTrend())
    val temperatureTrend: StateFlow<List<Float>> = _temperatureTrend.asStateFlow()

    private val _healthAssessment = MutableStateFlow(optimizerEngine.evaluateCurrentHealth(0L))
    val healthAssessment: StateFlow<DeviceHealthAssessment> = _healthAssessment.asStateFlow()

    private val _smartBoostResult = MutableStateFlow<SmartBoostResult?>(null)
    val smartBoostResult: StateFlow<SmartBoostResult?> = _smartBoostResult.asStateFlow()

    private val _isRunningSmartBoost = MutableStateFlow(false)
    val isRunningSmartBoost: StateFlow<Boolean> = _isRunningSmartBoost.asStateFlow()

    private val _junkScanReport = MutableStateFlow<JunkScanReport?>(null)
    val junkScanReport: StateFlow<JunkScanReport?> = _junkScanReport.asStateFlow()

    private val _isScanningJunk = MutableStateFlow(false)
    val isScanningJunk: StateFlow<Boolean> = _isScanningJunk.asStateFlow()

    private val _ramOptimizationResult = MutableStateFlow<RamOptimizationResult?>(null)
    val ramOptimizationResult: StateFlow<RamOptimizationResult?> = _ramOptimizationResult.asStateFlow()

    private val _installedGames = MutableStateFlow<List<GameAppInfo>>(emptyList())
    val installedGames: StateFlow<List<GameAppInfo>> = _installedGames.asStateFlow()

    private val _isDndPolicyGranted = MutableStateFlow(optimizerEngine.isDoNotDisturbAccessGranted())
    val isDndPolicyGranted: StateFlow<Boolean> = _isDndPolicyGranted.asStateFlow()

    // ---------------------------------------------------------------------------------------
    // OMNISHIELD X intelligence surface.
    //
    // Additive by design: nothing above this block was modified, and the intelligence state is a
    // separate flow so a failure inside it cannot disturb DNS state, statistics or settings.
    // ---------------------------------------------------------------------------------------
    private val _intelligenceState = MutableStateFlow(IntelligenceUiState())
    val intelligenceState: StateFlow<IntelligenceUiState> = _intelligenceState.asStateFlow()

    /**
     * The findings behind the cards. Cards are for rendering; receipts must be built from the
     * original objects, because a receipt that reconstructs a finding with guessed severity and
     * empty evidence proves nothing about what was actually detected.
     */
    private var lastFindings: List<com.adshield.pro.core.evidence.Finding> = emptyList()

    /** Local trust table. In-memory for now; persistence is EV-006 and needs a Room migration. */
    private val trustStates = java.util.concurrent.ConcurrentHashMap<String, TrustCompiler.NameState>()

    /**
     * The deterministic agent coordinator (core/agents). It accumulates real run health
     * across analyses and isolates a repeatedly failing module; the "Module health" panel
     * renders exactly this state.
     */
    private val agentCoordinator = com.adshield.pro.core.agents.AgentCoordinator()

    private fun refreshIntelligenceState() {
        val current = _intelligenceState.value
        val now = System.currentTimeMillis()
        val policy = TrustCompiler.compile(trustStates.values, now)
        // Same snapshot the scan uses, recomputed here so the card is populated even before the
        // first full analysis pass (the user should not have to press "Analyse" to see that a
        // beacon is happening). Pure function over the log flow: no extra I/O.
        val anomalySnapshot = runCatching {
            com.adshield.pro.core.intel.DnsAnomalyDetector.analyze(
                recentLogs.value
                    .filter { it.timestampEpochMs >= now - 30L * 60_000L }
                    .map { log ->
                        com.adshield.pro.core.intel.DnsAnomalyDetector.DnsEvent(
                            timestampMs = log.timestampEpochMs,
                            host = log.domain,
                            qType = log.queryType
                        )
                    },
                now
            )
        }.getOrDefault(emptyList())
        _intelligenceState.value = current.copy(
            anomalyLeads = anomalySnapshot.size,
            lastAnomalyLead = anomalySnapshot.firstOrNull()?.let { "${it.detector}: ${it.subject}" },
            trustedNames = policy.trustedNames.size,
            revokedNames = policy.revokedNames.size,
            trustCandidates = trustStates.size - policy.trustedNames.size - policy.revokedNames.size,
            acceptedAnswers = upstreamDnsResolver.acceptedAnswerCount(),
            rejectedAnswers = upstreamDnsResolver.rejectedAnswerCount(),
            validationActive = upstreamDnsResolver.validateUpstreamAnswers,
            qnameCaseRandomisationActive = upstreamDnsResolver.useQnameCaseRandomisation,
            cloakingObservations = upstreamDnsResolver.cloakingObservationCount(),
            dnssecBearingAnswers = upstreamDnsResolver.dnssecBearingAnswerCount(),
            edns0Active = upstreamDnsResolver.useEdns0,
            upstreamRejectedEdns = upstreamDnsResolver.lastUpstreamRejectedEdns,
            lastCloakingChain = upstreamDnsResolver.lastCloakingObservation?.let { obs ->
                obs.chain.joinToString(" -> ")
            }
        )
    }

    /**
     * User-visible switch for hostile-answer rejection. The choice is persisted so it survives a
     * restart; the UI must never show "Active" for a setting the resolver no longer honours.
     */
    /** EV-006 master switch: OFF is an immediate rollback (nothing learned can block). */
    fun setAdaptiveRulesEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAdaptiveRulesEnabled(enabled) }
        showFeedback(
            if (enabled) "Adaptive rules ON. Learned rules run in probation and auto-revert if anything breaks."
            else "Adaptive rules OFF. Nothing learned will block; curated rules are unaffected."
        )
    }

    /** EV-010 visibility switch (labels only — filtering behaviour never changes). */
    fun setBypassVisibilityEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setBypassVisibilityEnabled(enabled) }
    }

    /** EV-006 consent: on = activate (probation), off = revert with an honest reason. */
    fun setAdaptiveRuleConsent(ruleId: String, consent: Boolean) {
        adaptiveRulesCoordinator.setConsent(ruleId, consent, System.currentTimeMillis())
        showFeedback(
            if (consent) "Rule $ruleId consented — it now runs in probation."
            else "Rule $ruleId reverted — consent withdrawn."
        )
    }

    /** EV-006: "it broke something" — immediate auto-revert, kept in the audit trail. */
    fun reportAdaptiveRuleBreakage(ruleId: String) {
        adaptiveRulesCoordinator.reportBreakage(ruleId, System.currentTimeMillis())
        showFeedback("Rule $ruleId reverted after your breakage report. The revert is recorded.")
    }

    fun setAnswerValidationEnabled(enabled: Boolean) {
        upstreamDnsResolver.validateUpstreamAnswers = enabled
        viewModelScope.launch { preferencesRepository.setAnswerValidationEnabled(enabled) }
        refreshIntelligenceState()
        showFeedback(
            if (enabled) "Hostile answer rejection enabled"
            else "Hostile answer rejection disabled - forged answers will not be rejected"
        )
    }

    /** User-visible switch for DNS-0x20 QNAME case randomisation. Persisted like validation. */
    fun setQnameCaseRandomisationEnabled(enabled: Boolean) {
        upstreamDnsResolver.useQnameCaseRandomisation = enabled
        viewModelScope.launch { preferencesRepository.setQnameCaseRandomisationEnabled(enabled) }
        showFeedback(
            if (enabled) "QNAME case randomisation enabled"
            else "QNAME case randomisation disabled - spoofing detection weakened"
        )
    }

    /**
     * Runs the on-device analysis pass. Deliberately scoped to data the app already owns
     * (recent DNS logs, custom rules, bundled brand corpus) so nothing leaves the device and the
     * pass cannot block the DNS pipeline.
     */
    fun runIntelligenceAnalysis() {
        val current = _intelligenceState.value
        if (current.isAnalysing) return
        _intelligenceState.value = current.copy(isAnalysing = true)
        viewModelScope.launch {
            val startedAt = System.currentTimeMillis()
            val findings = ArrayList<com.adshield.pro.core.evidence.Finding>()
            val now = System.currentTimeMillis()

            // 0. Behavioural analysis of the session's query stream.
            //
            // DnsAnomalyDetector (beaconing, tunnelling, NXDOMAIN bursts, rebinding) was fully
            // implemented and unit-tested but had NO caller in the running app: the findings it
            // can produce never reached a user. Reconstructing the events here from the log the
            // resolver already writes keeps the detector's contract intact - it is pure and works
            // on a snapshot - and makes the detectors live.
            //
            // rcode is deliberately left null. Blocked names never reach an upstream, so their
            // RCODE is unknown, and the block decision itself is already reported by the rule
            // engine. Passing a fabricated 3 here would invent NXDOMAINs.
            val recentWindowMs = 30L * 60_000L
            val anomalyWindow = recentLogs.value.filter { it.timestampEpochMs >= now - recentWindowMs }
            val anomalyEvents = anomalyWindow.map { log ->
                com.adshield.pro.core.intel.DnsAnomalyDetector.DnsEvent(
                    timestampMs = log.timestampEpochMs,
                    host = log.domain,
                    qType = log.queryType,
                    rcode = null,
                    answerAddresses = emptyList()
                )
            }
            val anomalyReports = com.adshield.pro.core.intel.DnsAnomalyDetector.analyze(anomalyEvents, now)

            // EV-006: strong behavioural leads about endpoints not in any list become
            // PROPOSED learned rules. Proposals block nothing until the user consents,
            // and duplicates are refused inside the engine.
            if (settingsState.value.adaptiveRulesEnabled) {
                for (report in anomalyReports) {
                    if (report.evidence.any { it.weight >= 0.45 }) {
                        val vendor = com.adshield.pro.core.intel.AetherPlaybook.classify(report.subject)?.vendor
                            ?: "Behavioural (beacon pattern)"
                        adaptiveRulesCoordinator.proposeFromEvidence(
                            vendor = vendor,
                            domain = report.subject,
                            provenance = "DnsAnomalyDetector ${report.detector}",
                            nowMs = now
                        )
                    }
                }
            }
            val leadsBySite = anomalyReports.groupBy { report ->
                com.adshield.pro.core.intel.DomainUtils.registrableDomain(report.subject)
            }

            // 1. Structural analysis of names the user actually resolved this session.
            // Uses the already-exposed StateFlow instead of reaching into the DAO: no new
            // repository API, no database read on this path.
            val domains = recentLogs.value
                .map { it.domain }
                .distinct()
                .take(200)
            for (domain in domains) {
                val site = com.adshield.pro.core.intel.DomainUtils.registrableDomain(domain)
                val assessment = com.adshield.pro.core.intel.ThreatEngine.analyze(
                    com.adshield.pro.core.intel.ThreatEngine.Input(
                        host = domain,
                        nowMs = now,
                        anomalyLeads = leadsBySite[site].orEmpty()
                    )
                )
                if (assessment.severity.rank >= com.adshield.pro.core.evidence.Severity.LOW.rank) {
                    findings.add(assessment)
                }
                val state = trustStates[domain] ?: TrustCompiler.NameState(domain)
                trustStates[domain] = if (TrustCompiler.classify(assessment)) {
                    TrustCompiler.observeClean(state, now)
                } else {
                    TrustCompiler.observeAdverse(state, now)
                }
            }

            // 2. Surface the compiled trust table's own safety audit if it ever disagrees.
            val auditViolations = TrustCompiler.audit(trustStates.values, now)

            // EV-008: per-app privacy summary over the bounded in-memory window.
            _appPrivacySummaries.value = com.adshield.pro.core.stats.AppPrivacySummary.summarize(
                records = repository.perAppDomainSnapshot,
                nowMs = now
            )

            // EV-010: honest coverage line. Counts only what reached the filter, and names
            // the bypass signals it has actually seen (in-app DoH / Private DNS).
            _bypassStatus.value = if (settingsState.value.bypassVisibilityEnabled) {
                val resolverSignals = recentLogs.value.count {
                    com.adshield.pro.core.dns.BypassVisibility.isKnownResolverEndpoint(it.domain)
                }
                val privateDnsSignals = when (preferencesRepository.readPrivateDnsState()) {
                    com.adshield.pro.core.dns.BypassVisibility.PrivateDnsState.PROVIDER,
                    com.adshield.pro.core.dns.BypassVisibility.PrivateDnsState.OPPORTUNISTIC -> 1
                    else -> 0
                }
                com.adshield.pro.core.dns.BypassVisibility.coverageLabel(
                    filteredQueries = allTimeTotalQueries.value,
                    bypassSignals = resolverSignals + privateDnsSignals
                )
            } else {
                "Bypass visibility is off — coverage is not being reported."
            }

            val elapsed = System.currentTimeMillis() - startedAt
            lastFindings = findings
                .sortedByDescending { it.severity.rank * 1000.0 + it.confidence }

            // Real agent pipeline (core/agents): run the deterministic coordinator over the
            // threats this analysis produced and derive rule-tuning proposals from the real
            // AetherPlaybook suggestions. This is what feeds "Module health" and
            // "Proposed improvements" — live module state produced by this run, never
            // canned content. Both executors' outputs are consumed (findings merged and
            // gated; recommendations captured for the consent-gated proposals panel).
            var playbookRecommendations: List<com.adshield.pro.core.intel.AetherPlaybook.Recommendation> = emptyList()
            val agentTasks = listOf(
                com.adshield.pro.core.agents.AgentTask(
                    agentId = com.adshield.pro.core.agents.AgentId.SENTINEL,
                    trigger = com.adshield.pro.core.agents.AgentTask.Trigger.USER_REQUEST,
                    createdAtMs = now
                ),
                com.adshield.pro.core.agents.AgentTask(
                    agentId = com.adshield.pro.core.agents.AgentId.EVOLUTION,
                    trigger = com.adshield.pro.core.agents.AgentTask.Trigger.USER_REQUEST,
                    createdAtMs = now
                )
            )
            val agentExecutors:
                Map<com.adshield.pro.core.agents.AgentId, (com.adshield.pro.core.agents.AgentContext) -> List<com.adshield.pro.core.evidence.Finding>> =
                mapOf(
                    com.adshield.pro.core.agents.AgentId.SENTINEL to { _ -> findings.toList() },
                    com.adshield.pro.core.agents.AgentId.EVOLUTION to { _ ->
                        playbookRecommendations = com.adshield.pro.core.intel.AetherPlaybook.suggestBlockRules(
                            observedHosts = domains
                        )
                        // Rule tuning's contract output is recommendations (captured above for
                        // the proposals panel), not threat findings.
                        emptyList()
                    }
                )
            val agentOutcome = agentCoordinator.run(
                agentTasks,
                com.adshield.pro.core.agents.AgentContext(nowMs = now),
                agentExecutors
            )

            // Proposals come from the playbook's real classification of real session hosts.
            // Domains already covered by an enabled block rule are dropped, and nothing is
            // ever applied without the user pressing "Approve & add block rule".
            val adoptedPatterns = customRules.value
                .filter { it.isEnabled && it.ruleType == RuleType.BLOCK }
                .map { it.normalizedPattern }
                .toSet()
            val proposals = playbookRecommendations
                .filter { it.domain !in adoptedPatterns }
                .sortedBy { it.breakageRisk }
                .take(12)
                .mapIndexed { index, rec ->
                    IntelligenceUiState.EvolutionProposalUi(
                        id = "proposal-$index",
                        title = "Proposed block rule: ${rec.domain}",
                        value = rec.rationale,
                        risk = if (rec.breakageRisk > 0.5) {
                            "high — ${(rec.breakageRisk * 100).toInt()}% breakage risk"
                        } else {
                            "low — ${(rec.breakageRisk * 100).toInt()}% breakage risk"
                        },
                        domain = rec.domain
                    )
                }
            val healthRows = listOf(
                com.adshield.pro.core.agents.AgentId.SENTINEL,
                com.adshield.pro.core.agents.AgentId.EVOLUTION
            ).map { id ->
                val health = agentCoordinator.healthOf(id)
                IntelligenceUiState.AgentHealthUi(
                    name = "${id.codename} · ${id.domain}",
                    state = health.statusLabel,
                    failures = health.consecutiveFailures
                )
            }
            val coordinatorAudit = agentOutcome.audit.mapIndexed { index, entry ->
                IntelligenceUiState.AuditRow(
                    id = "agent-$index",
                    agent = entry.agentId.codename,
                    outcome = if (entry.outcome == "ok") {
                        "ok — ${entry.findingCount} finding(s) in ${entry.durationMs} ms"
                    } else {
                        entry.outcome
                    },
                    detail = "User-requested analysis run"
                )
            }
            val risk = com.adshield.pro.core.presentation.RiskIndex.compute(
                findings = findings.map { it.severity },
                rejectedAnswers = upstreamDnsResolver.rejectedAnswerCount()
            ).toFloat()
            val constellation = findings
                .take(24)
                .mapIndexed { index, finding ->
                    com.adshield.pro.ui.components.ConstellationNode(
                        label = finding.subject,
                        ring = 1 + (index % 3),
                        severity = (finding.severity.rank / 4f).coerceIn(0f, 1f),
                        confidence = finding.confidence.toFloat()
                    )
                }
            _intelligenceState.value = _intelligenceState.value.copy(
                findings = findings
                    .sortedByDescending { it.severity.rank * 1000.0 + it.confidence }
                    .map { IntelligenceText.toCard(it) },
                highOrCritical = findings.count {
                    it.severity.rank >= com.adshield.pro.core.evidence.Severity.HIGH.rank
                },
                riskTrend = com.adshield.pro.core.presentation.RiskIndex.pushTrend(
                    _intelligenceState.value.riskTrend, risk
                ),
                constellation = constellation,
                isAnalysing = false,
                lastRunLabel = if (elapsed < 1000) "${elapsed}ms ago" else "${elapsed / 1000}s ago",
                auditTrail = auditViolations.mapIndexed { index, violation ->
                    IntelligenceUiState.AuditRow(
                        id = "trust-$index",
                        agent = "TRUST COMPILER",
                        outcome = "invariant violated",
                        detail = violation
                    )
                } + coordinatorAudit,
                evolutionProposals = proposals,
                health = healthRows
            )
            refreshIntelligenceState()
        }
    }

    /**
     * Applies an approved evolution proposal: adds a real block rule covering the proposed
     * domain and its subdomains. Nothing is ever applied without this explicit consent.
     */
    fun adoptProposal(domain: String) {
        val normalized = domain.trim().trimEnd('.').lowercase(Locale.US)
        if (normalized.isEmpty()) return
        viewModelScope.launch {
            val result = repository.addCustomRule(
                rawInput = normalized,
                ruleType = RuleType.BLOCK,
                matchType = RuleMatchType.SUBDOMAIN,
                comment = "Adopted from Intelligence proposal"
            )
            result.onSuccess {
                showFeedback("Rule added: blocks $normalized and its subdomains.")
            }.onFailure { error ->
                showFeedback("Could not add rule: ${error.message ?: "unknown error"}")
            }
        }
    }

    /** Exports the hash-chained receipt of current findings as JSON for offline verification. */
    fun exportEvidenceReceipts(onReady: (String) -> Unit) {
        var chain = emptyList<com.adshield.pro.core.evidence.EvidenceReceipts.Receipt>()
        // Receipts are built from the original findings, preserving severity, confidence, claim
        // type and evidence count. Anything less would be a receipt for a different claim.
        for (finding in lastFindings) {
            chain = chain + com.adshield.pro.core.evidence.EvidenceReceipts.append(chain, finding)
        }
        onReady(com.adshield.pro.core.evidence.EvidenceReceipts.export(chain))
    }

    init {
        // Apply the persisted DNS security switches to the live resolver. Without this the resolver
        // always started with validation ON, so a user who had turned it OFF was silently given a
        // different configuration on every restart while the UI reported their (stale) choice.
        viewModelScope.launch {
            val persisted = preferencesRepository.getSettingsSnapshot()
            upstreamDnsResolver.validateUpstreamAnswers = persisted.answerValidationEnabled
            upstreamDnsResolver.useQnameCaseRandomisation = persisted.qnameCaseRandomisationEnabled
            refreshIntelligenceState()
        }
        viewModelScope.launch {
            customRules.collect {
                refreshRuleConflicts()
            }
        }
        // Initial Junk quick scan & periodic lightweight telemetry refresh while UI is open
        viewModelScope.launch {
            scanJunk(JunkCleanMode.QUICK_CLEAN)
            loadInstalledGames()
            while (isActive) {
                refreshSystemTelemetry()
                refreshIntelligenceState()
                delay(5000L)
            }
        }
    }

    fun showFeedback(message: String) {
        _uiFeedbackMessage.value = message
    }

    fun clearFeedback() {
        _uiFeedbackMessage.value = null
    }

    fun checkForUpdates() {
        if (_isCheckingForUpdates.value) return
        viewModelScope.launch {
            _isCheckingForUpdates.value = true
            try {
                val release = withContext(Dispatchers.IO) { GitHubReleaseClient.latest() }
                when {
                    release == null -> showFeedback("Couldn't check for updates. Check your internet connection and try again.")
                    release.code <= BuildConfig.VERSION_CODE -> showFeedback("AdShield Pro is up to date.")
                    else -> {
                        val intent = Intent(appContext, UpdatePromptActivity::class.java).apply {
                            putExtra(UpdatePromptActivity.TAG, release.tag)
                            putExtra(UpdatePromptActivity.NAME, release.name)
                            putExtra(UpdatePromptActivity.CODE, release.code)
                            putExtra(UpdatePromptActivity.APK, release.apk)
                            putExtra(UpdatePromptActivity.SHA, release.sha256)
                            putExtra(UpdatePromptActivity.NOTES, release.notes)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        }
                        appContext.startActivity(intent)
                    }
                }
            } catch (_: Exception) {
                showFeedback("Couldn't check for updates. Check your internet connection and try again.")
            } finally {
                _isCheckingForUpdates.value = false
            }
        }
    }

    // --- System Optimizer & AI Smart Boost Actions ---

    fun refreshSystemTelemetry() {
        _ramSnapshot.value = optimizerEngine.readRamSnapshot()
        _ramUsageTrend.value = optimizerEngine.getRamUsageTrend()
        _storageMetrics.value = optimizerEngine.readStorageMetrics()
        _batterySnapshot.value = optimizerEngine.readBatteryThermalSnapshot()
        _temperatureTrend.value = optimizerEngine.getTemperatureTrend()
        _isDndPolicyGranted.value = optimizerEngine.isDoNotDisturbAccessGranted()
        val junkBytes = _junkScanReport.value?.totalRecoverableBytes ?: 0L
        _healthAssessment.value = optimizerEngine.evaluateCurrentHealth(junkBytes)
    }

    fun runOneTapSmartBoost() {
        if (_isRunningSmartBoost.value) return
        viewModelScope.launch {
            _isRunningSmartBoost.value = true
            val result = optimizerEngine.runOneTapSmartBoost(forceRun = false)
            _smartBoostResult.value = result
            // Refresh junk scan and telemetry after boost
            val updatedScan = optimizerEngine.scanJunkFiles(
                mode = _junkScanReport.value?.mode ?: JunkCleanMode.QUICK_CLEAN,
                excludedPaths = settingsState.value.excludedJunkPaths
            )
            _junkScanReport.value = updatedScan
            refreshSystemTelemetry()
            _isRunningSmartBoost.value = false

            if (result.wasSkippedDueToRecentBoost) {
                showFeedback("Device is already optimized (boosted recently).")
            } else {
                showFeedback(
                    "Smart Boost complete: ${RuleBasedOptimizationPredictor.formatBytes(result.bytesRecoveredAutomatically)} cleaned, DNS & RAM caches optimized."
                )
            }
        }
    }

    fun scanJunk(mode: JunkCleanMode) {
        if (_isScanningJunk.value) return
        viewModelScope.launch {
            _isScanningJunk.value = true
            val report = optimizerEngine.scanJunkFiles(
                mode = mode,
                excludedPaths = settingsState.value.excludedJunkPaths
            )
            _junkScanReport.value = report
            _healthAssessment.value = optimizerEngine.evaluateCurrentHealth(report.totalRecoverableBytes)
            _isScanningJunk.value = false
        }
    }

    fun toggleJunkCandidateSelection(candidateId: String, selected: Boolean) {
        val current = _junkScanReport.value ?: return
        val updatedList = current.candidates.map { item ->
            if (item.id == candidateId) item.copy(isSelected = selected) else item
        }
        _junkScanReport.value = current.copy(candidates = updatedList)
    }

    fun cleanSelectedJunk() {
        val current = _junkScanReport.value ?: return
        viewModelScope.launch {
            _isScanningJunk.value = true
            val record = optimizerEngine.executeJunkClean(
                candidates = current.candidates,
                mode = current.mode,
                autoOnly = false
            )
            val refreshed = optimizerEngine.scanJunkFiles(
                mode = current.mode,
                excludedPaths = settingsState.value.excludedJunkPaths
            )
            _junkScanReport.value = refreshed
            refreshSystemTelemetry()
            _isScanningJunk.value = false
            showFeedback(record.summary)
        }
    }

    fun addExcludedJunkPath(pathPattern: String) {
        viewModelScope.launch {
            preferencesRepository.addExcludedJunkPath(pathPattern)
            scanJunk(_junkScanReport.value?.mode ?: JunkCleanMode.QUICK_CLEAN)
            showFeedback("Excluded '$pathPattern' from junk cleanup.")
        }
    }

    fun removeExcludedJunkPath(pathPattern: String) {
        viewModelScope.launch {
            preferencesRepository.removeExcludedJunkPath(pathPattern)
            scanJunk(_junkScanReport.value?.mode ?: JunkCleanMode.QUICK_CLEAN)
        }
    }

    fun updateSmartAutoOptimizeSchedule(enabled: Boolean, intervalHours: Int) {
        viewModelScope.launch {
            preferencesRepository.setSmartAutoOptimizeSchedule(enabled, intervalHours)
            SmartOptimizationWorker.scheduleOrCancelSmartMaintenance(appContext, enabled, intervalHours)
            showFeedback(
                if (enabled) "Automatic Smart Maintenance scheduled every $intervalHours hours."
                else "Automatic Smart Maintenance paused."
            )
        }
    }

    fun runSmartRamOptimize() {
        viewModelScope.launch {
            val res = optimizerEngine.optimizeRam()
            _ramOptimizationResult.value = res
            refreshSystemTelemetry()
            showFeedback("RAM Manager trimmed ${res.dnsCacheEntriesReleased} cache entries & compacted AdShield heap.")
        }
    }

    fun loadInstalledGames() {
        viewModelScope.launch {
            val favs = settingsState.value.favoriteGamePackages
            _installedGames.value = optimizerEngine.discoverInstalledGames(favs)
        }
    }

    fun toggleFavoriteGame(packageName: String, isFavorite: Boolean) {
        viewModelScope.launch {
            preferencesRepository.toggleFavoriteGame(packageName, isFavorite)
            val updatedFavs = if (isFavorite) {
                settingsState.value.favoriteGamePackages + packageName
            } else {
                settingsState.value.favoriteGamePackages - packageName
            }
            _installedGames.value = optimizerEngine.discoverInstalledGames(updatedFavs)
            showFeedback(
                if (isFavorite) "Added to Favorite Games."
                else "Removed from Favorite Games."
            )
        }
    }

    fun updateGamingBoosterSettings(
        profile: GamingProfile,
        suppressNotifications: Boolean,
        tempWarningCelsius: Int
    ) {
        viewModelScope.launch {
            preferencesRepository.updateGamingBoosterSettings(profile, suppressNotifications, tempWarningCelsius)
            showFeedback("Game Booster set to ${profile.title} profile.")
        }
    }

    fun triggerGameBoost(packageName: String? = null, appName: String? = null) {
        viewModelScope.launch {
            val actions = optimizerEngine.applyGameBoostAndLaunch(packageName, appName)
            refreshSystemTelemetry()
            loadInstalledGames()
            showFeedback(actions.firstOrNull() ?: "Game Booster applied.")
        }
    }

    fun selectAndApplyBatteryMode(mode: BatteryMode) {
        viewModelScope.launch {
            val actions = optimizerEngine.runAutoBatteryOptimize(mode)
            refreshSystemTelemetry()
            showFeedback(actions.firstOrNull() ?: "Applied ${mode.title} battery profile.")
        }
    }

    // --- VPN Lifecycle Controls ---

    /**
     * Sends an explicit foreground-service command without letting Android's launch-policy
     * exceptions crash the app. A failed Start is an ERROR, never a false "off" success: the UI
     * must keep the switch actionable and explain how to recover.
     */
    private fun sendVpnServiceCommand(action: String): Boolean {
        val intent = Intent(appContext, AdShieldVpnService::class.java).apply {
            this.action = action
        }
        return try {
            ContextCompat.startForegroundService(appContext, intent)
            true
        } catch (error: RuntimeException) {
            val message = VpnStartFailure.describe(error)
            if (action != AdShieldVpnService.ACTION_STOP_VPN &&
                action != AdShieldVpnService.ACTION_PAUSE_VPN
            ) {
                repository.updateVpnStatus(
                    status = com.adshield.pro.domain.model.VpnStatus.ERROR,
                    error = message
                )
            }
            showFeedback(if (action == AdShieldVpnService.ACTION_STOP_VPN) "VPN stop failed: $message" else message)
            false
        }
    }

    fun startVpnService() {
        sendVpnServiceCommand(AdShieldVpnService.ACTION_START_VPN)
    }

    fun stopVpnService() {
        sendVpnServiceCommand(AdShieldVpnService.ACTION_STOP_VPN)
    }

    fun pauseVpnService() {
        sendVpnServiceCommand(AdShieldVpnService.ACTION_PAUSE_VPN)
    }

    fun resumeVpnService() {
        // Resume may need to start the tunnel, so it must use the foreground-service path.
        sendVpnServiceCommand(AdShieldVpnService.ACTION_RESUME_VPN)
    }

    // --- Protection Modes ---

    fun setProtectionMode(mode: ProtectionMode) {
        viewModelScope.launch {
            repository.selectProtectionMode(mode)
            upstreamDnsResolver.clearCache()
            showFeedback("Switched to ${mode.title} (applied immediately without VPN restart)")
        }
    }

    // --- DNS Resolver Settings ---

    fun updateDnsResolverConfig(config: DnsResolverConfig) {
        val validationError = ResolverConfigValidator.validate(config)
        if (validationError != null) {
            showFeedback(validationError)
            return
        }
        viewModelScope.launch {
            val previousSettings = preferencesRepository.getSettingsSnapshot()
            preferencesRepository.updateResolverConfig(config)
            upstreamDnsResolver.clearCache()
            repository.syncRuntimeModeAndResolver(
                previousSettings.protectionMode,
                previousSettings.copy(resolverConfig = config)
            )
            if (previousSettings.resolverConfig.enableIpv6 != config.enableIpv6) {
                reloadTunnelIfConnected()
            }
            showFeedback("DNS Resolver updated to ${config.preset.displayName} (${config.protocol.label})")
        }
    }

    // --- Filter List Updates & Sources ---

    fun triggerManualFilterUpdate() {
        if (_isUpdatingFilters.value) return
        viewModelScope.launch {
            _isUpdatingFilters.value = true
            val res = repository.updateAllEnabledFilterLists()
            _isUpdatingFilters.value = false
            res.fold(
                onSuccess = { totalRules ->
                    upstreamDnsResolver.clearCache()
                    showFeedback("Filter lists synchronized: $totalRules active rules loaded.")
                },
                onFailure = { err ->
                    showFeedback("Filter update rolled back safely: ${err.message}")
                }
            )
        }
    }

    fun toggleFilterSource(source: FilterListSource, enabled: Boolean) {
        viewModelScope.launch {
            repository.toggleFilterSourceEnabled(source, enabled)
            upstreamDnsResolver.clearCache()
        }
    }

    fun addCustomFilterSource(name: String, url: String, category: RuleCategory) {
        viewModelScope.launch {
            val res = repository.addCustomFilterSource(name, url, category)
            res.fold(
                onSuccess = {
                    showFeedback("Added filter source '${it.name}'. Syncing rules...")
                    triggerManualFilterUpdate()
                },
                onFailure = { err ->
                    showFeedback(err.message ?: "Invalid filter list URL")
                }
            )
        }
    }

    fun deleteCustomFilterSource(sourceId: String) {
        viewModelScope.launch {
            repository.deleteCustomFilterSource(sourceId)
            showFeedback("Custom filter source removed.")
        }
    }

    fun updateAutoSyncSchedule(enabled: Boolean, intervalHours: Int) {
        viewModelScope.launch {
            preferencesRepository.setAutoUpdateFilters(enabled, intervalHours)
            FilterUpdateWorker.scheduleOrCancelPeriodicUpdates(appContext, enabled, intervalHours)
            showFeedback(
                if (enabled) "Automatic filter updates scheduled every $intervalHours hours."
                else "Automatic filter updates paused."
            )
        }
    }

    // --- Custom Rules Management ---

    fun addCustomRule(
        rawPattern: String,
        ruleType: RuleType,
        matchType: RuleMatchType?,
        comment: String
    ) {
        viewModelScope.launch {
            val res = repository.addCustomRule(rawPattern, ruleType, matchType, comment)
            res.fold(
                onSuccess = { rule ->
                    upstreamDnsResolver.clearCache()
                    refreshRuleConflicts()
                    showFeedback("Rule '${rule.normalizedPattern}' (${rule.ruleType}) applied immediately.")
                },
                onFailure = { err ->
                    showFeedback(err.message ?: "Malformed domain rule")
                }
            )
        }
    }

    fun updateCustomRule(rule: CustomRule) {
        viewModelScope.launch {
            val res = repository.updateCustomRule(rule)
            res.fold(
                onSuccess = {
                    upstreamDnsResolver.clearCache()
                    refreshRuleConflicts()
                    showFeedback("Updated rule '${rule.normalizedPattern}'.")
                },
                onFailure = { err ->
                    showFeedback(err.message ?: "Invalid rule edit")
                }
            )
        }
    }

    fun toggleCustomRule(rule: CustomRule, enabled: Boolean) {
        viewModelScope.launch {
            repository.toggleCustomRuleEnabled(rule, enabled)
            upstreamDnsResolver.clearCache()
            refreshRuleConflicts()
        }
    }

    fun deleteCustomRule(ruleId: Long) {
        viewModelScope.launch {
            repository.deleteCustomRule(ruleId)
            upstreamDnsResolver.clearCache()
            refreshRuleConflicts()
            showFeedback("Rule deleted.")
        }
    }

    fun deduplicateCustomRules() {
        viewModelScope.launch {
            val removed = repository.removeDuplicateCustomRules()
            refreshRuleConflicts()
            showFeedback(
                if (removed > 0) "Removed $removed duplicate custom rule(s)."
                else "No duplicate rules found."
            )
        }
    }

    fun refreshRuleConflicts() {
        viewModelScope.launch {
            _ruleConflicts.value = repository.analyzeCustomRuleConflicts()
        }
    }

    suspend fun importRulesText(text: String): Result<Int> = try {
        val result = repository.importRulesFromText(text)
        result.onSuccess { count ->
            upstreamDnsResolver.clearCache()
            refreshRuleConflicts()
            showFeedback("Imported $count valid domain rule(s).")
        }.onFailure { error ->
            showFeedback("Import failed: ${error.message ?: "Invalid rule data"}")
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun exportRulesText(): Result<String> = try {
        Result.success(repository.exportRulesAsText())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    fun testDomainInSandbox(domainInput: String) {
        _sandboxTestResult.value = filterRuleEngine.evaluate(domainInput)
    }

    // --- Statistics & Privacy Controls ---

    fun selectChartRange(range: StatsChartRange) {
        _selectedChartRange.value = range
    }

    fun setDetailedLogging(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setDetailedDnsLogging(enabled)
            showFeedback(
                if (enabled) "Local DNS activity logging enabled."
                else "Detailed domain logging disabled. Only anonymous aggregate totals will be counted."
            )
        }
    }

    fun setLogRetentionDays(days: Int) {
        viewModelScope.launch {
            preferencesRepository.setLogRetentionDays(days)
            repository.enforceLogRetentionPolicy()
            showFeedback("Log retention set to $days days.")
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            repository.clearAllStatisticsAndLogs()
            showFeedback("All local DNS logs and statistics history cleared.")
        }
    }

    // --- Per-App Exclusions & System Settings ---

    fun loadInstalledApps() {
        viewModelScope.launch {
            val excluded = settingsState.value.excludedAppPackages
            _installedApps.value = repository.getInstalledApps(excluded)
        }
    }

    fun toggleAppExclusion(packageName: String, excluded: Boolean) {
        viewModelScope.launch {
            preferencesRepository.toggleExcludedAppPackage(packageName, excluded)
            loadInstalledApps()
            reloadTunnelIfConnected()
            showFeedback(
                if (excluded) "Excluded $packageName from VPN tunnel."
                else "Included $packageName in VPN protection."
            )
        }
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setAutoStartOnBoot(enabled)
        }
    }

    fun setDarkThemePreference(pref: DarkThemePreference) {
        viewModelScope.launch {
            preferencesRepository.setDarkThemePreference(pref)
        }
    }

    // --- Browser Controls ---

    fun toggleBrowserSiteException(host: String, allowlisted: Boolean) {
        viewModelScope.launch {
            preferencesRepository.toggleBrowserSiteException(host, allowlisted)
            showFeedback(
                if (allowlisted) "Added $host to browser allowlist exceptions."
                else "Removed $host from browser exceptions."
            )
        }
    }

    fun updateBrowserPrivacySettings(
        cosmetic: Boolean,
        popups: Boolean,
        blockThirdPartyCookies: Boolean,
        jsEnabled: Boolean
    ) {
        viewModelScope.launch {
            preferencesRepository.updateBrowserPrivacyOptions(
                cosmeticFiltering = cosmetic,
                popupBlocking = popups,
                blockThirdPartyCookies = blockThirdPartyCookies,
                javaScriptEnabled = jsEnabled
            )
        }
    }

    fun addCustomCosmeticSelector(selector: String) {
        if (!BrowserContentBlocker.isSafeCosmeticSelector(selector)) {
            showFeedback("Invalid selector. Use a simple CSS selector without braces, semicolons, quotes, or url().")
            return
        }
        viewModelScope.launch {
            preferencesRepository.addCustomCosmeticSelector(selector)
            showFeedback("Added custom CSS element-hiding selector: $selector")
        }
    }

    fun removeCustomCosmeticSelector(selector: String) {
        viewModelScope.launch {
            preferencesRepository.removeCustomCosmeticSelector(selector)
        }
    }

    // --- Backup & Restore ---

    suspend fun exportFullBackupJson(): String = repository.createConfigurationBackupJson()

    fun restoreFullBackupJson(rawJson: String) {
        viewModelScope.launch {
            val previousSettings = preferencesRepository.getSettingsSnapshot()
            val res = repository.restoreConfigurationFromJson(rawJson)
            res.fold(
                onSuccess = { outcome ->
                    val restoredSettings = preferencesRepository.getSettingsSnapshot()
                    upstreamDnsResolver.clearCache()
                    repository.syncRuntimeModeAndResolver(
                        restoredSettings.protectionMode,
                        restoredSettings
                    )
                    if (previousSettings.resolverConfig.enableIpv6 != restoredSettings.resolverConfig.enableIpv6 ||
                        previousSettings.excludedAppPackages != restoredSettings.excludedAppPackages
                    ) {
                        reloadTunnelIfConnected()
                    }
                    refreshRuleConflicts()
                    val summary = "Restored ${outcome.restoredRules} custom rules."
                    val dropped = if (outcome.rejectedRules.isEmpty()) "" else
                        " ${outcome.rejectedRules.size} rule(s) could not be restored."
                    showFeedback(summary + dropped)
                },
                onFailure = { err ->
                    showFeedback("Restore failed: ${err.message}")
                }
            )
        }
    }

    private fun reloadTunnelIfConnected() {
        val currentStatus = vpnState.value.status
        if (currentStatus == com.adshield.pro.domain.model.VpnStatus.CONNECTED ||
            currentStatus == com.adshield.pro.domain.model.VpnStatus.PAUSED
        ) {
            sendVpnServiceCommand(AdShieldVpnService.ACTION_RELOAD_TUNNEL_CONFIG)
        }
    }
}
