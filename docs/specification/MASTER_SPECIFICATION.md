# OMNISHIELD X INFINITY — Master Specification (Parts 1–43)

**Status:** Adopted. This document is the binding contract for all development on this
repository. Where an earlier document (e.g. `docs/NEXT_GEN_UPGRADE_PLAN.md`) disagrees with
this specification, this specification wins.

**Product identity:** AdShield Pro `com.adshield.pro` is the shipping application. OMNISHIELD X
INFINITY is the name of the intelligence platform built *inside* that application. The app's
name, package, colours, navigation, tabs and DNS engine are preserved; see §2 and §30.

**Verification rule (applies to every claim in this repository):** no feature, percentage,
detection result, performance improvement or build status may be reported unless the
corresponding evidence exists and is reproducible. `tools/build-standalone.sh` runs the
executable evidence for the intelligence core; Gradle tasks provide the Android evidence.

---

## Part index

| Part | Subject | Primary artefacts |
|---|---|---|
| 1 | Role and mission | this document |
| 2 | Non-negotiable project requirements | §2 below, `docs/audit/BASELINE.md` |
| 3 | Existing DNS engine protection | §3 below, `docs/audit/DNS_PRESERVATION_PLAN.md` |
| 4 | AETHER advertising intelligence | `core/intel/AetherPlaybook.kt` |
| 5 | Advanced cybersecurity engine | `core/intel/ThreatEngine.kt`, `core/intel/TyposquatEngine.kt`, `core/intel/UrlInspector.kt` |
| 6 | APK security guardian | `core/apk/BinaryXmlParser.kt`, `core/apk/ApkRiskAssessor.kt` |
| 7 | Financial scam and fraud protection | `core/intel/ThreatEngine.kt` (finance brand corpus) |
| 8 | Privacy and anti-tracking | `core/intel/CnameAnalyzer.kt`, `core/agents/AgentRuntime.kt` (PHANTOM) |
| 9 | Network intelligence | `core/agents` DIAGNOSTIC, `docs/audit/FEASIBILITY.md` |
| 10 | Device and performance intelligence | existing `engine/optimizer`, OPTIMIZER agent |
| 11 | Battery and power intelligence | existing `engine/optimizer`, OPTIMIZER agent |
| 12 | AI and multi-agent system | `core/agents/AgentRuntime.kt` |
| 13 | Autonomous security monitor | `core/agents` + WorkManager integration |
| 14 | NEXUS knowledge graph | `core/intel/CnameAnalyzer.kt` relationships, `docs/INTELLIGENCE_ARCHITECTURE.md` |
| 15 | Zero-trust X and app integrity | `core/crypto/CryptoInventory.kt`, AUDITOR agent |
| 16 | Digital forensics | `core/evidence/Evidence.kt`, `core/evidence/EvidenceReceipts.kt` (hash-chained), FORENSIC agent |
| 17 | Formal verification | `docs/verification/FORMAL_VERIFICATION.md` |
| 18 | Runtime self-protection | `core/crypto` + AUDITOR agent |
| 19 | Cryptographic agility | `core/crypto/CryptoInventory.kt` |
| 20 | Secure supply chain | `core/supplychain/SbomEngine.kt` |
| 21 | Secure build and update intelligence | `core/supplychain`, UPDATE GUARDIAN |
| 22 | Self-heal and fault isolation | `core/agents` coordinator isolation |
| 23 | Disaster recovery | recovery module, `docs/audit` |
| 24 | Adversarial robustness lab | `core/eval/AdversarialLab.kt` |
| 25 | Intelligence fusion and prediction | `core/eval/PredictiveIntelligence.kt`, `core/eval/DetectionMetrics.kt`, PREDICTOR |
| 26 | Security research and standards monitor | `docs/research/STANDARDS_MONITOR.md` |
| 27 | Advanced testing and QA | `app/src/test`, `tools/build-standalone.sh` |
| 28 | Infinity evolution engine | `docs/evolution/EVOLUTION_BACKLOG.md` |
| 29 | Security orchestration and events | `core/events/SecurityEventBus.kt`, `core/agents/AgentRuntime.kt` |
| 30 | Interface and visualization | §30 below |
| 31 | Measurable intelligence and performance | `core/eval/DetectionMetrics.kt`, `core/trust/TrustCompiler.kt` |
| 32 | Android platform limitations | `docs/audit/FEASIBILITY.md` |
| 33 | Development execution protocol | `docs/audit/BASELINE.md` |
| 34 | Feature acceptance gates | `docs/audit/ACCEPTANCE_GATES.md` |
| 35 | Implementation generations | `docs/audit/ROADMAP.md` |
| 36 | Development reporting | `docs/reports/DEVELOPMENT_REPORT.md` |
| 37 | Final development directive | this document |
| 38 | First action (audit) | `docs/audit/` |
| 39 | Change control and release safety | `docs/audit/CHANGE_CONTROL.md` |
| 40 | Ultimate success criteria | `docs/audit/ACCEPTANCE_GATES.md` |
| 41 | Interface continuity (forbidden redesigns) | §30 below |
| 42 | Evidence and reproducibility standard | `docs/specification/EVIDENCE_STANDARD.md` |
| 43 | Traceability matrix | `docs/specification/TRACEABILITY.md` |

**Current completion per part:** `docs/specification/PART_STATUS.md` (spec / code / test /
integrated / doc per part, with the gap stated explicitly).

---

## §2 Non-negotiable project requirements

- Android APK only; Android 10+ (`minSdk 29`); Kotlin + Jetpack Compose preserved.
- Free and open-source technologies; **no mandatory paid API, cloud subscription or remote
  server**. Optional external services are opt-in and documented (`docs/audit/FEASIBILITY.md`).
- Local-first: filtering, analysis and storage happen on device.
- Preserve: DNS engine, tabs, colours, layout, navigation, components, identity, settings,
  backward compatibility. Do not redesign, do not remove features.
- **No remote VPN.** The existing DNS-only `VpnService` stays as it is; no new VPN product,
  no traffic relay, no TLS interception.

## §3 DNS engine is a protected subsystem

Preserved capabilities (must not regress):
device-wide DNS filtering via the local `VpnService`; DNS-only TUN routing; normal traffic on
the physical path; DoH (RFC 8484); DoT (RFC 7858); explicit plaintext UDP/TCP; TTL-aware LRU
cache; TCP fallback on truncation; SERVFAIL instead of silent downgrade; existing provider
presets; existing statistics.

Additive only (new modules observe or validate, never replace the pipeline):
`core/dns/DnsResponseValidator.kt` validates upstream answers before they are cached/forwarded,
`core/intel/DnsAnomalyDetector.kt` and `core/intel/CnameAnalyzer.kt` analyse metadata.

Encrypted DNS and DNSSEC are separate concerns and are documented separately; the app performs
**no** DNSSEC validation and does not claim to.

## §30 / §41 Interface continuity

The five existing tabs (Home, Ad Blocker, Optimizer, Statistics, Settings), the midnight-navy /
emerald palette in `ui/theme/Theme.kt`, the existing card layout and navigation stay. New
intelligence surfaces inside existing screens using the existing component vocabulary
(`Card`, `Surface`, `Text`, existing colour tokens). The NEXUS graph is an abstract technical
network visualisation (nodes, edges, zoom), never a geographic map.

## §36 Reporting rule

Every cycle ends with a report in `docs/reports/` that states, separately: what was built, what was
tested **and actually executed**, what was not run, and what is still missing. A part is never
described as complete because a document about it exists.

## §37 Working rules

Evidence over assumption; security over convenience; reliability over complexity; privacy over
data collection; performance over background chatter. AI analyses, explains and recommends;
deterministic policy gates decide. No unverified capability claims. No unapproved releases.
