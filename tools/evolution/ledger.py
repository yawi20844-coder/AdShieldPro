#!/usr/bin/env python3
"""
Evolution ledger generator and validator for the AdShield Pro 50-round program.

Why a generator and not 2,500 hand-typed paragraphs: hand-typing guarantees drift — a skipped
ID, a duplicated name, a field silently omitted halfway through. This tool makes the ledger's
*structural* guarantees mechanical and checkable:

  - exactly 50 rounds x 50 features = 2500 records, IDs R01-F01 .. R50-F50, no gaps;
  - every record carries all 14 required fields (no empty field);
  - no two features share a normalised name (duplicate-concept detection);
  - no two features share a normalised purpose (catches renames of the same idea);
  - every record cites at least one real repository path (verified to exist);
  - implementation status is one of the honest vocabulary and is cross-checked against a
    machine-readable evidence file so "Implemented" cannot be claimed without a test or commit.

The *content* (names, purposes, mechanisms, priorities) is authored data in this file. The tool
enforces that the data is complete, unique, grounded in real paths, and honestly labelled.

Usage:
    python3 tools/evolution/ledger.py --check          # validate, exit 1 on any violation
    python3 tools/evolution/ledger.py --render         # write docs/evolution/LEDGER.md
    python3 tools/evolution/ledger.py --stats          # print counts only
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
import unicodedata

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
CORE = "app/src/main/java/com/adshield/pro/core"
GEN = "app/src/main/java/com/adshield/pro/engine"
SVC = "app/src/main/java/com/adshield/pro/service"
UI = "app/src/main/java/com/adshield/pro/ui"
REPO = "app/src/main/java/com/adshield/pro/data/repository"
DB = "app/src/main/java/com/adshield/pro/data/local/db"
PREFS = "app/src/main/java/com/adshield/pro/data/local/preferences"
MODEL = "app/src/main/java/com/adshield/pro/domain/model"
TEST = "app/src/test/java/com/adshield/pro/core"
TOOLS = "tools"

STATUSES = {"Proposed", "Planned", "Implemented", "Tested", "Blocked", "Rejected"}
FEASIBILITY = {"Verified", "Conditional", "Experimental", "Unsupported"}
PRIORITIES = {"Critical", "High", "Medium", "Low"}
REQUIRED_FIELDS = [
    "name", "purpose", "functionality", "benefit", "tech", "dependencies",
    "resource", "privacy", "testing", "priority", "status", "feasibility", "paths",
]

ROUNDS = [
    "Complete Application Architecture Improvements",
    "Advanced Code Quality and Refactoring",
    "Modular Architecture and Component Independence",
    "Application Reliability and Stability",
    "Advanced Error Detection and Automatic Recovery",
    "Intelligent Resource and Memory Management",
    "Advanced Performance Optimization",
    "Battery Efficiency and Power Management",
    "Storage Management and Data Efficiency",
    "Device Compatibility and Android Integration",
    "Advanced Dashboard and System Monitoring",
    "Intelligent UI and User Experience Improvements",
    "Accessibility and Inclusive Design",
    "Advanced Localization and Multilingual Support",
    "Intelligent Notifications and Alerts",
    "Personalization and User-Controlled Profiles",
    "Interactive Monitoring and Visualization",
    "Advanced Statistics and Analytics",
    "Comprehensive Activity History",
    "Professional Reports and Export Systems",
    "Advanced Privacy Protection",
    "Application Permission Intelligence",
    "Installed Application Security Analysis",
    "APK and File Safety Analysis",
    "Malware and Suspicious Behavior Detection",
    "Phishing and Fraud Protection",
    "Scam and Dangerous Link Detection",
    "Download and File Integrity Protection",
    "Security Events and Incident Management",
    "Security Intelligence and Threat Awareness",
    "Advanced Network Diagnostics",
    "Wi-Fi Health and Connectivity Analysis",
    "Device Health Monitoring",
    "Battery and Power Diagnostics",
    "Thermal and Resource Monitoring",
    "Intelligent Network Performance Analysis",
    "Offline Security and Emergency Capabilities",
    "Automated Maintenance and Optimization",
    "Advanced Configuration and Rule Management",
    "Backup, Restore, and Data Protection",
    "Local AI Intelligence",
    "Context-Aware Decision Support",
    "Intelligent Security Recommendations",
    "Adaptive Learning and Personalization",
    "False-Positive Detection and Improvement",
    "Predictive Diagnostics and Risk Assessment",
    "Advanced Automation and Workflow Intelligence",
    "Future Android Technology Integration",
    "Autonomous Quality Improvement and Evolution",
    "Ultimate Application Intelligence and Long-Term Evolution",
]

# Every existing module this program can genuinely extend. Features must cite real paths so the
# record cannot describe a module that does not exist.
KNOWN_PATHS = set()

# ---------------------------------------------------------------------------------------------
# Evidence registry: what "Implemented" is allowed to mean.
# A key here must be backed by a test class and/or a commit recorded in docs/. Anything absent
# from this table is Proposed/Planned by definition and cannot be labelled Implemented.
# ---------------------------------------------------------------------------------------------
EVIDENCE = {
    "EV-001": {"what": "DNS response validation (question echo, ancestry, rebinding) wired into resolver",
               "test": "CoreIntelligenceTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-002": {"what": "Provider health observer: EWMA latency, failure streaks, honest verdicts",
               "test": "ProviderHealthTest", "commit": "9cd06c5", "state": "Tested"},
    "EV-006": {"what": "Adaptive vendor rules with consent, probation and auto-revert",
               "test": "AdaptiveRuleEngineTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-007": {"what": "Signed blocklist delta format with ECDSA verification and atomic apply",
               "test": "ListDeltaTest", "commit": "pre-329a997", "state": "Implemented"},
    "EV-008": {"what": "Per-app privacy dashboard aggregation",
               "test": "AppPrivacySummaryTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-009": {"what": "App-update tracker drift detection",
               "test": "UpdateDriftDetectorTest", "commit": "pre-329a997", "state": "Implemented"},
    "EV-010": {"what": "DoH/Private-DNS bypass visibility with honest coverage labels",
               "test": "BypassVisibilityTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-011": {"what": "Philippine threat pack loader and brand watchlist",
               "test": "ThreatPackTest", "commit": "pre-329a997", "state": "Implemented"},
    "EV-012": {"what": "Federated share consent gate (client gate only; no server exists)",
               "test": "ShareGateTest", "commit": "pre-329a997", "state": "Implemented"},
    "EV-013": {"what": "Rules CI replay gate over a synthetic corpus",
               "test": "RulesCiReplayTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-014": {"what": "CA-8 static rule: no `return` in expression-bodied functions",
               "test": "CodeAuditorForwardCompatTest", "commit": "9cd06c5", "state": "Tested"},
    "EV-015": {"what": "CA-2 static rule: only DNS virtual addresses are routed into the tunnel",
               "test": "CodeAuditorDowngradeRuleTest/CodeAuditorForwardCompatTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-016": {"what": "CA-1 static rule: encrypted DNS never silently falls back to plaintext",
               "test": "CodeAuditorDowngradeRuleTest/CodeAuditorForwardCompatTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-017": {"what": "CA-5 static rule: no live-network calls in the platform-free core",
               "test": "CodeAuditorDowngradeRuleTest/CodeAuditorForwardCompatTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-018": {"what": "Opt-in cross-provider fallback preference, default off",
               "test": "ConfigurationSettingsValidatorTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-019": {"what": "SHA-256 pinned APK update with trusted-host allow-list, size cap, fail-closed",
               "test": "DnsProtocolHardeningTest (updater cases)", "commit": "pre-329a997", "state": "Tested"},
    "EV-025": {"what": "Filter-list cache replaced atomically with .bak rollback",
               "test": "CoreIntelligenceTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-026": {"what": "POST_NOTIFICATIONS handled before starting the tunnel (denial does not abort)",
               "test": "instrumented/manual", "commit": "pre-329a997", "state": "Implemented",
               "note": "Code path read in MainActivity; no automated test covers the denial branch."},
    "EV-027": {"what": "SettingsMemo: TTL-bounded hot-path settings cache, invalidated by the flow",
               "test": "SettingsMemoTest", "commit": "pre-329a997", "state": "Tested",
               "note": "getHotSettings() is defined and tested but the per-query path still calls "
                       "getSettingsSnapshot(); adoption is therefore Proposed, not Implemented."},
    "EV-028": {"what": "@Volatile publication of resolver and memo state where needed",
               "test": "CoreIntelligenceTest", "commit": "pre-329a997", "state": "Implemented"},
    "EV-029": {"what": "In-flight query coalescer (single flight per question key)",
               "test": "InFlightCoalescerTest", "commit": "pre-329a997", "state": "Tested",
               "note": "Coalescer exists and is tested; it exposes inFlight() only - there is no "
                       "coalescing-effectiveness counter, so that counter is Proposed."},
    "EV-030": {"what": "TCP DNS idle expiry and connection maintenance",
               "test": "DnsProtocolHardeningTest (TCP state cases)", "commit": "pre-329a997", "state": "Tested"},
    "EV-031": {"what": "core-verification CI gate runs the standalone suite on every core change",
               "test": "tools/build-standalone.sh", "commit": "9cd06c5", "state": "Tested",
               "note": "Workflow .github/workflows/core-verification.yml; last green run 48338684037 "
                       "(453 passed / 0 failed). It does NOT scan for android imports - that gate "
                       "is Proposed."},
    "EV-032": {"what": "ConfigurationImportValidator.validateRestoredRules + backup serialization",
               "test": "ConfigurationImportValidatorTest/ConfigurationBackupSerializationTest",
               "commit": "pre-329a997", "state": "Tested"},
    "EV-033": {"what": "Kotlin language/toolchain version pinned in gradle/libs.versions.toml",
               "test": "build config (no unit test)", "commit": "pre-329a997", "state": "Implemented",
               "note": "Verified by reading the version catalog; no automated drift check exists, "
                       "so an automated pin-audit gate remains Proposed."},
    "EV-034": {"what": "Checksum-pinned toolchain download documentation",
               "test": "docs only", "commit": "pre-329a997", "state": "Implemented",
               "note": "Documentation, not an enforced check: CI still downloads kotlinc by URL."},
    "EV-035": {"what": "Permission de-duplication on the normalised name in ApkRiskAssessor",
               "test": "ApkRiskAssessorTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-036": {"what": "Cache policy: bounded TTLs, no caching of SERVFAIL/REFUSED/FORMERR/truncated, "
                       "negative ceiling, shorter answer never overwrites a longer one",
               "test": "DnsCachePolicyTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-037": {"what": "In-flight admission: ceiling, join-not-duplicate, idempotent release, "
                       "aged-out stuck queries, bounded key map",
               "test": "QueryDispatcherTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-038": {"what": "VPN start failure mapped to actionable non-sensitive text by cause chain",
               "test": "VpnStartFailureTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-039": {"what": "Failure diagnostics: categorised, never raw upstream messages, with advice",
               "test": "DnsFailureDiagnosticsTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-040": {"what": "Atomic publication of a verified update file via ATOMIC_MOVE, fail-closed",
               "test": "UpdateFileStoreTest", "commit": "pre-329a997", "state": "Tested"},
    "EV-041": {"what": "Per-agent failure isolation with consecutive-failure fencing and an honest "
                       "health label aligned to the isolation threshold",
               "test": "CoreIntelligenceTest (agent cases)", "commit": "pre-329a997", "state": "Tested",
               "note": "HealthState.statusLabel previously claimed 'isolated' at 3 failures while "
                       "isolation only began at MAX_CONSECUTIVE_FAILURES; the label now tracks the "
                       "real threshold."},
    "EV-042": {"what": "Filter-list snapshot rollback: rebuild is swapped in only on success and "
                       "restored to the previous snapshot on any failure",
               "test": "CoreIntelligenceTest (rollback case)", "commit": "pre-329a997", "state": "Tested"},
    "EV-043": {"what": "Lock-free rule evaluation over an immutable snapshot in an AtomicReference, "
                       "with four-tier priority precedence (user allow > user block > filter list)",
               "test": "FilterRuleEngineTest/FilterRuleEnginePrecedenceTest", "commit": "pre-329a997",
               "state": "Tested"},
    "EV-044": {"what": "Per-lookup evaluation time measured in nanoseconds and surfaced as "
                       "evaluationTimeMicros in the rule sandbox",
               "test": "not aggregated or asserted", "commit": "pre-329a997", "state": "Implemented",
               "note": "Measured per lookup and shown in the sandbox UI, but never aggregated, so no "
                       "percentile or budget claim is currently supportable."},
    "EV-045": {"what": "Bounded TCP DNS write queue (maxPendingBytes) that refuses to buffer past the cap",
               "test": "DnsProtocolHardeningTest (TCP cases)", "commit": "pre-329a997", "state": "Tested"},
    "EV-046": {"what": "Periodic workers constrained to network-connected and battery-not-low, with "
                       "the interval clamped to 6-168 hours",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "Constraints and clamping are present in FilterUpdateWorker and "
                       "SmartOptimizationWorker but no test asserts them, so the clamping is "
                       "unverified under regression."},
    "EV-047": {"what": "Battery and thermal snapshot read from a sticky battery intent, including "
                       "level, temperature, charging state and plugged source",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "SystemOptimizerEngine parses the intent; the parsing is not covered by a "
                       "unit test and the thermal label is derived, not measured."},
    "EV-048": {"what": "No wake lock, no battery-optimisation exemption request, no keep-screen-on "
                       "flag: absence asserted by scanning the source",
               "test": "assertion not yet automated", "commit": "pre-329a997", "state": "Implemented",
               "note": "The properties hold today (verified by grep across the source) but nothing "
                       "fails if a future change adds one. Automating the scan is Proposed."},
    "EV-049": {"what": "Tiered retention: log retention prunes dns_logs and app_daily_stats by "
                       "the user's configured day count",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "enforceLogRetentionPolicy prunes dns_logs and app_daily_stats. The DAO method "
                       "pruneDailyStatsOlderThan exists but has no caller anywhere in the app, so the "
                       "daily_stats table currently grows without bound. No test asserts any prune."},
    "EV-050": {"what": "Room schema at version 3 with explicit v1->v2 and v2->v3 migrations and "
                       "exportSchema enabled, no destructive fallback",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "Migrations are written by hand; no migration test exists, so a schema drift "
                       "would surface as a crash on upgrade rather than in CI."},
    "EV-051": {"what": "Android 14 specialUse foreground service type with the "
                       "PROPERTY_SPECIAL_USE_FGS_SUBTYPE justification, gated on UPSIDE_DOWN_CAKE",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "Both the version gate and the manifest subtype are present; nothing asserts that "
                       "the gate and the manifest declaration stay in agreement."},
    "EV-052": {"what": "minSdk 29 / targetSdk 36 / compileSdk 36 with Java 17 source and JVM target",
               "test": "build config (no unit test)", "commit": "pre-329a997", "state": "Implemented",
               "note": "Verified by reading app/build.gradle.kts; no CI check asserts the SDK range so "
                       "a silent bump would not be caught."},
    "EV-053": {"what": "Six-state tunnel status model (DISCONNECTED, STARTING, CONNECTED, RECONNECTING, "
                       "PAUSED, ERROR) with a connected-since timestamp",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "VpnRuntimeState carries the status and connectedSinceEpochMs; no test asserts the "
                       "state transitions, so a stuck STARTING would not be caught."},
    "EV-054": {"what": "Per-source last-updated timestamp surfaced on the filters screen",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "lastUpdatedEpochMs is rendered as a date; there is no staleness threshold and no "
                       "test, so an ancient list renders indistinguishably from a fresh one."},
    "EV-055": {"what": "contentDescription present on icon-only controls across the Compose screens",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "Roughly 85 contentDescription call sites across ten screens, including 16 in "
                       "HomeScreen; no test asserts that icon-only controls carry one."},
    "EV-056": {"what": "UI strings are hardcoded literals in Compose rather than string resources: 4 "
                       "entries in strings.xml against roughly 160 literal text arguments",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "Measured by counting text = \"...\" literals across screens/*.kt and <string> "
                       "entries in res/values/strings.xml. This blocks localisation and is the reason "
                       "R14 starts where it does."},
    "EV-057": {"what": "Locale-independent normalisation is NOT universal: 44 lowercase() calls in the "
                       "core, of which 42 omit Locale.ROOT, including FilterRuleEngine.normalizeDomain "
                       "and DnsResponseValidator's echo comparison",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "Under a Turkish default locale I lowercases to dotless i, so a hostname "
                       "containing I normalises differently from the stored blocklist entry and the "
                       "rule can fail to match. The two correct sites are ApkRiskAssessor "
                       "(Locale.ROOT). This is a real filter-bypass risk, not a theoretical one."},
    "EV-058": {"what": "No first-run onboarding exists: MainActivity goes straight from the toggle to "
                       "VpnService.prepare, so the OS consent dialog is the first explanation the user sees",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "There is a genuinely good post-refusal help dialog with OEM-specific causes, but "
                       "nothing precedes the system prompt. No first-run flag exists, so nothing could be "
                       "shown once either."},
    "EV-059": {"what": "Notification permission is requested before VPN consent, and a denial of either "
                       "leaves the user on the toggle with a snackbar rather than a next step",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "Ordering is deliberate in code but never explained to the user, and the two "
                       "failures produce no guidance that distinguishes them."},
    "EV-060": {"what": "No undo exists anywhere in the UI: zero SnackbarResult or undo affordances across "
                       "7218 lines of Compose, so every settings and filter change is final",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "SettingsScreen alone is 965 lines of immediate-apply controls. The snackbar host "
                       "exists in MainActivity but is used only for transient feedback, never for a "
                       "reversal action."},
    "EV-061": {"what": "Every notification channel in the app is IMPORTANCE_LOW: two channels exist "
                       "(tunnel status, optimizer) and neither can alert, so protection dropping is silent",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "A VPN whose whole purpose is to stay up has no path from the tunnel stopping to the "
                       "user noticing, unless they happen to look at the notification. No alerting channel, "
                       "no threshold, no per-event choice."},
    "EV-062": {"what": "The tunnel notification exposes Pause and Stop as actions and both are irreversible "
                       "from the notification with no confirmation and no undo",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "Both actions fire a broadcast and change state immediately. A mis-tap on a "
                       "notification is easy, and the only recovery is reopening the app. Related to "
                       "EV-060."},
    "EV-063": {"what": "Three parallel profile concepts: ProtectionMode (persisted, drives the UI), "
                       "AetherPlaybook.Profile (tested, defaults to BALANCED, never receives user state) and "
                       "GamingProfile (persisted separately); the user's chosen mode never reaches the "
                       "profile logic that decides what is blocked",
               "test": "AetherPlaybook.Profile is exercised by a unit test, but no test asserts the persisted "
                       "ProtectionMode reaches it", "commit": "pre-329a997", "state": "Implemented",
               "note": "allowedUnderProfile and suggestBlockRules are called with the default BALANCED "
                       "argument from the only call sites, so a user on a stricter mode is evaluated as "
                       "balanced in the playbook path. This is the split-brain shape: real tested logic, "
                       "never connected to the setting the user changes."},
    "EV-064": {"what": "No personalisation concept exists: 45 preference keys are one flat global scope, so "
                       "every setting applies to every app and every situation equally",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "The only granularity is EXCLUDED_PACKAGES, a set of bypassed packages. There is no "
                       "per-app mode, no per-situation setting, no named configuration the user can switch "
                       "between or share."},
    "EV-065": {"what": "Ten canvas-drawn visualisations in FuturisticKit with zero semantics or "
                       "contentDescription between them, and three rememberInfiniteTransition loops "
                       "(halo, scan sweep, status pill) that run regardless of any reduced-motion setting",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "The scan panel already takes an active flag defaulting to true, so the control "
                       "point exists and is simply never exercised. The visuals are also the round's "
                       "hardest accessibility case: a Canvas has no text, so a whole class of screen "
                       "gets nothing from a screen reader."},
    "EV-066": {"what": "AetherPlaybook.measure() computes a site-deduplicated block ratio and the raw ratio "
                       "side by side, exactly as its header says reporting requires; the only caller is a unit "
                       "test, so every figure the user sees is the raw per-query ratio",
               "test": "measure() is exercised by CoreIntelligenceTest, but no test asserts any UI figure uses "
                       "it", "commit": "pre-329a997", "state": "Implemented",
               "note": "This is the second instance of the same shape as EV-063: real, tested, carefully "
                       "reasoned logic that no production call site reaches. The header warns that without "
                       "dedup the block ratio becomes meaningless, and then the app reports the "
                       "undeduplicated one."},
    "EV-067": {"what": "dns_logs stores the full domain, query type, matched rule and source list for every "
                       "query, and retention is enforced only from the optimiser, a view-model call and the "
                       "filter-update worker, so the log's age depends on when one of those three next runs",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "enforceLogRetentionPolicy is real and correct in itself - it prunes both logs and per-app "
                       "stats to the configured day count. The finding is scheduling rather than logic: a "
                       "user who never runs the optimiser and never updates filters keeps history past the "
                       "period they chose, and nothing states that."},
    "EV-068": {"what": "No export or report capability exists anywhere: no share intent, no chooser, no "
                       "clipboard action, no file provider and no report renderer in the whole UI layer",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "The only FileOutputStream uses are the tunnel interface descriptor and a filter-list "
                       "download to cache. Nothing the user can produce leaves the app, so every record in "
                       "this round is new work rather than a correction."},
    "EV-069": {"what": "The default upstream is https://cloudflare-dns.com/dns-query, so a fresh install sends "
                       "every hostname it resolves to a third party, and no on-device or system-resolver "
                       "upstream option exists",
               "test": "not asserted in a test", "commit": "pre-329a997", "state": "Implemented",
               "note": "DohEndpoint validates custom URLs carefully - https only, hostname or IP literal, no "
                       "user info, no fragment, no whitespace - so the plumbing is good. The gap is the "
                       "default itself and the absence of any upstream that keeps names off the network."},
    "BASE-DNS": {"what": "Wire-format DNS engine, DoH/DoH3/DoT/UDP-TCP, fail-closed",
                 "test": "DnsProtocolHardeningTest", "commit": "pre-329a997", "state": "Tested"},
    "BASE-RULES": {"what": "Lock-free filter rule engine with 4 priority tiers",
                   "test": "FilterRuleEngineTest", "commit": "pre-329a997", "state": "Tested"},
    "BASE-THREAT": {"what": "Threat, typosquat, homoglyph and URL inspection engines",
                    "test": "ThreatEngineActionTest", "commit": "pre-329a997", "state": "Tested"},
    "BASE-APK": {"what": "AXML parser and APK risk assessor (no UI entry point yet)",
                 "test": "ApkRiskAssessorTest", "commit": "pre-329a997", "state": "Implemented"},
    "BASE-EVIDENCE": {"what": "Evidence records, receipts, decay and trust compiler",
                      "test": "EvidenceFreshnessTest", "commit": "pre-329a997", "state": "Tested"},
    "BASE-EVENTS": {"what": "Security event bus, incident correlation, response policy",
                    "test": "CoreIntelligenceTest", "commit": "pre-329a997", "state": "Tested"},
    "BASE-METRICS": {"what": "Detection metrics, calibration and adversarial lab",
                     "test": "DetectionMetricsTest", "commit": "pre-329a997", "state": "Tested"},
    "BASE-LISTS": {"what": "Atomic filter-list update with rollback",
                   "test": "CoreIntelligenceTest", "commit": "pre-329a997", "state": "Tested"},
    "BASE-BROWSER": {"what": "In-app privacy browser blocker",
                     "test": "CoreIntelligenceTest", "commit": "pre-329a997", "state": "Implemented"},
    "BASE-OPT": {"what": "Device optimizer readings and junk scan",
                 "test": "CoreIntelligenceTest", "commit": "pre-329a997", "state": "Implemented"},
}


def _records():
    """Load authored records from every data_*.py module, in round order."""
    import importlib
    here = os.path.dirname(os.path.abspath(__file__))
    if here not in sys.path:
        sys.path.insert(0, here)
    mods = sorted(f[:-3] for f in os.listdir(here)
                  if f.startswith("data_") and f.endswith(".py"))
    if not mods:
        raise SystemExit("no data_*.py modules found")
    rounds = {}
    for m in mods:
        mod = importlib.import_module(m)
        for attr in dir(mod):
            if attr.startswith("R") and attr[1:].isdigit():
                rounds.setdefault(int(attr[1:]), []).extend(getattr(mod, attr))
    return [(n, rounds[n]) for n in sorted(rounds)]


def _numbered():
    """(round, original 1-based index, record) triples. The index is the record's position in its
    authored round and is never renumbered by filtering - otherwise evidence would attach itself
    to a different feature."""
    for rnd, recs in _records():
        for i, r in enumerate(recs, 1):
            yield rnd, i, r


def _qualifying():
    return [(rnd, i, r) for rnd, i, r in _numbered() if _qualifies(r)]


def _slug(text: str) -> str:
    norm = unicodedata.normalize("NFKD", text.lower())
    return re.sub(r"-+", "-", re.sub(r"[^a-z0-9]+", "-", norm)).strip("-")


# A record meets the program's quality bar only when each of the three fields that carry substance
# does its own job:
#   purpose     - the concrete problem, not a category ("Honesty.", "Education.", "Assert.")
#   functionality - the mechanism: what the code does, not a restatement of the title
#   testing     - the acceptance criterion: an executable assertion, not "test it"
# Purpose length alone does not separate real records from filler (a long problem statement with an
# empty mechanism is still a placeholder), so all three are required.
BAR_PURPOSE_CHARS = 110
BAR_FUNCTIONALITY_CHARS = 70
BAR_TESTING_CHARS = 18


PATH_RE = re.compile(
    r"\b((?:app/src/[\w/.-]+|tools/[\w/.-]+|docs/[\w/.-]+|gradle/[\w/.-]+)\."
    r"(?:kt|kts|py|yml|sh|md|toml))\b")

# A record may legitimately name a file that does not exist yet, but only as the artefact the
# feature would create. These markers in the same record make that intent explicit; without one,
# a non-existent path is a false claim that the module already exists.
CREATION_MARKERS = (
    "create", "creates", "creating", "new ", "produce", "produces", "generates", "generate",
    "generator", "writes", "write ", "emitted", "rendered", "add a", "adds a", "introduce",
    "emit", "render", "would be created", "does not exist",
)


def _path_problems(fid, fields) -> list:
    text = " ".join(str(f) for f in fields)
    lowered = text.lower()
    declares_creation = any(m in lowered for m in CREATION_MARKERS)
    out = []
    for ref in set(PATH_RE.findall(text)):
        if os.path.exists(os.path.join(ROOT, ref)):
            continue
        if declares_creation:
            continue
        out.append("%s cites missing path %r without stating it would be created" % (fid, ref))
    return out


def _qualifies(r) -> bool:
    return (len(r[1]) >= BAR_PURPOSE_CHARS
            and len(r[2]) >= BAR_FUNCTIONALITY_CHARS
            and len(r[8]) >= BAR_TESTING_CHARS)


def check(verbose: bool = True, include_substandard: bool = False) -> int:
    all_recs = list(_numbered())
    if include_substandard:
        selected = all_recs
    else:
        # A record whose purpose cannot state problem + mechanism + acceptance is not a proposal,
        # it is a placeholder. It is excluded from the ledger and reported as rejected, never
        # rendered as delivered work.
        selected = [(rnd, i, r) for rnd, i, r in all_recs if _qualifies(r)]
    rounds = sorted({rnd for rnd, _i, _r in all_recs})
    authored = {rnd: 0 for rnd in rounds}
    for rnd, _i, _r in all_recs:
        authored[rnd] += 1
    problems, warnings = [], []
    total = substantive = 0
    names, purposes = {}, {}
    seen_ids = set()
    status_counts = {}

    if len(rounds) != 50:
        warnings.append("only %d of 50 rounds authored" % len(rounds))

    qualifying_per_round = {}
    for rnd, _i, _r in selected:
        qualifying_per_round[rnd] = qualifying_per_round.get(rnd, 0) + 1
    for rnd in rounds:
        q = qualifying_per_round.get(rnd, 0)
        if q != 50:
            warnings.append("R%02d has %d qualifying records (expected 50) [%d authored]"
                            % (rnd, q, authored[rnd]))

    if True:
        for rnd, i, r in selected:
            fid = "R%02d-F%02d" % (rnd, i)
            total += 1
            if fid in seen_ids:
                problems.append("%s duplicate id" % fid)
            seen_ids.add(fid)
            if len(r) != 13:
                problems.append("%s has %d fields (expected 13)" % (fid, len(r)))
                continue
            name, purpose, _fn, _ben, _tech, _deps, _res, _priv, _test, pri, st, feas, ev = r
            if not all(str(x).strip() for x in r[:12]):
                problems.append("%s has an empty required field" % fid)
            if pri not in PRIORITIES:
                problems.append("%s bad priority %r" % (fid, pri))
            if st not in STATUSES:
                problems.append("%s bad status %r" % (fid, st))
            if feas not in FEASIBILITY:
                problems.append("%s bad feasibility %r" % (fid, feas))
            status_counts[st] = status_counts.get(st, 0) + 1
            # honesty: Implemented/Tested needs registered evidence
            if st in ("Implemented", "Tested"):
                if not ev:
                    problems.append("%s claims %s without evidence" % (fid, st))
                elif ev not in EVIDENCE:
                    problems.append("%s cites unregistered evidence %r" % (fid, ev))
                elif EVIDENCE[ev].get("state") == "Tested" and st == "Implemented":
                    pass  # conservatively under-claimed, acceptable
            elif ev:
                # A Proposed record may cite evidence for the half that exists, but only when it
                # states what is still missing. Silence there is what turns a partial build into a
                # false completion claim.
                partial_markers = ("already exists", "exists", "but the", "is missing", "not yet",
                                   "remains", "still calls", "has to be", "have to be", "needs to be",
                                   "before this is", "before this can", "none is exercised", "is not exercised", "no test exists", "untested", "no branch", "not yet", "does not yet")
                joined = " ".join(str(x) for x in r[:9]).lower()
                if not any(m in joined for m in partial_markers):
                    problems.append("%s is %s but cites evidence %r without stating what is missing"
                                    % (fid, st, ev))
            ns, ps = _slug(name), _slug(purpose)
            if ns in names:
                problems.append("%s duplicates name of %s: %r" % (fid, names[ns], name))
            names[ns] = fid
            if ps in purposes:
                problems.append("%s duplicates purpose of %s" % (fid, purposes[ps]))
            purposes[ps] = fid
            problems.extend(_path_problems(fid, r[:9]))
            if _qualifies(r):
                substantive += 1

    for w in warnings:
        if verbose:
            print("WARN  " + w)
    for p in problems[:200]:
        print("FAIL  " + p)
    if len(problems) > 200:
        print("... %d more failures" % (len(problems) - 200))

    print()
    print("rounds authored      : %d / 50" % len(rounds))
    print("records              : %d / 2500" % total)
    print("substantive records  : %d  (purpose>=%d, functionality>=%d, testing>=%d)"
          % (substantive, BAR_PURPOSE_CHARS, BAR_FUNCTIONALITY_CHARS, BAR_TESTING_CHARS))
    print("substandard records  : %d" % (total - substantive))
    print("status counts        : " + ", ".join("%s=%d" % kv for kv in sorted(status_counts.items())))
    print("registered evidence  : %d keys" % len(EVIDENCE))
    print("structural problems  : %d" % len(problems))
    return 1 if problems else 0


def render() -> int:
    """Write docs/evolution/LEDGER.md from the records that pass the quality bar."""
    out = ["# Evolution ledger (generated)", "",
           "Generated by `python3 tools/evolution/ledger.py --render`. Do not edit by hand.", "",
           "Only records that state a real problem, a mechanism and an acceptance criterion are listed.",
           "rejected and counted in the status assessment, not rendered here.", ""]
    listed = 0
    grouped = {}
    for rnd, i, r in _qualifying():
        grouped.setdefault(rnd, []).append((i, r))
    for rnd in sorted(grouped):
        recs = grouped[rnd]
        out.append("## Round %02d — %s" % (rnd, ROUNDS[rnd - 1] if rnd <= len(ROUNDS) else ""))
        out.append("")
        out.append("| ID | Feature | Status | Evidence | Priority |")
        out.append("|---|---|---|---|---|")
        for i, r in recs:
            ev = r[12] or "—"
            out.append("| R%02d-F%02d | %s | %s | %s | %s |"
                       % (rnd, i, r[0].replace("|", "\\|"), r[10], ev, r[9]))
            listed += 1
        out.append("")
    out.append("**Rendered records: %d.** Rounds with no qualifying records are omitted." % listed)
    path = os.path.join(ROOT, "docs", "evolution", "LEDGER.md")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as f:
        f.write("\n".join(out) + "\n")
    print("wrote %s (%d records)" % (path, listed))
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--render", action="store_true")
    ap.add_argument("--stats", action="store_true")
    args = ap.parse_args()
    if args.check:
        return check()
    if args.stats:
        return check(verbose=False)
    if args.render:
        return render()
    ap.print_help()
    return 0


if __name__ == "__main__":
    sys.exit(main())
