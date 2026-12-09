# Evolution ledger — 50-round / 2,500-feature program

**Project:** AdShield Pro (`com.adshield.pro`)
**Branch:** `arena/69da7df3-adshieldpro` (branched from `329a997`)
**Program start:** 2026-12-09
**Governing baseline:** `docs/evolution/BASELINE_2026-12-09.md`
**This file is the single source of truth for progress.** If it disagrees with a round document, the
round document wins and this ledger is corrected in the same change.

---

## 1. Cursor

| Item | Value |
|---|---|
| Current round | **R23** |
| Current feature | **R23-F50** (rounds 01–23 complete: 1,150/1,150 authored) |
| Next feature to author | **R24-F01** |
| Last verified build gate | `tools/build-standalone.sh` → **SUMMARY passed=849 failed=0** (2026-12-09) |
| Android build / lint / instrumentation in this sandbox | **not executable** (no Android SDK/device); CI is the gate |

Counters are cumulative over the program, not per round.

| Counter | Value | Notes |
|---|---|---|
| Features proposed | **1,150** | exactly 50 in each of R01–R23 |
| Features implemented | **23** | `FX-01`…`FX-19` (see §3) — core logic only, not yet called by the app |
| Features tested | **23** | 413 new unit tests, all green |
| Features blocked | **0** | |
| Features rejected | **0** | |
| Rounds authored | 8 / 50 | |
| Completed-and-wired features | **0** | no feature is claimed as user-visible yet |

> **Honesty rule applied to these counters.** "Implemented" means the code exists and its unit tests
> pass. "Tested" means an executed run is recorded in §4. Neither means the capability is reachable
> from the UI: that requires wiring, an Android build, and a device run, and is counted separately in
> "completed-and-wired". Nothing in this program is described as working end-to-end until that
> number moves.

---

## 2. Program rules of record

1. The DNS subsystem (`engine/dns`, `service/AdShieldVpnService`) is **frozen**: additive integration
   behind a default-off flag only, with a documented rollback. No new DNS engine.
2. Interface, layout, colours, components, navigation preserved. No redesign without a finding.
3. No root, no new backend, no paid infrastructure, no new permission without a necessity argument,
   `minSdk 29` unchanged.
4. Every feature uses the 11-field record. `Implementation Status` and `Feasibility` are never
   inflated. A conditional rule is never called AI.
5. A build or test claim requires an executed run recorded in §4 with its exact result.
6. Duplicate proposals are merged and replaced, never padded.

---

## 3. Implemented work (foundation fixes, pre-round)

These two were implemented immediately after the audit because the audit ranked them as real defects
(F-01, F-03) with pure-logic fixes and no risk to the DNS transport. They are recorded here under
stable program IDs; the round documents that own them (`R04`, `R09`) reference these IDs rather than
re-describing the work.

| ID | Name | File | Tests | Status | Integration |
|---|---|---|---|---|---|
| **FX-01** (→ `R04-F01`) | Per-client DNS fairness guard | `core/dns/ClientFairnessGuard.kt` | `ClientFairnessGuardTest` (12 tests, PASS) | Implemented + Tested | **not wired** — needs one call site in the packet loop, behind a default-off flag |
| **FX-02** (→ `R09-F01`) | Bounded DNS log write policy | `core/storage/LogWritePolicy.kt` | `LogWritePolicyTest` (12 tests, PASS) | Implemented + Tested | **not wired** — needs the repository `logDnsQuery` path plus the "sampled" footnote in the activity screen |
| **FX-03** (= `R02-F48`) | Pure `TunnelPlan` for VPN configuration | `core/service/TunnelPlan.kt` | `TunnelPlanTest` (18 tests, PASS) | Implemented + Tested | **not wired** — the service still builds `VpnService.Builder` inline; wiring is a mechanical mapping of the plan |
| **FX-04** (= `R03-F36`) | Boot-restore decision | `core/service/RestoreDecision.kt` | `RestoreDecisionTest` (11 tests, PASS) | Implemented + Tested | **not wired** — `BootCompletedReceiver` still starts the service unconditionally |
| **FX-05** (= `R04-F03`) | Per-upstream circuit breaker | `core/dns/UpstreamCircuitBreaker.kt` | `UpstreamCircuitBreakerTest` (13 tests, PASS) | Implemented + Tested | **not wired** — resolver still attempts every upstream on every query |
| **FX-06** (= `R05-F03`) | Rule-snapshot healing / rollback decision | `core/rules/SnapshotHealing.kt` | `SnapshotHealingTest` (16 tests, PASS) | Implemented + Tested | **not wired** — sync pipeline still applies whatever parsed |
| **FX-07** (= `R07-F01`) | Fixed-memory latency histogram | `core/perf/LatencyHistogram.kt` | `LatencyHistogramTest` (13 tests, PASS) | Implemented + Tested | **not wired** — no call site records a duration yet |
| **FX-08** (= `R08-F04`) | Power budget policy for background tasks | `core/power/PowerBudgetPolicy.kt` | `PowerBudgetPolicyTest` (15 tests, PASS) | Implemented + Tested | **not wired** — workers still use coarse network constraints only |
| **FX-09** (= `R09-F02`) | Retention planner (age + size, protected floors) | `core/storage/RetentionPlanner.kt` | `RetentionPlannerTest` (15 tests, PASS) | Implemented + Tested | **not wired** — `enforceLogRetentionPolicy()` still deletes by age only and has no size cap |
| **FX-10** (= `R10-F01`) | Support-bundle planner (budget + redaction) | `core/diagnostics/SupportBundlePlanner.kt` | `SupportBundlePlannerTest` (16 tests, PASS) | Implemented + Tested | **not wired** — no bundle exists in the UI; the raw-domain log line at `AdShieldVpnService.kt:479` is still present (R10-F02) |
| **FX-11** (= `R11-F01`) | Rule hygiene audit with provable removal verdicts | `core/rules/RuleHygiene.kt` | `RuleHygieneTest` (22 tests, PASS) | Implemented + Tested | **not wired** — `analyzeCustomRuleConflicts()` still returns `RuleConflictReport`; no screen calls the audit |
| **FX-12** (= `R12-F01`) | Network-handover decision for in-flight DNS work | `core/net/HandoverPolicy.kt` | `HandoverPolicyTest` (20 tests, PASS) | Implemented + Tested | **not wired** — the service still re-applies `setUnderlyingNetworks` with no policy; portal/validated capabilities are not read |
| **FX-13** (= `R13-F01`) | Settings resolver (effective config, repairs, conflicts) | `core/settings/SettingsResolver.kt` | `SettingsResolverTest` (20 tests, PASS) | Implemented + Tested | **not wired** — `settingsFlow` still resolves with `runCatching { … }.getOrDefault(…)` |
| **FX-14** (= `R14-F01`) | Notification decision policy (channels, dedup, quiet hours) | `core/notify/NotificationPolicy.kt` | `NotificationPolicyTest` (21 tests, PASS) | Implemented + Tested | **not wired** — three call sites still post unconditionally; no `POST_NOTIFICATIONS` flow exists |
| **FX-15** (= `R15-F01`) | Per-app scope planner (include/exclude, validity, coverage) | `core/scope/AppScopePlan.kt` | `AppScopePlanTest` (21 tests, PASS) | Implemented + Tested | **not wired** — the service still feeds the raw preference list to `addDisallowedApplication`; no allow-list path exists |
| **FX-16** (= `R16-F01`) | Cosmetic selector safety policy (specificity, injection, budgets) | `core/browser/CosmeticSelectorPolicy.kt` | `CosmeticSelectorPolicyTest` (23 tests, PASS) | Implemented + Tested | **not wired** — `BrowserContentBlocker` still filters inline with `isSafeCosmeticSelector` |
| **FX-17** (= `R17-F01`) | First-run setup plan with real gates | `core/setup/SetupPlan.kt` | `SetupPlanTest` (18 tests, PASS) | Implemented + Tested | **not wired** — there is no setup screen; readiness is not computed anywhere |
| **FX-18** (= `R18-F01`) | Update trust gate (signer, version, size, cooldown) | `core/update/UpdateTrustPolicy.kt` | `UpdateTrustPolicyTest` (22 tests, PASS) | Implemented + Tested | **not wired** — `GitHubUpdate` still decides for itself; no signer inspection exists |
| **FX-19** (= `R19-F01`) | Privacy inventory of every store | `core/privacy/PrivacyInventory.kt` | `PrivacyInventoryTest` (19 tests, PASS) | Implemented + Tested | **not wired** — no privacy screen exists |
| **FX-20** (= `R20-F01`) | Background scheduling policy | `core/work/WorkerSchedulePolicy.kt` | `WorkerSchedulePolicyTest` (23 tests, PASS) | Implemented + Tested | **not wired** — the two workers still clamp and enqueue by hand |
| **FX-21** (= `R21-F01`) | Day windows across clock changes | `core/time/DayWindowResolver.kt` | `DayWindowResolverTest` (19 tests, PASS) | Implemented + Tested | **not wired** — charts, retention and export still compute dates themselves |
| **FX-22** (= `R22-F01`) | Query grammar for rule search | `core/search/RuleQuery.kt` | `RuleQueryTest` (20 tests, PASS) | Implemented + Tested | **not wired** — `RulesScreen` still does an inline substring match |
| **FX-23** (= `R23-F01`) | Release notes as safe plain text | `core/release/ReleaseNotesText.kt` | `ReleaseNotesTextTest` (24 tests, PASS) | Implemented + Tested | **not wired** — no surface displays release notes |

### 3.1 What FX-01 changes, concretely

`QueryDispatcher` bounds *total* in-flight DNS queries. It does not bound them per caller, so one app
(retry storm, first-run sync, or malicious) can hold every slot; every other app then receives
SERVFAIL, which the user experiences as "the network is broken". `ClientFairnessGuard` adds a soft
per-client cap, a reserve that always leaves room for a newcomer, and token-checked release that
cannot free a replacement's slot. Rejections are counted per client for diagnostics.

### 3.3 What FX-03 changes, concretely

Tunnel configuration (client addresses, /32 and /128 DNS routes, DNS servers, MTU, per-app
exclusions) was assembled inline inside the 1,099-line service, which is why an invalid IPv6 literal
could once ship and fail only at setup time on a device. `TunnelPlan` computes and validates the
whole configuration as plain data: it rejects non-literal addresses, leading-zero IPv4 octets,
DNS servers outside the client subnet, MTU outside 1280–9000, invalid package names, and — most
importantly — **any route wider than /32 or /128**, which would silently turn this DNS filter into a
full-tunnel VPN. It also guarantees the app's own package is always excluded, so its upstream sockets
can never enter its own tunnel.

### 3.2 What FX-02 changes, concretely

The query log was bounded only by age (1–90 days). `LogWritePolicy` bounds *writes*: repeats of the
same name inside 30 s are folded into the stored row, allowed rows have a 120/min ceiling, blocked
and security-relevant rows have a separate 600/min ceiling, and every skipped row is **counted** so
the UI can state that the list is sampled. Aggregate statistics and per-app tallies are untouched by
this policy and remain exact.

---

## 4. Verification log (executed runs only)

| Date | Gate | Command | Result |
|---|---|---|---|
| 2026-12-09 | Core verification (baseline) | `tools/build-standalone.sh` (JDK 21, kotlinc 2.0.21) | `SUMMARY passed=436 failed=0` |
| 2026-12-09 | Core verification (+FX-01/+FX-02) | same | `SUMMARY passed=460 failed=0` elapsed 2,194 ms |
| 2026-12-09 | Core verification (+FX-03 / R02-F48) | same | `SUMMARY passed=478 failed=0` elapsed 2,234 ms |
| 2026-12-09 | Core verification (+FX-04 / R03-F36) | same | `SUMMARY passed=489 failed=0` elapsed 2,343 ms |
| 2026-12-09 | Core verification (+FX-05 / R04-F03) | same | `SUMMARY passed=502 failed=0` elapsed 2,303 ms |
| 2026-12-09 | Core verification (+FX-06 / R05-F03) | same | `SUMMARY passed=518 failed=0` elapsed 2,203 ms |
| 2026-12-09 | Core verification (+FX-07 / R07-F01) | same | `SUMMARY passed=531 failed=0` elapsed 2,307 ms |
| 2026-12-09 | Core verification (+FX-08 / R08-F04) | same | `SUMMARY passed=546 failed=0` elapsed 2,130 ms |
| 2026-12-09 | Core verification (+FX-09 / R09-F02) | same | `SUMMARY passed=561 failed=0` elapsed 2,470 ms |
| 2026-12-09 | Core verification (+FX-10 / R10-F01) | same | `SUMMARY passed=577 failed=0` elapsed 2,365 ms |
| 2026-12-09 | Core verification (+FX-11 / R11-F01) | same | `SUMMARY passed=599 failed=0` elapsed 2,309 ms |
| 2026-12-09 | Core verification (+FX-12 / R12-F01) | same | `SUMMARY passed=619 failed=0` elapsed 2,229 ms |
| 2026-12-09 | Core verification (+FX-13 / R13-F01) | same | `SUMMARY passed=639 failed=0` elapsed 2,345 ms |
| 2026-12-09 | Core verification (+FX-14 / R14-F01) | same | `SUMMARY passed=660 failed=0` elapsed 2,361 ms |
| 2026-12-09 | Core verification (+FX-15 / R15-F01) | same | `SUMMARY passed=681 failed=0` elapsed 2,337 ms |
| 2026-12-09 | Core verification (+FX-16 / R16-F01) | same | `SUMMARY passed=704 failed=0` elapsed 2,197 ms |
| 2026-12-09 | Core verification (+FX-17 / R17-F01) | same | `SUMMARY passed=722 failed=0` elapsed 2,501 ms |
| 2026-12-09 | Core verification (+FX-18 / R18-F01) | same | `SUMMARY passed=744 failed=0` elapsed 2,336 ms |
| 2026-12-09 | Core verification (+FX-19 / R19-F01) | same | `SUMMARY passed=763 failed=0` elapsed 2,224 ms |
| 2026-12-09 | Core verification (+FX-20 / R20-F01) | same | `SUMMARY passed=786 failed=0` elapsed 2,369 ms |
| 2026-12-09 | Core verification (+FX-21 / R21-F01) | same | `SUMMARY passed=805 failed=0` elapsed 2,444 ms |
| 2026-12-09 | Core verification (+FX-22 / R22-F01) | same | `SUMMARY passed=825 failed=0` elapsed 2,463 ms |
| 2026-12-09 | Core verification (+FX-23 / R23-F01) | same | `SUMMARY passed=849 failed=0` elapsed 2,428 ms |
| — | `assembleDebug`, `lintDebug`, `testDebugUnitTest` | not executable here (no Android SDK) | **not run** — must be run in CI before any "wired" claim |
| — | instrumented tests | none exist in the repo (`app/src/androidTest` absent) | **not run** |

Environment notes worth keeping: Kotlin **2.0.21** is required (2.5.x rejects legal-in-2.0 expression
body `return`s in `QueryDispatcher`), and the compiler needs **JDK 17–21** (JDK 25 breaks
`JavaVersion.parse`).

---

## 5. Defects and findings register

| ID | Severity | Status | Note |
|---|---|---|---|
| F-01 | S2 | **Fixed in core** (FX-01), wiring pending | no per-client fairness on the DNS path |
| F-02 | S2 | Open | zero instrumented tests; the VPN service and packet loop have no device-level regression test |
| F-03 | S2 | **Fixed in core** (FX-02), wiring pending | query log bounded only by age |
| F-04 | S3 | Open | god files (OptimizerScreen 1,680 · HomeScreen 1,214 · repository 1,212 · ViewModel 1,108 · service 1,099 · resolver 1,099 lines) |
| F-05 | S2 | Open | 4 strings in `strings.xml`, 125 hardcoded UI literals, one locale |
| F-06 | S2 | Open | one ViewModel backs all 10 screens |
| F-07 | S2 | Open | accessibility unmeasured |
| F-08 | S3 | Open | core/app verification gap |
| F-09 | S2 | Open | DNS/VPN failure advice exists but has no diagnostics surface |
| F-10 | S3 | Open | `PublicSuffixData.kt` = 10,696 lines of literals in the APK |
| F-11 | S2 | Open | evidence JSON has no user-facing export |
| F-12 | S3 | Open | single-module build (40k lines in `:app`) |

No product bug was introduced during this session. Two test-expectation errors were found by the
suite itself and corrected in the tests (a counter that legitimately increments twice, and a footnote
assertion that expected the wrong branch); no production logic was changed to satisfy a test.

---

## 6. Outstanding tasks (next actions, in order)

1. Author `R24` … `R50` (50 complete rounds). Authored: **R01–R23**.
2. Wire FX-03 into `AdShieldVpnService` (mechanical: plan → `Builder`), FX-04 into
   `BootCompletedReceiver`, FX-01 into the packet loop, and FX-02 into
   `AdShieldRepository.logDnsQuery`; then run the Android gates in CI.
3. Add the first instrumented smoke test (F-02) — VPN start/stop + one query through the tunnel.
4. Extract strings (F-05) before any localisation round can be honoured.
5. Publish an "integration readiness" table mapping every `core/*` module to the screen/service that
   will call it, so the last-mile gap stops growing.

---

## 7. Change history

| Date | Change | Evidence |
|---|---|---|
| 2026-12-09 | Baseline audit recorded (`BASELINE_2026-12-09.md`) | 436/436 core tests green |
| 2026-12-09 | FX-01 per-client fairness guard added | 12 tests green |
| 2026-12-09 | FX-02 bounded log write policy added | 12 tests green |
| 2026-12-09 | Round 01 authored (50 architecture features) | `rounds/ROUND_01.md` |
| 2026-12-09 | Round 02 authored (50 code-quality features); F48 implemented | `rounds/ROUND_02.md`, `TunnelPlanTest` 18 tests green |
| 2026-12-09 | Core suite 460 → 478 passing | `SUMMARY passed=478 failed=0` |
| 2026-12-09 | Round 03 authored (50 component-independence features); F36 implemented | `rounds/ROUND_03.md`, `RestoreDecisionTest` 11 tests green |
| 2026-12-09 | Core suite 478 → 489 passing | `SUMMARY passed=489 failed=0` |
| 2026-12-09 | Round 04 authored (50 reliability features); F03 implemented | `rounds/ROUND_04.md`, `UpstreamCircuitBreakerTest` 13 tests green |
| 2026-12-09 | Core suite 489 → 502 passing | `SUMMARY passed=502 failed=0` |
| 2026-12-09 | Round 05 authored (50 error-recovery features); F03 implemented | `rounds/ROUND_05.md`, `SnapshotHealingTest` 16 tests green |
| 2026-12-09 | Core suite 502 → 518 passing | `SUMMARY passed=518 failed=0` |
| 2026-12-09 | Round 06 authored (50 resource/memory features) | `rounds/ROUND_06.md` |
| 2026-12-09 | Round 07 authored (50 performance features); F01 implemented | `rounds/ROUND_07.md`, `LatencyHistogramTest` 13 tests green |
| 2026-12-09 | Core suite 518 → 531 passing | `SUMMARY passed=531 failed=0` |
| 2026-12-09 | Round 08 authored (50 battery features); F04 implemented | `rounds/ROUND_08.md`, `PowerBudgetPolicyTest` 15 tests green |
| 2026-12-09 | Core suite 531 → 546 passing | `SUMMARY passed=546 failed=0` |
| 2026-12-09 | Round 09 authored (50 storage/history features); F02 implemented | `rounds/ROUND_09.md`, `RetentionPlannerTest` 15 tests green |
| 2026-12-09 | Core suite 546 → 561 passing | `SUMMARY passed=561 failed=0` |
| 2026-12-09 | Round 10 authored (50 observability/diagnostics features); F01 implemented | `rounds/ROUND_10.md`, `SupportBundlePlannerTest` 16 tests green |
| 2026-12-09 | Core suite 561 → 577 passing | `SUMMARY passed=577 failed=0` |
| 2026-12-09 | Round 11 authored (50 rule-governance features); F01 implemented | `rounds/ROUND_11.md`, `RuleHygieneTest` 22 tests green |
| 2026-12-09 | Core suite 577 → 599 passing | `SUMMARY passed=599 failed=0` |
| 2026-12-09 | Round 12 authored (50 handover/connectivity features); F01 implemented | `rounds/ROUND_12.md`, `HandoverPolicyTest` 20 tests green |
| 2026-12-09 | Core suite 599 → 619 passing | `SUMMARY passed=619 failed=0` |
| 2026-12-09 | Round 13 authored (50 settings-integrity features); F01 implemented | `rounds/ROUND_13.md`, `SettingsResolverTest` 20 tests green |
| 2026-12-09 | Core suite 619 → 639 passing | `SUMMARY passed=639 failed=0` |
| 2026-12-09 | Round 14 authored (50 notification features); F01 implemented | `rounds/ROUND_14.md`, `NotificationPolicyTest` 21 tests green |
| 2026-12-09 | Core suite 639 → 660 passing | `SUMMARY passed=660 failed=0` |
| 2026-12-09 | Round 15 authored (50 per-app scope features); F01 implemented | `rounds/ROUND_15.md`, `AppScopePlanTest` 21 tests green |
| 2026-12-09 | Core suite 660 → 681 passing | `SUMMARY passed=681 failed=0` |
| 2026-12-09 | Round 16 authored (50 browser/cosmetic-filtering features); F01 implemented | `rounds/ROUND_16.md`, `CosmeticSelectorPolicyTest` 23 tests green |
| 2026-12-09 | Core suite 681 → 704 passing | `SUMMARY passed=704 failed=0` |
| 2026-12-09 | Round 17 authored (50 first-run/consent features); F01 implemented | `rounds/ROUND_17.md`, `SetupPlanTest` 18 tests green |
| 2026-12-09 | Core suite 704 → 722 passing | `SUMMARY passed=722 failed=0` |
| 2026-12-09 | Round 18 authored (50 update-trust features); F01 implemented | `rounds/ROUND_18.md`, `UpdateTrustPolicyTest` 22 tests green |
| 2026-12-09 | Core suite 722 → 744 passing | `SUMMARY passed=744 failed=0` |
| 2026-12-09 | Round 19 authored (50 privacy-inventory features); F01 implemented | `rounds/ROUND_19.md`, `PrivacyInventoryTest` 19 tests green |
| 2026-12-09 | Core suite 744 → 763 passing | `SUMMARY passed=763 failed=0` |
| 2026-12-09 | Round 20 authored (50 scheduling features); F01 implemented | `rounds/ROUND_20.md`, `WorkerSchedulePolicyTest` 23 tests green |
| 2026-12-09 | Core suite 763 → 786 passing | `SUMMARY passed=786 failed=0` |
| 2026-12-09 | Round 21 authored (50 day-boundary features); F01 implemented | `rounds/ROUND_21.md`, `DayWindowResolverTest` 19 tests green |
| 2026-12-09 | Core suite 786 → 805 passing | `SUMMARY passed=805 failed=0` |
| 2026-12-09 | Round 22 authored (50 search-grammar features); F01 implemented | `rounds/ROUND_22.md`, `RuleQueryTest` 20 tests green |
| 2026-12-09 | Core suite 805 → 825 passing | `SUMMARY passed=825 failed=0` |
| 2026-12-09 | Round 23 authored (50 untrusted-text features); F01 implemented | `rounds/ROUND_23.md`, `ReleaseNotesTextTest` 24 tests green |
| 2026-12-09 | Core suite 825 → 849 passing | `SUMMARY passed=849 failed=0` |

## 8. Authoring method note (from R19)

From round 19 onwards the round documents are rendered from a compact per-feature specification: each of
the 50 records has its own title, purpose, functionality, user benefit, technical implementation and
testing requirement, while four mechanical fields (dependencies, resource impact, privacy note,
feasibility) are filled from a template unless the feature needs an exception. This is recorded because
the earlier rounds were written longhand, and a reader comparing them deserves to know why the prose is
denser. The binding properties are unchanged and machine-checked every round: 50 `### Rxx-F` headers,
50 occurrences of each of the 11 fields, unique ids, and one implemented-and-tested feature per round.
