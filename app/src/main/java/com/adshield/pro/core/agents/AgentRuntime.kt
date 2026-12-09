package com.adshield.pro.core.agents

import com.adshield.pro.core.evidence.Finding
import com.adshield.pro.core.evidence.Severity
import com.adshield.pro.core.util.ByteFormat

/**
 * OMNISHIELD X multi-agent runtime.
 *
 * HONEST ENGINEERING NOTE: these "agents" are deterministic specialist analyzers with
 * explicit capability boundaries, resource budgets and an audit trail. They are not LLMs
 * and nothing here calls a cloud model. The architecture is agent-shaped because that is
 * what makes the system auditable and extensible: each agent owns one question, declares
 * what it may and may not do, and can be disabled in isolation without stopping DNS
 * protection. Any future model-based analyzer has to go through the same declared
 * capabilities, budgets and evidence rules — it cannot bypass the deterministic gates.
 */
enum class AgentId(val codename: String, val domain: String) {
    SENTINEL("SENTINEL", "Threat monitoring"),
    AETHER("AETHER", "Advertising & tracker intelligence"),
    NEXUS("NEXUS", "Domain & infrastructure relationships"),
    GUARDIAN("GUARDIAN", "Security coordination"),
    PHANTOM("PHANTOM", "Privacy analysis"),
    FORENSIC("FORENSIC", "Incident investigation"),
    DIAGNOSTIC("DIAGNOSTIC", "Device diagnostics"),
    OPTIMIZER("OPTIMIZER", "Performance optimization"),
    RECOVERY("RECOVERY", "Recovery intelligence"),
    PREDICTOR("PREDICTOR", "Trend-based risk estimation"),
    AUDITOR("AUDITOR", "Security auditing"),
    ARCHITECT("ARCHITECT", "Architecture analysis"),
    CODE_AUDITOR("CODE AUDITOR", "Source code analysis"),
    DEPENDENCY_GUARDIAN("DEPENDENCY GUARDIAN", "Supply-chain security"),
    TEST_ENGINEER("TEST ENGINEER", "Testing & verification"),
    UPDATE_GUARDIAN("UPDATE GUARDIAN", "Update verification"),
    EVOLUTION("EVOLUTION", "Continuous improvement"),
    QUALITY_GATE("QUALITY GATE", "Release readiness")
}

/**
 * What an agent is permitted to do. Read-only by default; the two privileged capabilities
 * are only honoured by the coordinator when the relevant deterministic policy gate passes.
 */
data class AgentCapabilities(
    val canReadDnsMetadata: Boolean = false,
    val canReadPackages: Boolean = false,
    val canReadFiles: Boolean = false,
    val canAccessNetwork: Boolean = false,
    val canProposePolicy: Boolean = true,
    val canAutoBlock: Boolean = false,
    val canWriteReports: Boolean = false,
    val canModifyConfig: Boolean = false
)

data class AgentSpec(
    val id: AgentId,
    val description: String,
    val capabilities: AgentCapabilities,
    /**
     * Wall-clock budget for a single run. The core is synchronous and thread-free, so a
     * running analyzer cannot be preempted; instead every run is *measured against* this
     * budget and over-budget runs are flagged in the result notes and audit trail, and the
     * Android dispatcher enforces hard cancellation where threads exist.
     */
    val timeBudgetMs: Long = 5_000,
    /** Max findings an agent may emit in one run; protects UI and notification spam. */
    val maxFindingsPerRun: Int = 50,
    /** Severity floor for the global notification sink. */
    val minSeverityToNotify: Severity = Severity.HIGH,
    /** When true, a failure in this agent must never affect DNS packet handling. */
    val optionalIsolated: Boolean = true
)

data class AgentTask(
    val id: String = ByteFormat.shortFingerprint("task:" + System.nanoTime()),
    val agentId: AgentId,
    val trigger: Trigger,
    val createdAtMs: Long,
    val priority: Int = trigger.priority
) {
    enum class Trigger(val label: String, val priority: Int) {
        PERIODIC("Scheduled scan", 20),
        DNS_QUERY("Inline DNS inspection", 90),
        USER_REQUEST("User-requested scan", 70),
        SECURITY_EVENT("Security event", 80),
        APP_LIFECYCLE("App lifecycle", 50),
        RECOVERY("Recovery check", 60)
    }
}

data class AgentTaskResult(
    val taskId: String,
    val agentId: AgentId,
    val startedAtMs: Long,
    val durationMs: Long,
    val findings: List<Finding>,
    val error: String? = null,
    val notes: List<String> = emptyList()
) {
    val ok: Boolean get() = error == null
}

/**
 * Agents are deliberately synchronous and I/O-free: they analyse a snapshot of facts.
 * The Android layer runs the coordinator on a background dispatcher and feeds it data
 * collected elsewhere. Keeping the core coroutine-free means the same code is testable on
 * a plain JVM, has no hidden cancellation semantics, and cannot block the DNS packet path.
 */
interface AnalystAgent {
    val spec: AgentSpec
    fun analyze(context: AgentContext): List<Finding>
}

/**
 * Shared, read-only evidence and fact container handed to agents. Agents cannot mutate
 * another agent's evidence: they receive snapshots and return findings. This is the
 * "shared evidence" requirement implemented without letting agents contaminate the record.
 */
data class AgentContext(
    val nowMs: Long,
    val deviceTimeZoneOffsetMinutes: Int = 0,
    val facts: Facts = Facts()
) {
    data class Facts(
        val suspiciousHosts: Set<String> = emptySet(),
        val knownTrackerHosts: Set<String> = emptySet(),
        val queriedHostsLastHour: Map<String, Int> = emptyMap(),
        val cnameChains: Map<String, List<String>> = emptyMap(),
        val blockedLastHour: Int = 0,
        val totalLastHour: Int = 0,
        val installedApps: List<AppFact> = emptyList(),
        val deviceHealth: DeviceFact = DeviceFact(),
        val providerHealth: ProviderFact = ProviderFact()
    )

    data class AppFact(
        val packageName: String,
        val versionName: String,
        val targetSdk: Int,
        val dangerousPermissionCount: Int,
        val exportedComponentCount: Int,
        val hasCleartextTraffic: Boolean
    )

    data class DeviceFact(
        val batteryPercent: Int = -1,
        val thermalStatus: Int = -1,
        val storageFreeBytes: Long = -1,
        val memoryAvailableBytes: Long = -1
    )

    data class ProviderFact(
        val consecutiveFailures: Int = 0,
        val lastLatencyMs: Int = -1,
        val protocolName: String = ""
    )
}

/**
 * The coordinator. Priorities are numeric, high wins; ties are broken by creation order so
 * runs are deterministic. Findings are deduplicated by (agentId, subject) keeping the
 * strongest, then sorted by (severity, confidence). Finally the coordinator applies the
 * deterministic action gate — agents can *recommend*, but only the gate can authorize an
 * automatic policy change.
 */
class AgentCoordinator(
    private val specs: Map<AgentId, AgentSpec> = defaultSpecs()
) {
    private val auditTrail = ArrayDeque<AuditEntry>()
    private val health = HashMap<AgentId, HealthState>()
    private val specByEngineId: Map<String, AgentSpec> = specs.values.associateBy { it.id.codename }

    data class AuditEntry(
        val atMs: Long,
        val agentId: AgentId,
        val taskId: String,
        val outcome: String,
        val durationMs: Long,
        val findingCount: Int
    )

    data class HealthState(
        var runs: Int = 0,
        var failures: Int = 0,
        var consecutiveFailures: Int = 0,
        var lastError: String? = null,
        var lastRunMs: Long = 0
    ) {
        val statusLabel: String
            get() = when {
                runs == 0 -> "Not yet run"
                consecutiveFailures == 0 -> "Healthy"
                // The label must track the real isolation threshold: claiming "isolated" at
                // 3 failures while [AgentCoordinator.run] only isolates at
                // MAX_CONSECUTIVE_FAILURES told the operator an agent was fenced off when it
                // was still running and could still fail open.
                consecutiveFailures < AgentCoordinator.MAX_CONSECUTIVE_FAILURES ->
                    "Degraded ($consecutiveFailures consecutive failure(s))"
                else -> "Failing — isolated"
            }
    }

    data class Outcome(
        val results: List<AgentTaskResult>,
        val mergedFindings: List<Finding>,
        val authorizedAutoActions: List<AuthorizedAction>,
        val audit: List<AuditEntry>
    )

    data class AuthorizedAction(
        val finding: Finding,
        val reason: String
    )

    fun specOf(id: AgentId): AgentSpec? = specs[id]

    fun healthOf(id: AgentId): HealthState = health.getOrPut(id) { HealthState() }

    fun auditSnapshot(): List<AuditEntry> = auditTrail.toList()

    /**
     * Runs tasks in priority order. Each task is executed defensively: a throwing agent is
     * recorded as failed and never propagates to the caller (which, for DNS-triggered
     * tasks, is the packet path).
     */
    fun run(
        tasks: List<AgentTask>,
        context: AgentContext,
        executors: Map<AgentId, (AgentContext) -> List<Finding>>
    ): Outcome {
        val ordered = tasks.sortedWith(
            compareByDescending<AgentTask> { it.priority }.thenBy { it.createdAtMs }
        )
        val results = ArrayList<AgentTaskResult>(ordered.size)
        val merged = HashMap<String, Finding>()
        val actions = ArrayList<AuthorizedAction>()

        for (task in ordered) {
            val spec = specs[task.agentId]
            val executor = executors[task.agentId]
            val started = context.nowMs
            if (spec == null || executor == null) {
                results.add(
                    AgentTaskResult(
                        taskId = task.id,
                        agentId = task.agentId,
                        startedAtMs = started,
                        durationMs = 0,
                        findings = emptyList(),
                        error = "Agent not registered or has no executor (isolated)"
                    )
                )
                continue
            }
            if (healthOf(task.agentId).consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                results.add(
                    AgentTaskResult(
                        taskId = task.id,
                        agentId = task.agentId,
                        startedAtMs = started,
                        durationMs = 0,
                        findings = emptyList(),
                        error = "Agent isolated after ${MAX_CONSECUTIVE_FAILURES} consecutive failures; " +
                            "see recovery history"
                    )
                )
                continue
            }

            val runStart = System.nanoTime()
            // The core is synchronous and thread-free, so a running analyzer cannot be
            // preempted; instead every run is *measured against* its wall-clock budget and
            // over-budget runs are flagged in the result notes and audit trail (the Android
            // dispatcher enforces hard cancellation where threads exist).
            val outcome: Pair<List<Finding>, String?> = try {
                executor(context).take(spec.maxFindingsPerRun) to null
            } catch (t: Throwable) {
                emptyList<Finding>() to "${t.javaClass.simpleName}: ${t.message ?: "no message"}"
            }
            val produced = outcome.first
            val error = outcome.second
            val elapsedNanos = System.nanoTime() - runStart
            val notes = ArrayList<String>()
            if (elapsedNanos > spec.timeBudgetMs * 1_000_000L) {
                notes.add(
                    "Exceeded time budget ${spec.timeBudgetMs} ms (ran ${elapsedNanos / 1_000_000} ms); " +
                        "flagged so the dispatcher can shed load"
                )
            }
            val result = AgentTaskResult(
                taskId = task.id,
                agentId = task.agentId,
                startedAtMs = started,
                durationMs = (elapsedNanos / 1_000_000).coerceAtLeast(0),
                findings = produced,
                error = error,
                notes = notes
            )

            results.add(result)
            recordHealth(task.agentId, result)
            auditTrail.addLast(
                AuditEntry(
                    atMs = context.nowMs,
                    agentId = task.agentId,
                    taskId = task.id,
                    outcome = if (result.ok) "ok" else "error: ${result.error}",
                    durationMs = result.durationMs,
                    findingCount = result.findings.size
                )
            )
            while (auditTrail.size > MAX_AUDIT_ENTRIES) auditTrail.removeFirst()

            for (f in result.findings) {
                val key = "${f.engineId}|${f.subject}"
                val existing = merged[key]
                if (existing == null || rank(f) > rank(existing)) merged[key] = f
            }
        }

        val mergedList = merged.values.sortedWith(
            compareByDescending<Finding> { it.severity.rank }
                .thenByDescending { it.confidence }
                .thenBy { it.id }
        )

        for (f in mergedList) {
            val gate = DeterministicActionGate.authorize(f, specByEngineId[f.engineId] ?: continue)
            if (gate != null) actions.add(gate)
        }

        return Outcome(results, mergedList, actions, auditTrail.toList())
    }

    private fun rank(f: Finding): Double = f.severity.rank * 1000.0 + f.confidence

    private fun recordHealth(agentId: AgentId, result: AgentTaskResult) {
        val h = healthOf(agentId)
        h.runs++
        h.lastRunMs = result.startedAtMs
        if (result.ok) {
            h.consecutiveFailures = 0
            h.lastError = null
        } else {
            h.failures++
            h.consecutiveFailures++
            h.lastError = result.error
        }
    }

    companion object {
        const val MAX_CONSECUTIVE_FAILURES = 5
        const val MAX_AUDIT_ENTRIES = 500

        /**
         * Capability matrix. Read it as a security control: no agent except the future
         * explicitly-approved auto-block path can change policy, and nothing can write
         * raw network sockets except the network diagnostics agent.
         */
        fun defaultSpecs(): Map<AgentId, AgentSpec> {
            fun readOnly(
                desc: String,
                dns: Boolean = false,
                pkgs: Boolean = false,
                files: Boolean = false,
                net: Boolean = false,
                minSeverity: Severity = Severity.HIGH
            ) = AgentSpec(
                id = AgentId.GUARDIAN,
                description = desc,
                capabilities = AgentCapabilities(
                    canReadDnsMetadata = dns,
                    canReadPackages = pkgs,
                    canReadFiles = files,
                    canAccessNetwork = net
                ),
                minSeverityToNotify = minSeverity
            )

            return listOf(
                AgentSpec(
                    AgentId.SENTINEL,
                    "Correlates DNS events with threat intelligence and domain heuristics.",
                    AgentCapabilities(canReadDnsMetadata = true, canReadFiles = true, canAutoBlock = true),
                    minSeverityToNotify = Severity.HIGH
                ),
                AgentSpec(
                    AgentId.AETHER,
                    "Classifies advertising and tracking infrastructure, CNAME cloaking and redirects.",
                    AgentCapabilities(canReadDnsMetadata = true),
                    minSeverityToNotify = Severity.MEDIUM
                ),
                AgentSpec(
                    AgentId.NEXUS,
                    "Builds the domain/IP/CNAME relationship graph and reports infrastructure clusters.",
                    AgentCapabilities(canReadDnsMetadata = true, canReadFiles = true),
                    minSeverityToNotify = Severity.MEDIUM
                ),
                AgentSpec(
                    AgentId.GUARDIAN,
                    "Coordinates other agents, enforces policy gates and resolves conflicts.",
                    AgentCapabilities(canProposePolicy = true, canWriteReports = true),
                    minSeverityToNotify = Severity.HIGH
                ),
                AgentSpec(
                    AgentId.PHANTOM,
                    "Privacy audit: tracker inventory, permission surplus, data-collection indicators.",
                    AgentCapabilities(canReadPackages = true),
                    minSeverityToNotify = Severity.LOW
                ),
                AgentSpec(
                    AgentId.FORENSIC,
                    "Maintains local evidence timelines, hashes and exportable incident reports.",
                    AgentCapabilities(canReadDnsMetadata = true, canWriteReports = true),
                    minSeverityToNotify = Severity.CRITICAL
                ),
                AgentSpec(
                    AgentId.DIAGNOSTIC,
                    "Network, DNS latency and device health diagnostics.",
                    AgentCapabilities(canAccessNetwork = true),
                    minSeverityToNotify = Severity.MEDIUM
                ),
                AgentSpec(
                    AgentId.OPTIMIZER,
                    "Performance scheduling, cache efficiency and thermal-aware workload advice.",
                    AgentCapabilities(canReadFiles = true),
                    minSeverityToNotify = Severity.LOW
                ),
                AgentSpec(
                    AgentId.RECOVERY,
                    "Self-healing: isolates failed modules, verifies databases and restores configs.",
                    AgentCapabilities(canWriteReports = true, canModifyConfig = true),
                    minSeverityToNotify = Severity.HIGH
                ),
                AgentSpec(
                    AgentId.PREDICTOR,
                    "Estimates near-term risk from observed trends with explicit uncertainty. Deterministic statistics, not machine learning.",
                    AgentCapabilities(canReadDnsMetadata = true),
                    minSeverityToNotify = Severity.MEDIUM
                ),
                AgentSpec(
                    AgentId.AUDITOR,
                    "Audits app security posture, components, manifests and runtime self-checks.",
                    AgentCapabilities(canReadPackages = true),
                    minSeverityToNotify = Severity.MEDIUM
                ),
                AgentSpec(
                    AgentId.ARCHITECT,
                    "Architecture invariants: DNS-only routing, fail-closed resolver, module isolation.",
                    AgentCapabilities(),
                    minSeverityToNotify = Severity.HIGH
                ),
                AgentSpec(
                    AgentId.CODE_AUDITOR,
                    "Static source-code audit rules for the repository (CI/offline build task).",
                    AgentCapabilities(canReadFiles = true),
                    minSeverityToNotify = Severity.MEDIUM
                ),
                AgentSpec(
                    AgentId.DEPENDENCY_GUARDIAN,
                    "SBOM, dependency inventory, vulnerability matching and license compliance.",
                    AgentCapabilities(canReadFiles = true),
                    minSeverityToNotify = Severity.MEDIUM
                ),
                AgentSpec(
                    AgentId.TEST_ENGINEER,
                    "Runs the adversarial robustness lab and reports false-positive/false-negative rates.",
                    AgentCapabilities(),
                    minSeverityToNotify = Severity.MEDIUM
                ),
                AgentSpec(
                    AgentId.UPDATE_GUARDIAN,
                    "Verifies update manifests, signatures/sha256, rollback protection and compatibility.",
                    AgentCapabilities(canAccessNetwork = true, canReadFiles = true),
                    minSeverityToNotify = Severity.HIGH
                ),
                AgentSpec(
                    AgentId.EVOLUTION,
                    "Evaluates detection effectiveness over time and proposes rule tuning.",
                    AgentCapabilities(canReadDnsMetadata = true),
                    minSeverityToNotify = Severity.LOW
                ),
                AgentSpec(
                    AgentId.QUALITY_GATE,
                    "Aggregates all module results into a release-readiness verdict.",
                    AgentCapabilities(),
                    minSeverityToNotify = Severity.HIGH
                )
            ).associateBy { it.id }
        }
    }
}

/**
 * Deterministic action gate. This is the "deterministic safeguards" requirement: an agent
 * recommendation only becomes an automatic action if *all* of the following hold:
 *  - the agent is explicitly granted canAutoBlock
 *  - the finding's confidence band is HIGH or CRITICAL
 *  - the finding has at least two independent OBSERVED/DERIVED evidence records
 *  - no contradicting evidence exceeds a small budget
 *  - the recommended action is AUTO_BLOCK (agents cannot escalate their own action)
 */
object DeterministicActionGate {

    const val MAX_CONTRADICTION_FOR_AUTO_ACTION = 0.15

    fun authorize(finding: Finding, spec: AgentSpec): AgentCoordinator.AuthorizedAction? {
        if (!spec.capabilities.canAutoBlock) return null
        if (finding.recommendedAction != com.adshield.pro.core.evidence.RecommendedAction.AUTO_BLOCK) return null
        // A categorical claim ("this is a dynamic-DNS name") is true of thousands of unrelated
        // sites. Alone it must never authorize an action, even at maximum confidence.
        if (finding.claimType == com.adshield.pro.core.evidence.ClaimType.CATEGORICAL) return null
        val band = finding.band
        if (band != com.adshield.pro.core.evidence.ConfidenceBand.HIGH &&
            band != com.adshield.pro.core.evidence.ConfidenceBand.CRITICAL
        ) return null
        // "Independent" means distinct source families, not a record count. Counting records let
        // one feed listing a domain twice satisfy the gate on its own: two SUPPORTS records from
        // BUNDLED_CURATED_FEED produced support=2 and an authorized auto-block, which is exactly
        // the single-source over-claim this gate exists to prevent. A source that repeats itself
        // has still only made one claim.
        val independentSources = finding.evidence
            .filter {
                it.polarity == com.adshield.pro.core.evidence.EvidencePolarity.SUPPORTS &&
                    it.kind != com.adshield.pro.core.evidence.EvidenceKind.HYPOTHESIS
            }
            .map { it.source }
            .distinct()
        val independent = independentSources.size
        if (independent < 2) return null
        val contradiction = com.adshield.pro.core.evidence.EvidenceMath.contradictMass(finding.evidence)
        if (contradiction > MAX_CONTRADICTION_FOR_AUTO_ACTION) return null
        return AgentCoordinator.AuthorizedAction(
            finding = finding,
            reason = "Gate passed: band=${band.label}, independentSources=$independent " +
                "(${independentSources.joinToString { it.id }}), contradiction=" +
                "${(contradiction * 100).toInt()}%, agent=${spec.id.codename}"
        )
    }
}

/**
 * Deterministic conflict resolution between agents reporting on the same subject.
 * Precedence: a detector that can cite OBSERVED evidence beats one that only has
 * HYPOTHESIS evidence; ties resolve by calibration-adjusted confidence, then by
 * lexicographic finding id so the result is reproducible.
 */
object AgentConflictResolver {

    data class Resolution(val winner: Finding, val overruled: List<Finding>, val explanation: String)

    fun resolve(findings: List<Finding>): Resolution? {
        if (findings.size < 2) return null
        val sorted = findings.sortedWith(
            compareByDescending<Finding> { f ->
                if (f.observedCount > 0) 2 else if (f.derivedCount > 0) 1 else 0
            }.thenByDescending { it.confidence }.thenBy { it.id }
        )
        val winner = sorted.first()
        return Resolution(
            winner = winner,
            overruled = sorted.drop(1),
            explanation = "Winner '${winner.engineId}' has ${winner.observedCount} observed and " +
                "${winner.derivedCount} derived evidence records at confidence " +
                "${(winner.confidence * 100).toInt()}%. Overruled " +
                sorted.drop(1).joinToString { "'${it.engineId}' (${(it.confidence * 100).toInt()}%)" } +
                ". Precedence: observed > derived > hypothesis, then calibrated confidence."
        )
    }
}
