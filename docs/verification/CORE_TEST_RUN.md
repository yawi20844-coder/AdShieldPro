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

## 2026-12-09 — Evolution program foundation (FX-01, FX-02)

Run executed in the audit sandbox with JDK 21 (Temurin) and kotlinc **2.0.21**, no Android SDK,
no network access at test time:

```
SUMMARY passed=460 failed=0 elapsedMs=2194
```

Changes covered: `core/dns/ClientFairnessGuard.kt` (12 tests) and
`core/storage/LogWritePolicy.kt` (12 tests), both registered in
`tools/build-standalone.sh` and `tools/standalone/TestSuiteRunner.kt`. The 24 new tests bring the
suite from 436 to 460.

Two failures were produced by the suite during development and were **test-expectation** errors, not
product defects: a suppressed-row counter that correctly incremented twice, and a footnote assertion
that checked the wrong disclosure branch. Both tests were corrected; no production logic was altered
to make them pass.

Neither module is called by the Android app yet. They are pure, tested logic only, and no user-visible
capability is claimed for them. Wiring requires an Android build and a device run, which this
environment cannot perform.

## 2026-12-09 — Round 02 implementation (R02-F48, `TunnelPlan`)

```
SUMMARY passed=478 failed=0 elapsedMs=2234
```

`core/service/TunnelPlan.kt` (18 tests in `TunnelPlanTest`) moves VPN tunnel configuration out of
`AdShieldVpnService` into a pure, validated plan: literal parsing without any name resolution,
IPv6 required-and-validated only when enabled, DNS-only route enforcement (/32 and /128 only — a
wider route is refused with a specific reason), own-package exclusion always present, exclusions
de-duplicated and order-stable, MTU bounded to 1280–9000.

One failure occurred during development and was a **test fixture** error: the dual-stack test used
`fd00:ad5h::1`, which contains a non-hex character, so the validator correctly rejected it. The
fixture was corrected to a valid literal (`fd00:ad51::1`); the invalid literal remains covered by its
own dedicated test. No production logic was changed to satisfy the test.

Still not wired: the service continues to build `VpnService.Builder` inline. No user-visible change
is claimed.

## 2026-12-09 — Round 03 implementation (R03-F36, `RestoreDecision`)

```
SUMMARY passed=489 failed=0 elapsedMs=2343
```

`core/service/RestoreDecision.kt` (11 tests) makes the boot-restore rule explicit and testable:
protection is restored only when it was enabled, not stopped by the user, and the recorded mode is
one this build recognises. Unknown state, a missing snapshot, an invalid or newer schema version, and
an unrecognised mode all leave protection **off** with a specific reason, and the user is notified
except when their own choice explains the outcome. Falling back to a different protection mode is
explicitly refused, since that would silently change what is blocked.

One compile error occurred during development (a test used the sealed `Outcome` without narrowing);
the test was corrected. No production logic changed to satisfy a test.

Not wired: `BootCompletedReceiver` still starts the service unconditionally. No user-visible change is
claimed.

## 2026-12-09 — Round 04 implementation (R04-F03, `UpstreamCircuitBreaker`)

```
SUMMARY passed=502 failed=0 elapsedMs=2303
```

`core/dns/UpstreamCircuitBreaker.kt` (13 tests) stops paying a full upstream timeout on every query
after an upstream has failed twice, using the standard closed → open → half-open model with a single
exclusive recovery probe. Two properties are enforced by tests rather than by convention: the breaker
has no API that can select a protocol or a fallback resolver (so a plaintext fallback cannot be wired
in through it), and a cancelled probe can be released so the breaker cannot stick half-open.

Three failures occurred during development. Two were test-expectation errors (a success on an unseen
upstream legitimately creates no tracking state; a bounded-map assertion ignored evidence retention).
One was a real defect in the new code, found by its own test: the map bound only evicted healthy
entries, so a caller inventing upstream ids could grow it without limit. The fix prefers evicting a
healthy entry and falls back to the oldest entry when every tracked upstream is failing — a hard cap
must win over evidence retention. Behaviour after the fix is covered by the bounded-map test.

Not wired: the resolver still attempts its configured upstreams on every query. No user-visible
change is claimed.

## 2026-12-09 — Round 05 implementation (R05-F03, `SnapshotHealing`)

```
SUMMARY passed=518 failed=0 elapsedMs=2203
```

`core/rules/SnapshotHealing.kt` (16 tests) decides whether a freshly fetched rule snapshot may
replace the active one. It refuses: unverified checksums, zero-rule snapshots, self-inconsistent
declared counts, parse-failure rates above 10%, and any drop of more than 50% against an already
healthy list. Fallback order is previous snapshot → bundled list → explicit "protection unavailable",
and a fallback that reduces coverage is flagged as such rather than reported as success.

One test failure during development exposed a real design inconsistency rather than a code bug: the
policy warned only above 2% parse failures, so a snapshot that silently dropped 200 rules was accepted
with no disclosure. Since every unparseable line is a rule the user believes is active, the policy was
changed to disclose **any** parse failure while keeping the 10% refusal threshold. The constant that
encoded the old behaviour was removed rather than left unused.

Not wired: the sync pipeline still applies whatever parsed. No user-visible change is claimed.

## 2026-12-09 — Round 07 implementation (R07-F01, `LatencyHistogram`)

```
SUMMARY passed=531 failed=0 elapsedMs=2307
```

`core/perf/LatencyHistogram.kt` (13 tests) gives the project its first measurement primitive: O(1),
allocation-free recording into 40 logarithmic buckets, p50/p90/p95/p99/max/mean with a sample gate,
separate warm-up exclusion, and a rotating window alongside lifetime totals. Reported percentiles are
**bucket upper bounds** — an over-estimate by construction — because a measurement that flatters the
app is worse than none, and the description string states that limitation instead of hiding it.

Two test failures during development were both **misconceptions in the tests**, worth recording
because they are the kind of error that produces fake performance claims:

1. The test expected the 99th percentile of 100 samples to cover the single largest outlier. By
   definition it covers the 99th smallest value; only `max` covers the outlier. The test was corrected.
2. The test expected `max` to stay at 0 after recording a 1 µs sample. It was corrected to 1.

No production logic was changed to satisfy a test.

Not wired: no call site records a duration yet. No performance claim is made anywhere in this
repository on the basis of this class — that requires a device run.

## 2026-12-09 — Round 08 implementation (R08-F04, `PowerBudgetPolicy`)

```
SUMMARY passed=546 failed=0 elapsedMs=2130
```

`core/power/PowerBudgetPolicy.kt` (15 tests) decides RUN / RUN_REDUCED / DEFER /
DEFER_UNTIL_CHARGING / SKIP for seven task classes from charging state, battery level, battery saver,
thermal status, metering, screen state (and Doze, where relevant). Three properties are asserted, not
assumed: DNS filtering always runs (including a hot, unplugged phone at 1%), every it schedules carries
a bounded deferral window that forces a run when expired, and every decision explains itself with the
condition that would change it.

Two test failures during development, both **test-side**:

1. A Doze state was combined with "must wait for charging" in a way that made the test assert the
   wrong precedence — Doze legitimately wins over the charging preference.
2. The test demanded a deferral window for *every* non-DNS task, including user-driven export and
   browser work. Those are not scheduled work, so the test was corrected to assert windows only for
   MAINTENANCE, LIST_SYNC, UPDATE_CHECK and ANALYSIS, and to pin the explicit values for the other
   two.

Not wired: workers still use coarse network constraints only, and nothing reads battery saver or
thermal state yet. No battery claim is made on the basis of this policy.

## 2026-12-09 — Round 09 implementation (R09-F02, `RetentionPlanner`)

```
SUMMARY passed=561 failed=0 elapsedMs=2470
```

`core/storage/RetentionPlanner.kt` (15 tests) plans deletions from per-class usage. The repository's
only retention control is age-based, so two decisions are now separate: a row is deleted because it
is **old** (the user's setting) or because storage must **shrink** (a cap). Shrinking has a fixed
priority order (artefacts and staging before query history), and protected classes — blocked /
security-relevant rows and open findings — are never deleted below their floor. When the cap cannot
be met without crossing a floor, `capSatisfied` is false and `shortfallBytes` reports the gap; the
planner never invents headroom by deleting the history that explains what protection did, and never
claims a cap it did not meet.

Two test failures during development:

1. `perClassCapsAreAppliedBeforeTheTotalCap` expected an 80,000-byte deletion against a 100,000-byte
   class of four 25,000-byte rows. Row granularity makes 80,000 impossible — three rows leave 25,000
   bytes, still over the 20,000-byte cap — and the **production code was also wrong**: it rounded the
   row count down, leaving the class above the cap it was told to satisfy. `rowsFor` now rounds up, and
   the test asserts the honest outcome (the whole class goes).
2. `aProtectedClassAboveItsFloorMayYieldAndSaysSo` set a 450,000-byte cap, which could be met by
   deleting non-protected classes alone; the test's premise was wrong, so it was rebuilt around a
   150,000-byte cap that genuinely forces the protected class to yield 50,000 bytes above its floor.

Not wired: `enforceLogRetentionPolicy()` still deletes by age only. No claim is made that the app
currently enforces a size cap.

## 2026-12-09 — Round 10 implementation (R10-F01, `SupportBundlePlanner`)

```
SUMMARY passed=577 failed=0 elapsedMs=2365
```

`core/diagnostics/SupportBundlePlanner.kt` (16 tests) plans a user-initiated support bundle instead
of assembling one ad hoc. Sensitivity is a property of the section and a caller may only raise it, so
a candidate that claims to be public while living in the query-log section is still treated as user
data. User data is opt-in and is never emitted with `Redaction.NONE` — domains become salted
fingerprints, other user data becomes aggregates — and no policy setting produces a raw domain.
Evidence receipts need a second, separate opt-in because a receipt can re-identify a device even when
the domain is hashed. Items that do not fit the budget are listed as excluded with their byte need;
none is truncated, and a plan that lost an item or lacks a required section reports itself incomplete
rather than claiming the bundle is whole.

No test failed in this round. One design decision was made while writing the tests rather than after
them: `Candidate.sensitivity` is the stricter of the declared value and the section default, so a
mistake at a call site cannot downgrade protection — that property is asserted directly
(`aCallerCannotDowngradeASectionsSensitivity`).

Not wired: no bundle screen, export path or preview exists yet, and the raw-domain log line at
`AdShieldVpnService.kt:479` is still present. R10 does not claim the app currently produces a safe
support bundle.

## 2026-12-09 — Round 11 implementation (R11-F01, `RuleHygiene`)

```
SUMMARY passed=599 failed=0 elapsedMs=2309
```

`core/rules/RuleHygiene.kt` (22 tests) audits a rule set and separates what is *provably* removable
from what merely looks unused. Safe removal is limited to two cases: an exact duplicate below the
copy with more recorded hits, and a block rule wholly covered by an allow rule — the latter is
provable because `FilterRuleEngine.evaluate` puts custom allow above custom block regardless of
declared priority, which an existing regression test already pins. Everything else is reported as
review-only: single-label wildcards (an entire TLD), wildcards that collide with the built-in safety
allowlist, and rules with no recorded matches. A rule whose hit data is unknown is not reported at
all, and "never fired" always carries the sentence that it is not proof of uselessness.

No test failed in this round. Two decisions were taken while writing the tests rather than afterwards:
duplicates are reported once and not also as never-fired, and wildcard-under-wildcard coverage is
never claimed as shadowing because the audit cannot prove it.

Not wired: no screen calls the audit, `analyzeCustomRuleConflicts()` still returns the older
`RuleConflictReport`, and no per-rule hit counter exists yet (R11-F02).

## 2026-12-09 — Round 12 implementation (R12-F01, `HandoverPolicy`)

```
SUMMARY passed=619 failed=0 elapsedMs=2229
```

`core/net/HandoverPolicy.kt` (20 tests) decides what happens to DNS work at a network transition.
Answered queries are never discarded; unanswered ones are retried on a validated network within a
per-handover budget, failed with a stated reason otherwise, and never retried through a captive
portal (which would cache the portal's own substitution). The plan also decides cache invalidation:
a transport or resolver-identity change flushes, a metered-only change does not, and leaving a portal
always does. Status reports `CAPTIVE_PORTAL` / `UNVALIDATED` / `WAITING_FOR_NETWORK` / `CONNECTED`, so
"connected" is never shown for an interface that cannot carry a query.

Two failures during development, and they were different in kind:

1. **Production logic was wrong for a first connection.** With no previous network, the "not a
   transition" branch treated in-flight work as unchanged and kept it — but nothing had been
   dispatched yet, so it would have waited forever. The branch now requires a previous state
   (`previous != null && !transitioned`).
2. **The test was wrong about queued work on a metered-only change.** It expected a queued query to be
   re-dispatched (`RETRY_ON_NEW_NETWORK`) when only the price of the network changed. Leaving it in
   the queue (`KEEP`) is the correct outcome — it is dispatched by the normal loop, not re-sent by the
   handover path. The test was corrected.

Not wired: `AdShieldVpnService` still applies `setUnderlyingNetworks` without consulting this policy,
does not read `NET_CAPABILITY_VALIDATED` or `NET_CAPABILITY_CAPTIVE_PORTAL`, and still leaves a stale
underlying network on `onLost` when no replacement exists (recorded as R12-F05). No claim is made that
the app currently behaves as this policy describes.

## 2026-12-09 — Round 13 implementation (R13-F01, `SettingsResolver`)

```
SUMMARY passed=639 failed=0 elapsedMs=2345
```

`core/settings/SettingsResolver.kt` (20 tests) turns whatever is stored into one effective
configuration and reports what it had to change. The repository currently resolves enums with
`runCatching { … }.getOrDefault(…)` and clamps numbers silently, so a value the user never chose is
indistinguishable from a choice. The resolver emits an `Adjustment` for every unreadable value, every
clamped number and every future settings version, and a `Conflict` for combinations that contradict
each other (an interval stored while auto-update is off, detailed logging with a long window,
boot-start with no active preference). It is a describer, not a writer: nothing is rewritten, so an
inert value survives until its parent setting is re-enabled.

Two failures during development, both **test-side**, one of which exposed a design question:

1. A test expected exactly one conflict but the defaults (`autoStartOnBoot=true`,
   `vpnShouldRemainActive=false`) also produced the boot-start warning. Warning about a documented
   default on a fresh install is noise, so the rule now requires `autoStartOnBoot` to be explicitly
   `true` — and the test suite pins that choice.
2. The ordering test asserted two conflicts and got three for the same reason; corrected alongside it.

Not wired: `settingsFlow` still uses the old per-field fallbacks, and nothing renders adjustments or
conflicts yet. No claim is made that the app currently discloses a repaired setting.

## 2026-12-09 — Round 14 implementation (R14-F01, `NotificationPolicy`)

```
SUMMARY passed=660 failed=0 elapsedMs=2361
```

`core/notify/NotificationPolicy.kt` (21 tests) decides whether an event reaches the user. The app
currently creates three channels at three call sites and posts unconditionally; this policy adds the
missing rules: a muted channel is final and is never substituted with another channel, an explicit
dismissal is respected for its own window, identical events are de-duplicated for 30 minutes, each
channel has an hourly budget, and a quiet window defers instead of dropping. Only two events are
critical (protection degraded, VPN permission revoked); those bypass the quiet window and the rate
limit, but not the user's mute and not de-duplication. The channel is a function of the event, so a
call site cannot route an alert into a quiet channel, and the fingerprint is the event name — there is
no string parameter that could carry a domain.

Three failures during development, all resolved by deciding what the semantics should be:

1. A dismissal test hit the de-duplication branch first. Dismissal is now checked before
   de-duplication, because the user's explicit action is the more specific explanation when both
   apply.
2. A critical-dismissal test expected `SHOW` and got `SUPPRESS_DUPLICATE`: an identical critical
   notice 60 seconds old *is* de-duplicated, deliberately. The test now disables the dedup window so
   it exercises the dismissal rule it was written for.
3. The critical-set test asserted three events; the enum defines two, and that is the correct answer —
   a handover retry exhaustion is a warning, not a critical alert.

Not wired: the three existing call sites, `POST_NOTIFICATIONS` handling and channel creation are
unchanged. No claim is made that the app currently honours quiet hours or de-duplication.

## 2026-12-09 — Round 15 implementation (R15-F01, `AppScopePlan`)

```
SUMMARY passed=681 failed=0 elapsedMs=2337
```

`core/scope/AppScopePlan.kt` (21 tests) decides which apps the tunnel covers. Today only an exclusion
list exists, it is never checked against the device, and nothing counts coverage. The planner produces
exactly one directive set — disallowed apps for exclude mode, allowed apps for include mode — pins the
app's own package into whichever set is produced, drops uninstalled, protected-system, invalid and
over-limit entries with a reason, and refuses an allow-list that would protect nothing instead of
installing a tunnel that carries no traffic. Coverage (`filteredCount`, `coversNothing`) makes an
exclusion hole visible rather than implied.

One test failure during development, **test-side**: the test that expected "excludes everything →
protects nothing" also excluded `com.android.systemui`, which the planner deliberately refuses to
exclude; the protected system package therefore remained filtered and the assertion was wrong. The
case was split into two tests: one asserting the system package survives, one reaching zero coverage
with the protected set emptied.

Not wired: `AdShieldVpnService` still maps the raw preference set to `addDisallowedApplication`, the
allow-list path does not exist, and no screen shows coverage. No claim is made that the app currently
supports per-app include mode.

## 2026-12-09 — Round 16 implementation (R16-F01, `CosmeticSelectorPolicy`)

```
SUMMARY passed=704 failed=0 elapsedMs=2197
```

`core/browser/CosmeticSelectorPolicy.kt` (23 tests) validates the CSS the in-app browser injects. The
existing `isSafeCosmeticSelector` is a character blocklist: it correctly prevents breaking out of the
CSS literal, and it accepts `*`, `body` and `div`, any of which hides every element on every page.
The policy keeps the character rules and adds a specificity requirement (at least one class, id or
attribute), rejects page-wide pseudo-classes (`:has(…)`, `:root`) outright, enforces a count and a
byte budget with deterministic truncation, preserves case because CSS class names are case-sensitive,
and returns a named reason for every rejection instead of silently dropping the selector.

One failure during development, **test-side**: the control-character test used `\n`, which the
normaliser legitimately collapses to a space — pasted selectors commonly contain line breaks. The test
now uses a NUL byte for the injection case and asserts separately that a newline is normalised.

Not wired: `BrowserContentBlocker.buildCosmeticFilterScript` still calls `isSafeCosmeticSelector`
inline, and `addCustomCosmeticSelector` still returns silently on rejection.

## 2026-12-09 — Round 17 implementation (R17-F01, `SetupPlan`)

```
SUMMARY passed=722 failed=0 elapsedMs=2501
```

`core/setup/SetupPlan.kt` (18 tests) models first-run readiness as a plan with real gates. The app has
no first-run flow at all — VPN consent is requested on a start tap, `POST_NOTIFICATIONS` is never
requested, battery exemption belongs to no screen — so "ready" was an assumption. The plan makes three
steps required (VPN consent, starting protection, verifying resolution) and everything else optional
and non-blocking; a step whose prerequisite is missing is `BLOCKED` with that prerequisite named, not
"pending"; the notification step is `NOT_APPLICABLE` below API 33; always-on is `NOT_APPLICABLE` where
the platform does not support it; and completion is derived on every read, so revoking consent reopens
setup instead of leaving a stored "done".

No test failed in this round. One test was rewritten before running because its assertion was
meaningless (it compared a substring of a message to a constant); it now asserts the actual statement.

Not wired: no setup screen exists, and nothing in the app computes readiness. No claim is made that
first-run behaves as this plan describes.

## 2026-12-09 — Round 18 implementation (R18-F01, `UpdateTrustPolicy`)

```
SUMMARY passed=744 failed=0 elapsedMs=2336
```

`core/update/UpdateTrustPolicy.kt` (22 tests) gates the install prompt. The updater's only existing
check is a SHA-256 digest supplied by the same release metadata that names the download;
`GitHubUpdate` refuses a non-positive version code and throws on a bad digest, and nothing else looks
at the offer. The gate adds, in a fixed order: package identity, digest shape, signer continuity
(from the APK — never from metadata, and unknown is reported as `SKIPPED`, never `PASS`), size bounds,
strict version direction with a separate floor, and a failure cooldown. Every check is recorded with
its outcome, and only the first failure is reported, so the refusal has exactly one reason.

No test failed in this round. The one design decision worth naming: an uninspected APK produces a
warning (`hasSkippedCheck`) rather than a clean pass, because claiming the signer was verified when it
was not would be exactly the kind of false statement this program refuses to ship.

Not wired: `GitHubUpdate` still decides for itself, no APK signer inspection exists, and the cooldown
is not connected to the failure path. No claim is made that the app currently refuses a downgrade or a
mismatched signer.

## 2026-12-09 — Round 19 implementation (R19-F01, `PrivacyInventory`)

```
SUMMARY passed=763 failed=0 elapsedMs=2224
```

`core/privacy/PrivacyInventory.kt` (19 tests) is the catalogue of every store the app keeps. There is
no privacy screen and no data map today: retention lives in one setting, backups carry configuration,
and the support bundle is planned separately — so nothing states what is kept, for how long, or where
it goes. The catalogue declares each store's kind (user data, derived, configuration, technical), its
retention type (setting-driven, until deleted, fixed, or session), whether it travels in a backup or a
bundle, and how the user removes it. Two rules give it teeth: every store declares a deletion path, and
backup/bundle membership is declared once so an export cannot disagree with the inventory.

Two test failures, both **test-side**:

1. The user-data count was asserted as 2; the catalogue has three (two query logs plus evidence
   receipts). Corrected.
2. The "raw query rows must never be bundle-eligible" assertion was written inverted, so it failed on
   the correct catalogue. Rewritten to check the two log stores specifically.

Not wired: no privacy screen renders the catalogue. No claim is made that users can currently see this
information in the app.

## 2026-12-09 — Round 20 implementation (R20-F01, `WorkerSchedulePolicy`)

```
SUMMARY passed=786 failed=0 elapsedMs=2369
```

`core/work/WorkerSchedulePolicy.kt` (23 tests). The three periodic jobs are enqueued by three separate
builders: each clamps `6..168` hours by hand, each picks its own constraints, two use
`ExistingPeriodicWorkPolicy.UPDATE` (which replaces the request on every settings change and therefore
restarts the period), none applies jitter, and none bounds retries. The policy answers interval,
deterministic bounded jitter, constraint set, keep-versus-replace, a run-now verdict with a sentence,
a doubling backoff ladder capped at four hours, give-up at the job's attempt limit, and a daily
wake-up count.

One compile error (not a test failure) during development: `Current.fingerprint` did not exist — the
field is `constraintsFingerprint`. Fixed in the production file; no test was weakened.

Not wired: `FilterUpdateWorker` and `SmartOptimizationWorker` still clamp and enqueue by hand, and
`GitHubUpdate` still schedules its own 24-hour request. No behaviour of the app changed.

## 2026-12-09 — Round 21 implementation (R21-F01, `DayWindowResolver`)

```
SUMMARY passed=805 failed=0 elapsedMs=2444
```

`core/time/DayWindowResolver.kt` (19 tests). `LocalDate` appears twice in the whole main source, both in
the supply-chain export at UTC; the statistics path has no shared day rule, so chart boundaries,
retention and export each compute dates for themselves and nothing accounts for a day that is not 24
hours long. The resolver fixes one rule: a day is a local date in a caller-supplied zone, a window is
half-open, its length is measured (23 or 25 around a European transition, with a warning naming the
date), retention counts whole days inclusively, and ranges are capped.

Real zone data is used in the tests (`Europe/Berlin` for both 2026 transitions, `Asia/Kolkata` for a
half-hour offset), so the transition arithmetic is exercised against the platform's tzdb rather than a
hand-made offset. No failures.

Not wired: the charts, the retention job and the export still compute their own dates. The module has no
call site.

## 2026-12-09 — Round 22 implementation (R22-F01, `RuleQuery`)

```
SUMMARY passed=825 failed=0 elapsedMs=2463
```

`core/search/RuleQuery.kt` (20 tests). `RulesScreen` filters rules with an inline
`contains(..., ignoreCase = true)` over the pattern and comment, plus a separate type control; there is
no way to ask for an app, a source or a time window, and an unknown facet cannot be rejected because
nothing is parsed. The grammar is whitespace-separated ANDed clauses (`type:`, `app:`, `domain:`,
`source:`, `since:`), quoted values, per-clause negation, no regex and no globbing, with bounds on
input, clause count and value length.

One test failure, **test-side**: the `since:` fixture rows used the default `createdAtMs = 0`, so
`since:7d` legitimately did not match them. The fixtures were given real timestamps and one extra
assertion was added for a row with no timestamp; the production rule (a row older than the cutoff does
not match) was already correct.

Not wired: the screen still filters inline. No claim is made that typed queries work in the app.

## 2026-12-09 — Round 23 implementation (R23-F01, `ReleaseNotesText`)

```
SUMMARY passed=849 failed=0 elapsedMs=2428
```

`core/release/ReleaseNotesText.kt` (24 tests). Release notes arrive from a remote repository and
nothing displays them, so any panel added later would be the first code to touch that text. The
sanitiser decodes entities **before** stripping tags (the other order resurrects `&lt;script&gt;` as a
tag), removes `script`/`style`/comment content with the element, keeps link text and drops targets,
drops images, preserves paragraphs and lists, caps length and lines with a visible truncation mark, and
falls back to a stated sentence when nothing survives.

Two corrections, both caught by the run:

1. **Production:** the first implementation removed blank lines, contradicting this round's own
   "blank runs collapse to one" rule. Paragraph gaps are now preserved.
2. **Test-side:** a summary assertion omitted the release title it had passed in.

A hostile-sample test asserts that no tag-shaped sequence, event handler or `alert(1)` survives any of
six inputs, including entity-encoded markup and `<<script>>`.

Not wired: no screen shows release notes. No claim is made that the update panel renders anything.
