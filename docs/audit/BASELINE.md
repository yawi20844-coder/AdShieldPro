# Part 38 — Baseline audit (Generation 1)

**Audit date:** 2026-12-06
**Audited commit:** `c0c34e6` (branch base `main`)
**Application version:** `2.2.5` (`versionCode 20205`)
**Toolchain:** AGP 8.9.3, Kotlin 2.0.21, KSP 2.0.21-1.0.28, compileSdk/targetSdk 36, minSdk 29,
JVM target 17. **Build environment in the audit sandbox:** no JDK, no Android SDK available, so
Gradle/`assembleDebug`/`testDebugUnitTest` **could not be executed here**. What *was* executed is
recorded in `docs/verification/CORE_TEST_RUN.md`.

## 1. Existing architecture (verified by reading the source)

Package `com.adshield.pro`, single Gradle module `:app`, 13,921 Kotlin lines at baseline.

```
MainActivity (Compose, 5 bottom-nav tabs)
 └─ AdShieldViewModel (single VM, 741 lines)
     ├─ AdShieldRepository (981 lines) ── Room (v2) + DataStore
     ├─ FilterRuleEngine        (679 lines) AtomicReference snapshot, exact/subdomain/wildcard
     ├─ SystemOptimizerEngine   (966 lines)
     ├─ BrowserContentBlocker   (254 lines)
     └─ UpstreamDnsResolver     (357 lines) DoH/DoT/UDP-TCP, 1024-entry LRU
 AdShieldVpnService (614 lines) — VpnService, DNS-only TUN (10.215.173.2/32, fd00:ad5:1e1d::2/128)
 ├─ DnsPacketCodec   (306 lines) RFC1035 parser + synthetic responses
 ├─ IpPacketFraming  (374 lines) IPv4/IPv6 UDP+TCP framing, checksums
 └─ per-app attribution via ConnectivityManager.getConnectionOwnerUid
 Workers: FilterUpdateWorker, SmartOptimizationWorker, GitHubUpdateWorker
```

Layer boundaries are clean: `engine/*` has no Android UI dependency except `android.util.LruCache`
in the resolver; `core/*` (new) is 100% platform-free.

## 2. Implemented feature inventory (baseline)

| Area | Status | Evidence |
|---|---|---|
| DNS-only VPN filtering, DoH/DoT/UDP-TCP, fail-closed SERVFAIL | Working | `service/AdShieldVpnService.kt`, `engine/dns/*` |
| TTL-aware LRU cache, TCP fallback on TC=1 | Working | `UpstreamDnsResolver.resolve` |
| Rule engine: exact/subdomain/wildcard, allow>block, modes | Working | `FilterRuleEngine.evaluate` |
| Filter list sync with atomic write + rollback | Working | `AdShieldRepository.updateAllEnabledFilterLists` |
| Custom rules, conflict report, sandbox tester | Working | `RulesScreen`, `detectConflictsAndDuplicates` |
| Browser: request interception, tracking-param strip, cosmetic CSS | Working (in-app browser only) | `BrowserContentBlocker` |
| Stats: daily aggregates, top blocked, source effectiveness, chart | Working | Room `daily_stats`, `ActivityScreen` |
| Optimizer: RAM/storage/battery snapshots, junk scan, game booster | Working within Android limits | `SystemOptimizerEngine` |
| Update check (GitHub releases) + signed-APK handoff | Working | `update/GitHubUpdate.kt` |
| Per-app VPN exclusion, boot restore | Working | `VpnService.Builder.addDisallowedApplication`, `BootCompletedReceiver` |
| **Threat intelligence, APK analysis, SBOM, crypto audit, agents** | **Absent at baseline** | this audit |

## 3. Broken / incomplete / risky at baseline

| # | Finding | Severity | Status |
|---|---|---|---|
| B1 | Upstream DNS answers were trusted after a transaction-ID match only — no question-echo check, no compression-pointer hardening on *responses*, no private-address (rebinding) check | High | Fixed in `core/dns/DnsResponseValidator.kt` + test |
| B2 | An answer whose owner is unrelated to the question was accepted | High | Fixed (R8 rule) |
| B3 | `extractResponseTtlSeconds` returns 30 s for *any* non-zero RCODE including NXDOMAIN/SERVFAIL; acceptable but undocumented | Low | Documented |
| B4 | No detection of CNAME cloaking despite having the data | Medium | Fixed: `CnameAnalyzer` |
| B5 | No APK analysis: user cannot inspect a downloaded APK before install | High (product) | Fixed: `core/apk/*` |
| B6 | No supply-chain inventory; no SBOM | Medium | Fixed: `core/supplychain/SbomEngine.kt` |
| B7 | No measurement of detection quality anywhere | Medium | Fixed: `core/eval/DetectionMetrics.kt` |
| B8 | Single 741-line ViewModel will not scale; new state must not be crammed into it | Medium | Mitigated: new state lives in separate holders; VM only exposes them |
| B9 | `release` build refuses to build without signing keys (intentional); cannot produce a signed artifact in this sandbox | Info | Unchanged, correct |
| B10 | No JDK/Android SDK in the audit sandbox → Gradle verification impossible here | Info | Mitigated: standalone core harness |

## 4. Dependency inventory (baseline, from `gradle/libs.versions.toml`)

38 versioned libraries. Directly relevant security posture:
`okhttp 4.12.0` (no pinning configured — transport trust is the platform default),
`kotlinx-coroutines 1.9.0`, `room 2.6.1`, `work 2.10.0`, `hilt 2.52`, `webkit 1.12.1`.
No logging framework with JNDI (Log4j absent). No known-vulnerable component detected by the
bundled advisory snapshot at the versions declared.

## 5. Android compatibility (baseline)

`minSdk 29` (Android 10) → `targetSdk 36`. Foreground service type `specialUse` declared.
At baseline, `QUERY_ALL_PACKAGES` was declared (Play policy risk). The hardening pass removed it
and added launcher-scoped `<queries>` visibility for per-app exclusions and game discovery.
`REQUEST_INSTALL_PACKAGES` remains for the verified update flow. Cleartext traffic is disabled.
Backup disabled. VPN `SUPPORTS_ALWAYS_ON` metadata present.

## 6. Performance characteristics (static assessment only — **not measured**)

Packet path allocates per query (`DnsPacketCodec.parseQuery` copies the payload); acceptable at
DNS rates. One coroutine is launched per DNS packet — fine at typical rates, a known scaling
limit if a burst produces thousands of queries/second. Statistics updates take a mutex per query;
under sustained load this is the first hot spot to measure on device.

## 7. Test baseline

One Gradle test class (`AdShieldEngineTestSuite`, 429 lines, 10 tests) covering DNS codec,
framing/checksums, rule engine, list validation, browser blocker, DB migration. **Not executed in
this sandbox** (no Gradle/SDK). Post-audit addition: 34 executable core tests (see
`docs/verification/CORE_TEST_RUN.md`).

## 8. Technical debt register

1. `AdShieldViewModel` god-object (741 lines) — must not grow further.
2. Room v2 with `fallbackToDestructiveMigrationOnDowngrade()` — acceptable, documented.
3. `recordDnsQueryEvent` writes per query on a mutex — batch writes before scaling.
4. No resource-string extraction for all UI text (hardcoded English) — pre-existing, out of scope.
5. No CI configuration in repository — `tools/build-standalone.sh` provides the core gate.

## 9. Repo hygiene

`.gitignore` covers build outputs. `docs/` holds release/legal material. No secrets in tree.
Release signing is operator-provided via environment/gradle properties.
