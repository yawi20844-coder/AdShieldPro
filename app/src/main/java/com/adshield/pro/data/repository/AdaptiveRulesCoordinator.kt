package com.adshield.pro.data.repository

import com.adshield.pro.core.rules.AdaptiveConfig
import com.adshield.pro.core.rules.AdaptiveDecision
import com.adshield.pro.core.rules.AdaptiveRule
import com.adshield.pro.core.rules.AdaptiveRuleEngine
import com.adshield.pro.core.rules.HistoryEntry
import com.adshield.pro.core.rules.ProposalResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The app-side home of EV-006's adaptive rules (the engine itself is platform-free).
 *
 * Owns the single [AdaptiveRuleEngine] instance so the DNS path (service) and the UI
 * (view model) see the same state, serialises every mutation, and re-publishes snapshots
 * as [StateFlow]s for Compose. Nothing here invents rules: [proposeFromEvidence] is only
 * ever called from the behavioural analysis pipeline, and proposals block nothing until
 * the user consents.
 */
@Singleton
class AdaptiveRulesCoordinator @Inject constructor() {

    private val lock = Any()
    private val engine = AdaptiveRuleEngine(AdaptiveConfig(enabled = false))

    private val _rules = MutableStateFlow<List<AdaptiveRule>>(emptyList())
    val rules: StateFlow<List<AdaptiveRule>> = _rules.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()

    /**
     * The blocking decision for the DNS path. `enabled` mirrors the persisted
     * `adaptiveRulesEnabled` preference on every call, so flipping the switch is an
     * immediate rollback even for rules that are mid-probation.
     */
    fun decide(domain: String, nowMs: Long, enabled: Boolean): AdaptiveDecision = synchronized(lock) {
        engine.enabled = enabled
        engine.decide(domain, nowMs).also { publish() }
    }

    /**
     * Proposes a learned rule from behavioural evidence. Returns the rule id, or null
     * when the evidence was ignored (allowlisted, duplicate, or blank).
     */
    fun proposeFromEvidence(
        vendor: String,
        domain: String,
        provenance: String,
        nowMs: Long
    ): String? = synchronized(lock) {
        val result = engine.propose(vendor, listOf(domain), provenance, nowMs)
        publish()
        (result as? ProposalResult.Accepted)?.ruleId
    }

    /** Consent on = activate (probation); consent off = revoke with an honest reason. */
    fun setConsent(ruleId: String, consent: Boolean, nowMs: Long): Boolean = synchronized(lock) {
        val ok = if (consent) engine.activate(ruleId, true, nowMs)
        else engine.revoke(ruleId, nowMs, "consent withdrawn by the user")
        publish()
        ok
    }

    /** "It broke something" — immediate auto-revert, recorded in the audit trail. */
    fun reportBreakage(ruleId: String, nowMs: Long): Boolean = synchronized(lock) {
        val ok = engine.reportBreakage(ruleId, nowMs)
        publish()
        ok
    }

    private fun publish() {
        _rules.value = engine.ruleSnapshots()
        _history.value = engine.historySnapshot
    }
}
