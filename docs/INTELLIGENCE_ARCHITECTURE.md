# Intelligence architecture

**Status:** descriptive document. It describes what exists in `com.adshield.pro.core` today.
It is not a roadmap; anything not yet built is listed in §8 as missing, not as planned capability.

**Verification:** every behavioural statement here is backed by a test in
`app/src/test/java/com/adshield/pro/core/CoreIntelligenceTest.kt`. Run `tools/build-standalone.sh`
for the current result.

---

## 1. Layering

```
 Android layer (unchanged)              core layer (platform-free, testable anywhere)
 ─────────────────────────              ─────────────────────────────────────────────
 AdShieldVpnService  ──?──►            dns/DnsResponseValidator     (pure function)
      │                                  intel/*                     (pure functions)
      │  (not wired yet)                 evidence/Evidence           (data + maths)
 UpstreamDnsResolver                   agents/AgentRuntime          (in-memory coordinator)
 FilterRuleEngine                      events/SecurityEventBus      (in-memory bus)
 Room / DataStore                      apk/*, supplychain/*, crypto/*, eval/*
```

The arrow is deliberately drawn with `?` because the validator is **not yet called by the
resolver**. Wiring it is EV-001 in `docs/evolution/EVOLUTION_BACKLOG.md`.

`core` has no Android imports. It is compiled and tested by `tools/build-standalone.sh` with only
a JDK and kotlinc, and the same sources compiles under Gradle for the app. The code auditor
(`core/audit/CodeAuditor.kt`, rule CA-5) enforces that nothing in `core` opens a socket.

## 2. Evidence model

```
EvidenceRecord(kind, source, summary, detail, polarity, weight, observedAtMs)
      ▲ kind      = OBSERVED | DERIVED | HYPOTHESIS       ← never blurred
      ▲ polarity  = SUPPORTS | CONTRADICTS | NEUTRAL
      ▲ source    = fixed table with a *reliability prior*
Finding(engine, title, subject, severity, evidence, action, limitations)
```

`EvidenceMath.combinedConfidence` combines support mass with noisy-OR and applies contradiction
as a discount, capped at 0.99. It is monotone in both directions — asserted by
`evidenceMath_isMonotonicBoundedAndContradictionAware`.

**Understatement is deliberate.** A heuristic source (0.55 reliability) can never on its own lift a
finding out of the low-confidence band, and a single observed record is never enough for
containment.

## 3. Detectors and what they may conclude

| Module | Input | May conclude | May **not** conclude |
|---|---|---|---|
| `intel/TyposquatEngine` | hostname | "lookalike of brand X", technique used | that the site is malicious |
| `intel/UrlInspector` | URL string | structural lure indicators | intent, attacker identity |
| `intel/CnameAnalyzer` | CNAME chain + vendor table | "tracker vendor V via cloaking" | a data-breach claim |
| `intel/DnsAnomalyDetector` | per-site DNS stats | beaconing/tunneling/rebinding **leads** | exfiltration confirmed |
| `intel/ThreatEngine` | all of the above | ranked evidence-based verdict | malware verdict from static signals |
| `dns/DnsResponseValidator` | raw answer bytes | accept / reject answer (fail closed) | that the *domain* is bad |
| `apk/ApkRiskAssessor` | manifest facts | risk band + reasons | "this APK is malware" |
| `supplychain/SbomEngine` | dependency catalog | advisory matches at a stated cut-off | live CVE status |
| `crypto/CryptoInventory` | algorithm/key inventory | deprecated / PQ-exposed | that key material is compromised |

## 4. Agent system

18 agents (`AgentId`), each with a declared `AgentSpec`: domain, capabilities (`canAutoBlock`,
`canModifyFilters`, …), and a priority. `AgentCoordinator.run`:

1. executes each task in isolation (`catch Throwable` per task),
2. records health, isolating an agent after 5 consecutive failures,
3. de-duplicates findings by subject key,
4. ranks by severity then confidence,
5. passes surviving findings through `DeterministicActionGate`, which requires ≥2 independent
   non-hypothesis supporting records, contradiction ≤ 0.15 and HIGH/CRITICAL severity before any
   `AUTO_BLOCK`,
6. resolves conflicts with `AgentConflictResolver`, which prefers OBSERVED over DERIVED evidence.

The audit trail is bounded at 500 entries so a failing agent cannot exhaust memory.

## 5. Event orchestration (Part 29)

`events/SecurityEventBus` implements: standard schema (`omnishield.event.v1`), provenance,
subject-based correlation, deterministic prioritisation, shared confidence maths, delegation
records, 60-second de-duplication, and a `ResponsePolicy` decision table. Module isolation is
tested: a throwing subscriber is counted and skipped, and delivery continues.

Correlation is *explicit only* — shared subject or subdomain relationship. No fuzzy clustering,
because a wrong correlation invents a narrative that the evidence does not support.

## 6. Prediction (Part 25)

`eval/PredictiveIntelligence` fits a Poisson log-linear model and compares it to a constant model
with a likelihood-ratio test (χ² 1 df, p = 0.05). Below 14 days of history it refuses to forecast.
Reported intervals are wide by construction and described as such in `Forecast.describe()`.

`InternetReliability` uses a Beta posterior with a Jeffreys prior; below 20 probes it reports
`usable = false` instead of a number.

## 7. Metrics and honesty rules (Parts 31, 32)

`eval/DetectionMetrics` computes precision, recall, FPR, FNR, F1, Brier and expected calibration
error — but only reports rates above `MIN_SAMPLES_FOR_RATE = 100`. Below that it returns
`Report.notes = "insufficient data"`. The suite asserts the flag exists on a 24-sample set, so the
"refuse to over-claim" behaviour cannot silently regress.

The calibration table is a documented **prior**, not fitted output; the code says so where it is
defined, and `EV-003` in the evolution backlog is the work item to replace it with a fitted table.

## 8. What does not exist yet (do not claim otherwise)

| Missing | Consequence |
|---|---|
| Resolver wiring for the validator | no runtime behaviour change yet |
| Android UI for any core output | users cannot see findings yet |
| Persistence for incidents/findings | bus state is in-memory and lost on restart |
| Background scheduling of agents | nothing runs autonomously yet |
| Room schema for intelligence data | no migration work has been done |
| Fitted calibration | probabilities are priors |
| DNSSEC | not implemented, never claimed |

## 9. Boundaries the architecture enforces

- **DNS never depends on intelligence.** The service does not reference the coordinator
  (audited by CA-7). If every intelligence module fails, filtering continues.
- **Nothing leaves the device.** `core` is network-free (CA-5).
- **Encrypted DNS never downgrades.** SERVFAIL on failure (CA-1).
- **No autonomous destructive action.** The only automatic action is dropping a hostile answer for
  the query that produced it, gated by `DeterministicActionGate` and `ResponsePolicy`.
