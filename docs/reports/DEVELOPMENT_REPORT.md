# OMNISHIELD X INFINITY — Development report

**Report #1 — 2026-12-06**
**Branch:** `arena/34554a13-adshieldpro` (base `c0c34e6`)
**Application version:** `2.2.5` / `20205` (unchanged this cycle — no release performed)

---

## 1. What was done this cycle

### 1.1 Audit first (Part 38)
Full source inspection of all 13,921 baseline Kotlin lines and the build configuration.
Deliverables:

| # | Deliverable | File |
|---|---|---|
| 1 | Architecture report | `docs/audit/BASELINE.md` §1 |
| 2 | Feature inventory | `docs/audit/BASELINE.md` §2 |
| 3 | Broken/incomplete report | `docs/audit/BASELINE.md` §3 (B1–B10) |
| 4 | DNS preservation & regression plan | `docs/audit/DNS_PRESERVATION_PLAN.md` |
| 5 | Security vulnerability assessment | `docs/audit/BASELINE.md` §3 + `docs/verification/FORMAL_VERIFICATION.md` |
| 6 | Android compatibility assessment | `docs/audit/FEASIBILITY.md` |
| 7 | Performance assessment | `docs/audit/BASELINE.md` §6 (static only — labelled as such) |
| 8 | Technical feasibility assessment | `docs/audit/FEASIBILITY.md` |
| 9 | Prioritised roadmap | `docs/audit/ROADMAP.md` |
| 10 | Testing & acceptance plan | `docs/audit/ACCEPTANCE_GATES.md` |

### 1.2 Specification adopted (Parts 1–43)
`docs/specification/MASTER_SPECIFICATION.md` + `TRACEABILITY.md` + `EVIDENCE_STANDARD.md`.

### 1.3 Foundation implemented and **verified**
New package `com.adshield.pro.core` — 15 platform-free modules, ~3,500 lines:

| Module | Purpose |
|---|---|
| `util/ByteFormat`, `util/CanonicalJson` | hashing, deterministic JSON |
| `evidence/Evidence` | evidence/finding model, noisy-OR confidence, calibration |
| `intel/DomainUtils`, `Homoglyph`, `TyposquatEngine`, `UrlInspector` | phishing/lookalike detection |
| `intel/ThreatEngine` | unified evidence-based verdicts |
| `intel/CnameAnalyzer` | CNAME cloaking + vendor attribution |
| `intel/DnsAnomalyDetector` | beaconing, tunneling, NXDOMAIN bursts, rebinding |
| `intel/AetherPlaybook` | ad/tracker classification, profiles, honest measurement |
| `dns/DnsResponseValidator` | anti-spoofing/hardening for upstream answers |
| `apk/BinaryXmlParser`, `apk/ApkRiskAssessor` | binary manifest parsing, APK risk |
| `agents/AgentRuntime` | 18 agents, capabilities, isolation, deterministic action gate |
| `eval/DetectionMetrics` | precision/recall/FPR/FNR, Brier, ECE, honest "insufficient data" |
| `eval/AdversarialLab` | fuzzing and invariant checks |
| `supplychain/SbomEngine` | catalog parsing, SBOM, advisory matching, licenses |
| `crypto/CryptoInventory` | deprecated crypto, key lifecycle, quantum-readiness |
| `audit/CodeAuditor` | executable audit rules against the real repo (CA-1…CA-7) |

### 1.4 Test evidence — actually executed
```
$ tools/build-standalone.sh
SUMMARY passed=40 failed=0
```
Full record: `docs/verification/CORE_TEST_RUN.md`.

Notable outcomes the suite forced me to fix (all were real defects, each now covered):
1. Homoglyph folding ran after NFKD and kept Cyrillic `р/у` ("pаypаl" → "pypl").
2. `paypa1` was classified as *hyphenation* rather than substitution (digit-folding collision).
3. Combosquatting flagged **every brand in the corpus** for one host (ungated substring match).
4. DNS tunnel detector only scanned a single hostname instead of the whole site.
5. `compareVersions` treated `1.0-rc1 > 1.0`.
6. Binary-manifest parser offsets: element name at `node+20`, `attributeStart` at `node+24`.
7. Resource map is **positional**; id `0` = not a framework attribute.
8. String attribute values live in `Res_value.data`, not only `rawValue`.
9. Metrics suite's small-sample threshold was 20 — too low to prevent sampling-error claims; raised to 100.
10. The auditor's own network rule matched a dependency *name* in a string; refined to import/construction detection.

### 1.5 Independent validation
The manifest fixture used by the parser test is parsed by **androguard/pyaxmlparser** and both
parsers agree on every tag and value (`docs/verification/AXML_CROSSCHECK.md`).

---

### 1.6 Addendum — closing the "did we do all 43 parts" question
After the first report I checked the specification against the tree instead of trusting my own
summary. Three real gaps surfaced:

1. `core/intel/ThreatEngine.kt` referenced `docs/INTELLIGENCE_ARCHITECTURE.md`, which did not exist
   — the document is now written.
2. **Part 29 (event orchestration)** had an agent coordinator but no event schema, correlation,
   de-duplication or response policy. Implemented: `core/events/SecurityEventBus.kt`.
3. **Part 25 (fusion and prediction)** had metrics but nothing predictive. Implemented:
   `core/eval/PredictiveIntelligence.kt` (Poisson log-linear trend with a likelihood-ratio test,
   Beta-posterior reliability) with tests that assert it *refuses* to see a trend in noise.

The per-part ledger in `docs/specification/PART_STATUS.md` now states, for all 43 parts, whether
each has a spec, code, tests, integration and documentation. Summary: **43/43 adopted, 24 with
real code, 22 with passing tests, 5 running in the app.**

## 2. Honest status

| Claim | Status |
|---|---|
| Core suite passes (40 tests) | **TRUE — executed** |
| Manifest fixture is genuine AXML | **TRUE — independently parsed** |
| Android app compiles | **NOT VERIFIED HERE** — no JDK/Android SDK in sandbox; Gradle untouched so regression risk is limited to new files |
| Core modules wired into the running app | **NOT YET** — this cycle is foundation + audit (Part 38) |
| On-device performance numbers | **NOT MEASURED** |
| Detection accuracy in the wild | **NOT MEASURED** — 24-sample internal set only, explicitly below the reporting bar |
| UI changes | **NONE** — interface continuity preserved (Parts 30/41) |

## 3. Files changed

**Added (new only — no baseline file was modified, except documentation):**
- `app/src/main/java/com/adshield/pro/core/**` (15 modules)
- `app/src/test/java/com/adshield/pro/core/CoreIntelligenceTest.kt`
- `tools/build-standalone.sh`, `tools/standalone/{TestSuiteRunner.kt,junit-shim/…}`
- `.github/workflows/core-verification.yml`
- `docs/specification/*`, `docs/audit/*`, `docs/verification/*`, `docs/research/*`,
  `docs/evolution/*`, `docs/reports/*`

**Modified:** none of the app's functional code. This satisfies Part 39 (no DNS/UI/behaviour change
in the foundation cycle).

**Dependency changes:** none.

## 4. Known limitations carried forward

- No DNSSEC validation (never claimed).
- Beaconing/tunneling are leads, not verdicts; thresholds are documented priors.
- Typosquat corpus covers ~55 brands; missing brands mean missed detections, not false alarms.
- SBOM advisories are a dated, bundled subset.
- The app still has no UI to *see* any of this — by design for this cycle.

## 5. Next development priorities (Generation 2)

1. Wire `DnsResponseValidator` into `UpstreamDnsResolver` behind a default-on preference.
2. Provider health (EWMA latency, failure streaks) in Settings.
3. Bounded metadata ring buffer for anomaly analysis off the packet path.
4. Device regression matrix (IPv4-only, dual-stack, captive portal, Private DNS).
Each item: gates G5/G9/G10 must be closed before it is called complete.

## 6. Build / APK status

No APK was produced. No release was performed. Release signing remains operator-provided and was
not touched.


---
---

# Report #2 — 2026-12-07

**Branch:** `arena/b95a413e-adshieldpro` (base `ad073ce` — the Generation 1 commit)
**Application version:** `2.2.5` / `20205` (unchanged — no release performed)
**Scope of this cycle:** *check every file added by Report #1 against its claims, and fix what
is wrong.* No new features.

---

## 1. What was checked

Every file Report #1 lists as "new" was reviewed line by line and re-executed:

| Group | Files | Method |
|---|---|---|
| Intelligence core | 22 files in `app/src/main/java/com/adshield/pro/core/**` (~6,100 lines) | line-by-line review against each module's own documented contract + edge-case tracing |
| Test suite | `CoreIntelligenceTest.kt` (1,144 lines, 40 tests) | full re-execution from scratch (JDK + Kotlin compiler obtained inside the sandbox; no Gradle/Android SDK, matching CI) |
| Standalone harness | `tools/build-standalone.sh`, `tools/standalone/**` | re-executed; `--dump` path re-verified |
| CI gate | `.github/workflows/core-verification.yml` | trigger-coverage review against what the suite actually reads |
| Verification docs | `CORE_TEST_RUN.md`, `AXML_CROSSCHECK.md` | claims re-executed and re-checked against an **independent** parser |

Baseline run before any change: `SUMMARY passed=40 failed=0` — the Report #1 claims reproduce.
Final run after the fixes: `SUMMARY passed=50 failed=0` (10 regression tests added, one per
defect class below).

## 2. Defects found and fixed

Each defect is real (not stylistic), is fixed, and has an executable regression test.

| # | File | Defect | Fix | Regression test |
|---|---|---|---|---|
| 1 | `core/intel/Homoglyph.kt` | The `letterCount >= 3` digit-folding gate in `skeleton()` was dead code (pass 1 folded digit confusables unconditionally), so the documented guarantee was false: `"4chan"` folded to `"achan"`, `"1password"` to `"lpassword"` | A digit now folds to a letter only when it is not the first character **and** the name has ≥3 letters | `homoglyph_leadingDigitsArePartOfANameNotLeetspeak` |
| 2 | `core/dns/DnsResponseValidator.kt` | R8 ancestry check used `questionName.endsWith(ownerNorm)` with no label boundary and no normalization — an answer owned by **`e.com`** was accepted for the query `www.example.com` (forged-answer surface) | `ownerNorm == qNorm \|\| qNorm.endsWith(".$ownerNorm")` on the normalized name | `dnsValidator_ancestryChecksRespectLabelBoundaries` |
| 3 | `core/apk/BinaryXmlParser.kt` | **Any** `END_ELEMENT` flushed the current component and cleared the intent-filter state, so a component with several actions or several intent filters kept only its first action (and real manifests almost always have both) | End tags are dispatched by their name; only `</intent-filter>` closes a filter and only the matching component tag flushes the component; an open component is also flushed at EOF for truncated documents | `axmlParser_keepsAllActionsAcrossMultipleIntentFilters` |
| 4 | `core/intel/ThreatEngine.kt` | The "No adverse signal" CONTRADICTS record was added even when the input carried DNS-anomaly leads — the engine contradicted the very leads it was handed | `benignSignal` now requires `anomalyLeads.isEmpty()` | `threatEngine_anomalyLeadsAreNeverContradictedByNoAdverseSignal` |
| 5 | `core/intel/AetherPlaybook.kt` | `firstPartyShare` ("ad traffic DNS cannot see") counted blockable endpoints that the profile merely *allowed* — overstating what DNS cannot see | Split into `rawMeasureOnly` (DNS-invisible first-party) and `rawAllowedByProfile`; summary reports both | `aether_firstPartyShareCountsOnlyDnsInvisibleTraffic` |
| 6 | `core/agents/AgentRuntime.kt` | `AgentSpec.timeBudgetMs` was documented as aborting over-budget runs but was never enforced | Every run is now measured against its budget and over-budget runs are flagged in the result notes and audit trail; the comment states honestly that the synchronous core cannot preempt a running analyzer (hard cancellation belongs to the Android dispatcher) | `coordinator_timeBudgetIsFlaggedAndHealthLabelMatchesIsolation` |
| 7 | `core/agents/AgentRuntime.kt` | `HealthState.statusLabel` claimed `"Failing — isolated"` from 3 consecutive failures while isolation actually starts at `MAX_CONSECUTIVE_FAILURES = 5` | Label thresholds keyed to the constant | same test |
| 8 | `core/supplychain/SbomEngine.kt` | `matchesPattern` used prefix matching, so the `com.google.guava:guava` advisory was attributed to the sibling artifact `guava-testlib` (a vulnerability the component does not have) | Exact `group:name` match (or exact group match for group-level patterns) | `sbomEngine_doesNotAttributeAVulnerabilityToASiblingArtifact` |
| 9 | `core/crypto/CryptoInventory.kt` | Hybrid PQ suites such as **`X25519MLKEM768`** — the very name the module recommends — were classified `QUANTUM_VULNERABLE`, because the classic-component branch ran before the post-quantum check | PQ primitive detection runs first; plain `X25519` still classifies as vulnerable | `cryptoInventory_hybridKexIsQuantumSafeWhileClassicKexIsNot` |
| 10 | `core/intel/UrlInspector.kt` | Classic script payloads (`javascript:alert(1)`, `data:text/html,…`) parse as malformed hosts and returned before the "Script/data scheme" check — which was therefore unreachable for exactly the payloads it exists for | The scheme check now runs before the malformed short-circuit (and covers `vbscript:`) | `urlInspector_scriptSchemesAreFlaggedEvenWhenTheValueIsNotAUrl` |
| 11 | 4 modules | `"%.1f".format(…)` uses the device locale: on comma-decimal locales (e.g. `de_DE`) machine-readable metric strings became `"12,00"` — breaking the deterministic-report contract | All numeric formatting pinned to `Locale.US` (`DnsAnomalyDetector`, `AetherPlaybook`, `DetectionMetrics`, `PredictiveIntelligence`) | `formatting_isLocaleIndependent` |
| 12 | `core/intel/DomainUtils.kt` | `isIpLiteral` treated any string with one colon as an IP (`"example.com:8080"`, `"javascript:alert(1)"`), short-circuiting later analysis on such inputs | IPv6-literal check requires ≥2 colons (real IPv6 always has them) | covered by the URL and fuzz suites |
| 13 | `core/apk/ApkRiskAssessor.kt` | An **unknown** targetSdk (`-1`, i.e. not parsed) triggered the "Legacy cleartext default" claim; the "Large activity surface" detail printed the total component count while the rule counts activities; a redundant permission condition | Claim gated to `targetSdk in 1..27`; message counts activities; condition simplified | covered by `apkRiskAssessor_flagsDangerousCombosAndCleartext` + review |

Also cleaned (no behaviour change): dead `readOnly` helper in `AgentRuntime`; two dead locals and
a dangling numbered comment in `TyposquatEngine`; duplicate `mapOf` keys in `Homoglyph` and
`CnameAnalyzer`; a leftover `DEBUG` println and a **tautological assertion** in the test suite
(`registrableDomain(...).let { "a.b.example.com" }` asserted a literal against itself).

## 3. Verification-doc integrity

- The AXML fixture was **malformed** as XML (the `<manifest>` end tag was emitted immediately
  after its start tag). The original cross-check record came from androguard 4.1.4, which
  tolerated it; current `pyaxmlparser` warns and drops the orphaned elements. The fixture now
  uses well-formed nesting, and the independent parser reports **exactly** the same seven
  elements and values as ours (`docs/verification/AXML_CROSSCHECK.md` re-run 2026-12-07).
- `tools/README.md` showed a stale example summary (`passed=35`); corrected to the real output.
- The CI workflow only triggered on `core/**` and `tools/**` paths, but the suite's code-audit
  rules (CA-1…CA-7) and standards tests read `engine/`, `service/` and `AndroidManifest.xml` —
  a VPN-route or manifest regression could land **without the gate ever running**. The trigger
  paths now include those files.

## 4. Honest status

| Claim | Status |
|---|---|
| Core suite passes (50 tests) | **TRUE — executed twice in this environment (before and after the fixes)** |
| Manifest fixture is genuine AXML | **TRUE — re-verified with current pyaxmlparser; well-formed nesting now** |
| All Report #1 defects found above are fixed | **TRUE — each has a regression test** |
| Android app compiles | **NOT VERIFIED** — still no Android SDK in the sandbox; all changes are inside the platform-free core + tests, which compile standalone |
| On-device behaviour | **NOT MEASURED** — unchanged |

## 5. Files changed this cycle

**Modified:** `core/intel/{Homoglyph,DnsAnomalyDetector,ThreatEngine,TyposquatEngine,UrlInspector,AetherPlaybook,CnameAnalyzer,DomainUtils}.kt`,
`core/dns/DnsResponseValidator.kt`, `core/apk/{BinaryXmlParser,ApkRiskAssessor}.kt`,
`core/agents/AgentRuntime.kt`, `core/crypto/CryptoInventory.kt`, `core/supplychain/SbomEngine.kt`,
`core/eval/{DetectionMetrics,PredictiveIntelligence}.kt`, `core/events/SecurityEventBus.kt`,
`app/src/test/java/com/adshield/pro/core/CoreIntelligenceTest.kt`,
`.github/workflows/core-verification.yml`, `tools/README.md`,
`docs/verification/{CORE_TEST_RUN,AXML_CROSSCHECK}.md`, `docs/reports/DEVELOPMENT_REPORT.md`.

**Added:** none (no new modules this cycle).
**Dependency changes:** none.
**Build / APK status:** no APK produced, no release performed.

---

# Report #3 (2026-12-07): APK release — v2.2.6 published

## 1. Task and outcome

Task: *"Publish it APK ef there's problem fix it before publish big bugs fix it."*

**Outcome: GitHub Release v2.2.6 is published** with one signed APK asset
(`AdShieldPro-2.2.6.apk`, 3,637,530 bytes, SHA-256
`21ebadb9ca48a52d8bcc0c66ba7991e2602ebdcba6e600a132daca4a86d5c06f` — the same value
GitHub reports as the asset `digest`, which the in-app updater verifies).
URL: `https://github.com/yawi20844-coder/AdShieldPro/releases/download/v2.2.6/AdShieldPro-2.2.6.apk`.
All problems and big bugs below were fixed BEFORE publishing.

## 2. Big bugs fixed before publishing

### 2.1 Two work streams merged (the release needed both)

The repository contained a second, parallel work stream (`arena/34554a13-adshieldpro`,
15 post-Generation-1 commits: two bug hunts, a DNS engine line, an Android CI line).
It was merged into this branch (conflict resolution: their implementations won where
both sides fixed the same code — theirs were pinned by dedicated test classes and were
more comprehensive; Report #2 was preserved).

Big bugs that line contributes to this release (each with tests):

| Severity | Defect |
|---|---|
| **Critical** | `gradle.properties` carried `-Djavax.net.ssl.trustStoreType=WINDOWS-ROOT` — every non-Windows build died before compiling a line; the project was unbuildable anywhere but one machine |
| **High** | DNS cache: a shorter-TTL second answer overwrote a better cached entry (cache poisoning of good entries) |
| **High** | TTL taken from the first answer record only (a CNAME TTL pinned stale addresses for hours) |
| **High** | DoT: the server hostname was not verified during the TLS handshake |
| **Medium** | UDP spoofing: no QNAME 0x20 case randomisation (only a 16-bit txn id) |
| **Medium** | SERVFAIL/REFUSED/FORMERR were cacheable (a transient failure could blackhole a domain) |
| **Medium** | A security switch lied (answer-validation toggle never persisted; UI showed OFF while the resolver ran ON) |
| **High** | `MainActivity`/`HomeScreen` compile errors — the entire UI had never compiled |
| **High** | `gradlew` committed non-executable (CI exit 126) |

### 2.2 Four defects that survived BOTH suites (found by re-auditing the merge)

| Severity | Defect | Regression test |
|---|---|---|
| **High** | `DnsResponseValidator` ancestry check was a bare `endsWith`: an answer owned by `e.com` was accepted for `www.example.com` — the forged-answer shape | `dnsValidator_ancestryChecksRespectLabelBoundaries` |
| **Medium** | `ThreatEngine`: a host with beacon leads still received a "No adverse signal" contradiction | `threatEngine_anomalyLeadsAreNeverContradictedByNoAdverseSignal` |
| **Medium** | `AgentRuntime`: the health label claimed "isolated" at 3 failures (isolation starts at 5); the wall-clock budget existed but was never measured | `coordinator_timeBudgetIsFlaggedAndHealthLabelMatchesIsolation` |
| **Medium** | `UrlInspector`: a brand inside the registrable label (`thebpi.com` for `bpi`) matched but the finding was swallowed whenever the subdomain was blank; duplicate `bpi` brand entry | `urlInspector_brandInRegistrableLabelIsReportedWithoutSubdomains` |

### 2.3 Publish-blocking defect

`GITHUB_UPDATE_REPOSITORY`'s fallback pointed at `hillman3948-cyber/AdShieldPro` —
the in-app updater would have queried the wrong repository. Corrected to
`yawi20844-coder/AdShieldPro`.

## 3. Release engineering

- `versionCode 20206` / `versionName 2.2.6` (the in-app updater maps tag `vX.Y.Z` to
  `X*10000+Y*100+Z`; verified against the built manifest: package `com.adshield.pro`,
  20206 / 2.2.6, minSdk 29, targetSdk 36 — parsed from the signed APK with pyaxmlparser).
- The `android-build` CI workflow compiles every source, runs the JVM unit tests and
  assembles the release APK (R8 + resource shrinking). GitHub Actions secrets are not
  writable from this environment (HTTP 403), so CI produces `app-release-unsigned.apk`.
- The APK is signed **locally** with the operator key (`tools/sign-apk.mjs`,
  pure-JS JAR v1 + APK v2 + v3; verified afterwards with `apksigtool`: `v2 verified`,
  `v3 verified`). First release keystore: RSA-4096 / SHA-256, 10 000 days, in
  `signing/` (gitignored). **The operator must back up `signing/`** — every future
  release must be signed with the same key or Android will refuse the update.
  (The JS keystore reader requires store password == key password.)
- Transport: this sandbox cannot reach Actions artifact storage or `uploads.github.com`;
  the unsigned APK travels to the signer over a git tag (`apk-staging-unsigned`), and the
  signed APK travels back on `apk-staging-signed-v2.2.6`, whose push triggers the
  `apk-publish` workflow (from the tagged tree) to attach the asset to the release.
  Staging tags were deleted after publishing; `v2.2.6` points at the built commit.

## 4. Verification and honest status

| Claim | Status |
|---|---|
| Standalone suite green | **TRUE — `SUMMARY passed=336 failed=0` (both work streams + the 4 new regression tests)** |
| DNS wire suite green | **TRUE — 12/12 (run in CI on this merge)** |
| Full Android build + JVM unit tests | **TRUE — CI run 47831276454 green (compile, testDebugUnitTest, assembleRelease with R8)** |
| Release APK signature valid | **TRUE — apksigtool: v2 verified, v3 verified** |
| Release APK identity correct | **TRUE — manifest parsed from the signed APK: com.adshield.pro 2.2.6 (20206)** |
| Release matches the updater's rules | **TRUE — tag `v2.2.6` → code 20206 == built versionCode; one `.apk` asset; download URL is `https://github.com/.../releases/download/...`; asset `digest` == published SHA-256** |
| R8-minified release APK runtime behaviour | **NOT MEASURED ON A DEVICE** — proguard rules run in the build and unit tests pass against non-minified code, but no emulator/device was available |
| Keystore durability | **OPERATOR ACTION REQUIRED** — back up `signing/`; it is deliberately not in git |

## 5. Files changed this cycle

**Modified:** `app/build.gradle.kts` (version, updater repo fallback, honest partial/absent
signing handling), `.github/workflows/{android-build,core-verification}.yml`,
`core/{dns/DnsResponseValidator,intel/ThreatEngine,intel/UrlInspector,agents/AgentRuntime}.kt`,
`app/src/test/java/com/adshield/pro/core/CoreIntelligenceTest.kt`,
`docs/{GITHUB_UPDATES,BUILD_AND_SIGNING_GUIDE}.md`, `docs/verification/CORE_TEST_RUN.md`,
plus the merge commit (43 files from the parallel work stream).
**Added:** `.github/workflows/apk-publish.yml`, `tools/{sign-apk.mjs,package.json}`.
**Release:** `v2.2.6` with `AdShieldPro-2.2.6.apk`.

---

# Report #4 (2026-12-07): evolution intake EV-006 … EV-013 implemented (cores)

Task: *"What ef all your idea I add it" / "Add all"* — implement the eight improvement
proposals.

## What was built

All eight cores are platform-free, tested, and green in the standalone suite
(**371 passed, 0 failed** — 35 new tests):

| Item | Module | Safety property pinned by tests |
|---|---|---|
| EV-006 | `core/rules/AdaptiveRuleEngine.kt` | consent gate · probation · auto-revert (user report + anchored failures) · allowlist precedence · feature-flag rollback |
| EV-007 | `core/lists/ListDelta.kt` | signature mandatory (ECDSA P-256) · tamper/wrong-key rejected · expiry → bundled snapshot · atomic apply + revert · contradictory payloads malformed |
| EV-008 | `core/stats/AppPrivacySummary.kt` | per-app grouping · honest vendor breakdown · 7-day retention pruning |
| EV-009 | `core/stats/UpdateDriftDetector.kt` | new endpoints = leads · known-parent churn suppressed · empty baseline = no leads |
| EV-010 | `core/dns/BypassVisibility.kt` | exact resolver matching · honest Private-DNS parsing · coverage labels never claim the whole device |
| EV-011 | `core/intel/ThreatPack.kt` | boundary-safe pack matching · PH brand watchlist from `SENSITIVE_BRANDS` · lookalike lead, brand itself never |
| EV-012 | `core/federated/ShareGate.kt` | consent · local threshold · payload is domain+shape only (type-level) |
| EV-013 | `RulesCiReplayTest` + `tools/verification/rules-ci/` | known-good never blocked · known-bad always blocked · label-boundary matching |

## Honest status

- UI wiring (consent sheet, per-app screen, drift notification, settings rows) is **pending**
  and will ship in a CI-verified pass — BUG_HUNT_2 proved uncompiled UI is where bugs hide.
- EV-007's delta authoring pipeline and bundled public key are pending; the format and
  verifier are ready and tested.
- EV-011 ships **no fabricated ad domains**: the loader + brand watchlist are live, and
  domain entries arrive via EV-007 deltas after curation review.
- EV-012 is client-side only; the server/relay needs its own approved design first.
- Nothing here changes runtime behaviour yet: every entry point is additive and gated.

---

## Report #5 — Wiring the learned layer in (EV-006/008/010)

**Date:** 2026-12-07

**What was shipped (this pass):**
- `AdaptiveRulesCoordinator` (@Singleton) is the app-side home of the adaptive engine: serialised mutations, StateFlow snapshots for Compose, one shared instance for the DNS path and the UI.
- EV-006 is live end to end: the behavioural pipeline proposes rules (only when the user turned the feature on), the VPN service consults consented rules AFTER the curated engine with user-allowlist precedence (an explicit allow match never reaches the learned layer), and the Settings "Adaptive Privacy" panel shows every rule with a consent switch and a "report it broke something" button. Consent OFF reverts with an honest `consent withdrawn` audit reason (distinct from breakage reports). Master switch default OFF.
- EV-008/010 surface in the same panel: per-app 7-day privacy summary (bounded in-memory window, memory-only by policy) and the honest coverage line ("AdShield filtered N queries...") naming observed bypass signals.
- Two engine fixes from behavioural review: duplicate proposals are refused until the old rule is reverted; Private DNS mode parsing tolerates any separator.
- Suite: **372 passed / 0 failed**.

**Design decisions worth keeping:** the learned layer can never block without explicit per-rule consent AND the master switch; an explicit user allowlist wins over any learned rule; the app-blocking UI (EV-007) waits for an OS filter-policy design instead of shipping a lying toggle.

**Next:** app-kill-switch design (Android filter policy), update stability auto-off (EV-009), PACKAGE_REPLACED receiver, and the federation share flow (needs a server design).

---

## Report #6 — Update-drift (EV-009), PH watchlist in the engine (EV-011), new release key

**Date:** 2026-12-07

**Signing:** the original v2.2.6 keystore was confirmed unrecoverable; a NEW RSA-2048 release key was generated (`signing/adshield-release.jks`, alias `adshield`, recipe in `signing/credentials.txt` — gitignored as before). Consequence to state plainly in the next release notes: APKs signed with the new key cannot update the v2.2.6 install in place; users uninstall/reinstall once. If the original keystore is ever found, swap it back and the caveat disappears.

**EV-009 update drift — now working without a schema migration:** every attributed DNS endpoint is recorded per app version in preferences (bounded: 80 hosts/app, 60 apps — the repo's own CleanHistoryRecord pattern, zero Room migration risk). A version change in traffic IS the update moment: the old version's endpoints become the baseline and a watch starts for the new version. Completed watches run `UpdateDriftDetector` (empty baselines and shared-parent churn are never drift), surface an honest line in the Settings panel, and feed EV-006 proposals when adaptive rules are on — evidence only, consent still required, nothing auto-blocks. A `PACKAGE_REPLACED` receiver invalidates the attribution/version caches so updates are noticed immediately.

**EV-011 PH threat pack — wired:** `PhilippineThreatPack.lookalikeLead` now runs inside `ThreatEngine`'s lookalike analysis: a lookalike of a Philippine-watchlist brand adds curated evidence (weight 0.7) and cannot slip through the benign classification. Suite stays **372/0** (all goldens held).

**Design decisions:** drift detection rides on observed traffic rather than broadcasts alone (works even if the VPN was off during the update); baselines live in preferences, not Room (the verifier protects real migrations — there is deliberately no blind hand-written one); drift never disables anything automatically.
