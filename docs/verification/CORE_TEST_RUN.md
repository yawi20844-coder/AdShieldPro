# Core verification run

## v2.3.2 merge verification (2026-12-08)

**Commands:** `tools/build-standalone.sh` and `tools/standalone/dns-harness.sh`
**Environment:** JDK 17 runtime, Kotlin compiler 2.0.21, no Gradle, no Android SDK, no network.

```
SUMMARY passed=409 failed=0
DNS WIRE SUITE: 34 passed, 0 failed
```

The v2.3.2 merge combines the v2.3.1 intelligence/evolution suites with the DNS hardening,
configuration-validator, bundled-profile, and precedence suites. Merge-specific fixes covered
EDNS source inclusion, DNS name/framing validation, protected DoH bootstrap, resolver-client
lifecycle, and cross-file restore/DAO API compatibility.

---

## Previous merged work-stream run

**Command:** `tools/build-standalone.sh`
**Environment:** JDK 17+ runtime, Kotlin compiler 2.5.0, no Gradle, no Android SDK, no network.
**Date:** 2026-12-07 (merged work streams; earlier runs below)

```
SUMMARY passed=371 failed=0
```

All 371 tests pass across the full standalone suite: `CoreIntelligenceTest.kt` and the
per-module test classes (DNS cache policy, wire checksums, ENS/EDNS, coalescing, AXML,
crypto inventory, SBOM, URL inspector, detection metrics, …). A second, independent
suite covers the DNS wire layer:

```
$ tools/standalone/dns-harness.sh
DNS WIRE SUITE: 12 passed, 0 failed
```

## Evolution intake (2026-12-07, EV-006 … EV-013)

The eight improvement proposals in `docs/evolution/EVOLUTION_BACKLOG.md` shipped as
platform-free core modules with 35 new tests (336 → 371):

| Suite | Covers |
|---|---|
| `AdaptiveRuleEngineTest` (8) | consent gate, probation, auto-revert (user report + anchored failures), allowlist precedence, flag rollback |
| `ListDeltaTest` (6) | signature mandatory, tamper/wrong-key rejection, expiry, atomic apply + revert, malformed/contradictory payloads |
| `AppPrivacySummaryTest` (3) | per-app grouping, vendor breakdown, retention pruning |
| `UpdateDriftDetectorTest` (4) | drift leads, shared-parent suppression, empty-baseline rule |
| `BypassVisibilityTest` (3) | exact resolver matching, Private-DNS parsing, honest coverage labels |
| `ThreatPackTest` (4) | pack loader, boundary-safe matching, PH brand watchlist, golden lookalike rule |
| `ShareGateTest` (4) | consent, local threshold, domain+shape-only payload |
| `RulesCiReplayTest` (3) | known-good never blocked, known-bad always blocked, label-boundary matching (EV-013 gate) |

## Merged work-stream verification (2026-12-07)

After merging the two parallel work streams (bug-hunt/DNS-engine line and the
verification-pass-2 line), four defects were found that had survived BOTH suites; each
now has a regression test at the end of `CoreIntelligenceTest.kt`:

| Test | Defect |
|---|---|
| `dnsValidator_ancestryChecksRespectLabelBoundaries` | ancestry suffix check without a '.' boundary accepted forged answer owners (`e.com` for `www.example.com`) |
| `threatEngine_anomalyLeadsAreNeverContradictedByNoAdverseSignal` | a host with beacon leads received a "No adverse signal" contradiction |
| `coordinator_timeBudgetIsFlaggedAndHealthLabelMatchesIsolation` | the health label claimed "isolated" at 3 failures (isolation starts at 5); the wall-clock budget was never measured |
| `urlInspector_brandInRegistrableLabelIsReportedWithoutSubdomains` | brand hidden in the registrable label (`thebpi.com`) matched but the finding was swallowed when the subdomain was blank |

Historical runs (each accurate for its date and scope):

---

**Date:** 2026-12-06

```
SUMMARY passed=69 failed=0
```

All 69 tests pass: 59 in `CoreIntelligenceTest.kt` plus 10 in the new
`DnsCachePolicyTest.kt`. A second, independent suite covers the DNS wire layer:

```
$ tools/standalone/dns-harness.sh
DNS WIRE SUITE: 12 passed, 0 failed
``` The same
class runs under JUnit 4 in `./gradlew testDebugUnitTest` when the Android toolchain is present
(the standalone harness only supplies a source-compatible shim so the suite is executable
anywhere).

## Added: BUG HUNT 2 — build + DNS completeness

| Area | Tests |
|---|---|
| Cache policy | 10 in `DnsCachePolicyTest.kt`: SERVFAIL/REFUSED/FORMERR/truncated never cached, TTL floor/ceiling, negative-answer ceiling, **no shortening of a better cached entry** |
| Wire checksums | `ipv4_header_checksum_verifies`, `ipv4_udp_response_has_zero_transport_checksum_after_the_pseudo_header`, `ipv6_udp_response_transport_checksum_verifies`, `response_addresses_and_ports_are_swapped` |
| Answer-set TTL | `ttlIsTheMinimumAcrossTheAnswerSet_notTheFirstRecord`, `ttlExtractionIgnoresTheOptPseudoRecord`, `ttlExtractionReturnsNullForAnEmptyAnswerSet`, `hostileTruncatedAnswerSetDoesNotThrow` |
| QNAME 0x20 | `qnameCaseRandomisationUpperCasesOnlyLettersAndPreservesTheQueryShape`, `aSpoofedAnswerWithTheWrongLetterCaseIsDetected`, `randomisationIsSkippedForQueriesItCannotWalk`, `randomisationNeverTouchesNonLetterLabels` |

Findings and severities: `docs/reports/BUG_HUNT_2.md`.
Android build evidence (APK size + GitHub artifact digest): same document.

## Added: UI upgrade round 2

| Area | Tests |
|---|---|
| Canvas geometry | `kitGeometry_producesFiniteCoordinatesForEveryComponent`, `kitGeometry_normalisationIsMonotonicAndSane` |
| Risk index | 4 tests incl. `riskIndex_criticalCannotBeDilutedByNoise`, `riskIndex_rejectionsAreCapped` |

Details: `docs/reports/UI_UPGRADE_2.md`.

## Added: UI integration round 1

| Area | Tests |
|---|---|
| Presentation honesty | `presentation_neverRendersBarePercentagesOrAlarmistVerdicts`, `presentation_emptyStateAndTrustWordingStayHonest` |
| Receipt integrity | `receipts_payloadBindsSeverityAndEvidenceCount` |

Details: `docs/reports/UI_INTEGRATION_1.md`.

## Added: bug-hunt round 1

| Area | Tests |
|---|---|
| Resolver fail-closed adapter | `answerValidationAdapter_failsClosedAndNeverCachesRejectedAnswers` |
| AXML multi-filter components | `axmlParser_keepsMultiFilterComponentsIntact` |
| Evidence receipts | `receipts_detectTamperingReorderingAndDroppedTails` |
| Trust compiler | `trustCompiler_earnsSlowlyButRevokesImmediatelyAndExpires` |
| Evidence decay | `evidenceDecay_*` (2) |
| Categorical-claim gate | `gate_categoricalClaimsCanNeverAuthorizeActionAlone` |
| Locale safety | `numFormat_*`, `localeSafeText_*` |

Details and severity per defect: `docs/reports/BUG_HUNT_1.md`.

## Added in the previous pass

| Area | Tests |
|---|---|
| Event orchestration (Part 29) | `eventBus_correlatesDeduplicatesAndPrioritises`, `eventBus_isolatesFailingSubscribersAndEnforcesResponsePolicy` |
| Prediction (Part 25) | `prediction_refusesToReportATrendFromNoise`, `prediction_detectsARealTrendAndRefusesThinHistory`, `prediction_reliabilityEstimateKeepsIntervalsHonest` |

Two of these were written after the implementation refused my first expectations: the response
policy asked the user instead of escalating on single-source evidence (correct), and the priority
formula ranked a high-confidence single finding above a mixed-confidence cluster (also correct —
breadth is only comparable at equal severity and confidence). The tests were corrected to isolate
one variable at a time; the implementation was not bent to match the test.

## Code auditor (CA-1 … CA-7)

`core/audit/CodeAuditor.kt` executes seven security-invariant rules against the real repository
files and is asserted by `codeAuditor_securityInvariantsHoldInRepository`:

| Rule | Invariant | Result |
|---|---|---|
| CA-1 | Encrypted DNS never downgrades to plaintext; SERVFAIL path present | PASS |
| CA-2 | Only the two /32 and /128 DNS routes enter the tunnel (no 0.0.0.0/0) | PASS |
| CA-3 | No deprecated crypto primitives (MD5/SHA-1/DES/RC4) in production code | PASS |
| CA-4 | Cleartext traffic and backup disabled in the manifest | PASS |
| CA-5 | The intelligence core performs no live networking | PASS |
| CA-6 | Upstream resolver sockets are protected from the tunnel | PASS |
| CA-7 | Optional agents are isolated; the DNS service does not depend on them | PASS |

## Scope of what this proves

- Every algorithm in `com.adshield.pro.core` compiles and behaves as asserted against labelled
  inputs, adversarial inputs and boundary values.
- Detection quality on the bundled 24-sample set meets the stated thresholds (0 false negatives,
  ≤10% false positive rate). **This is not a general accuracy claim** — the metrics layer flags
  the sample as below the 100-sample reporting bar, and that flag is itself asserted.

## Scope of what this does **not** prove

- Anything about Android runtime behaviour (tunnel, sockets, WorkManager, UI).
- Real-world detection rates.
- Performance on device.
- That the Android app builds — that requires Gradle + Android SDK and is recorded separately.

## v3.2.0 correctness hardening (2026-12-08)

Commit `295c0c2` passed GitHub Actions core verification run
[`48234138717`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48234138717) with exit 0:
`SUMMARY passed=428 failed=0 elapsedMs=1401`.
The suite covers generation-safe coalescing/admission, strict IP syntax, A/AAAA DoH bootstrap,
SERVFAIL-only encrypted failure, graceful TCP idle expiry, restore preservation, normalized
settings persistence, wildcard deduplication, atomic update staging, adaptive exceptions, APK
permission normalization, and the corrected detector/suffix regressions. See
`docs/reports/V3_2_HARDENING.md` for the defect-to-test map.

Android and device evidence is recorded separately; a passing core suite does not satisfy the
production release-safety gate on its own.
