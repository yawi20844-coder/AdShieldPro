# Core verification run

**Command:** `tools/build-standalone.sh`
**Environment:** JDK 17+ runtime, Kotlin compiler 2.5.x, no Gradle, no Android SDK, no network.
**Dates:** 2026-12-06 (first run), 2026-12-07 (verification pass 2)

```
SUMMARY passed=50 failed=0
```

All 50 tests in `app/src/test/java/com/adshield/pro/core/CoreIntelligenceTest.kt` pass (40 from
the first run + 10 regression tests added by the 2026-12-07 review pass). The same class runs
under JUnit 4 in `./gradlew testDebugUnitTest` when the Android toolchain is present (the
standalone harness only supplies a source-compatible shim so the suite is executable anywhere).

## Verification pass 2 — 2026-12-07

A full review of every file added by Report #1 found 13 defects (see Report #2 in
`docs/reports/DEVELOPMENT_REPORT.md`). Each fix is covered by a new test, so the suite is now
50 tests:

| Regression test | Defect covered |
|---|---|
| `homoglyph_leadingDigitsArePartOfANameNotLeetspeak` | digit-folding gate was dead code ("4chan" folded to "achan") |
| `dnsValidator_ancestryChecksRespectLabelBoundaries` | suffix check without '.' boundary accepted unrelated answer owners |
| `axmlParser_keepsAllActionsAcrossMultipleIntentFilters` | any inner end tag flushed the component and dropped actions |
| `threatEngine_anomalyLeadsAreNeverContradictedByNoAdverseSignal` | "No adverse signal" contradicted hosts that had anomaly leads |
| `aether_firstPartyShareCountsOnlyDnsInvisibleTraffic` | first-party share counted profile-allowed trackers |
| `coordinator_timeBudgetIsFlaggedAndHealthLabelMatchesIsolation` | time budget unenforced; health label claimed isolation 2 failures early |
| `sbomEngine_doesNotAttributeAVulnerabilityToASiblingArtifact` | prefix pattern matching flagged sibling artifacts |
| `cryptoInventory_hybridKexIsQuantumSafeWhileClassicKexIsNot` | "X25519MLKEM768" misclassified quantum-vulnerable |
| `urlInspector_scriptSchemesAreFlaggedEvenWhenTheValueIsNotAUrl` | `javascript:`/`data:` payloads hid behind the malformed short-circuit |
| `formatting_isLocaleIndependent` | locale-dependent `%.1f` formatting broke metric strings on comma-decimal locales |

The AXML fixture was also made well-formed (matching start/end tag nesting) and re-verified
against an independent parser — see `docs/verification/AXML_CROSSCHECK.md`.

## Added in this pass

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
