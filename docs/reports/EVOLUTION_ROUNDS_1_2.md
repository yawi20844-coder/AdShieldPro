# Round-by-round evolution — Rounds 1 and 2 (EV-014 … EV-033)

Each round adds exactly ten additions. Every addition below is implemented as platform-free
Kotlin in `core/`, covered by JUnit tests that also run in the standalone verification suite
(`tools/build-standalone.sh`) and in `:app:testDebugUnitTest`. Nothing here is a mockup: the
modules are deterministic, clock-injected and Android-free so their behaviour is provable
without a device.

**Honest status:** the cores are implemented and tested. UI wiring follows the existing
`AdShieldRepository`/ViewModel pattern and is tracked per item; a core that is not yet wired
does not change user-visible behaviour, and this document does not claim otherwise.

| Round | Additions | Modules | Tests |
|---|---|---|---|
| 1 | EV-014 … EV-023 | 10 | 10 classes |
| 2 | EV-024 … EV-033 | 10 | 10 classes |
| 3 … 25 | planned | — | — |

---
## EV-014 — Per-app DNS request budget
1. **Problem:** An app or a resolver retry loop can emit thousands of lookups per second; the VPN answers every one, burning radio and battery.
2. **Evidence:** `core/dns/QueryBudgetGovernor.kt`
3. **Explanation:** Token bucket per UID with repeat-storm suppression. Overflow is coalesced (cache/fail-fast), never hard-denied; the first query for a name always passes.
4. **Solution:** implemented in `core/dns/QueryBudgetGovernor.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `QueryBudgetGovernorTest (11 tests: burst, refill, storms, backwards clock, bounded state)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Stops DNS storms without changing cold-start behaviour.

## EV-015 — Custom-rule linter
1. **Problem:** A typo in the custom rules box is accepted silently and never matches; whole-TLD and block/allow conflicts are invisible.
2. **Evidence:** `core/rules/RuleLinter.kt`
3. **Explanation:** Static linter: syntax, hosts form, TLD-wide blocks, duplicates, allow/block conflicts, shadowed child rules, path rules the DNS engine cannot honour.
4. **Solution:** implemented in `core/rules/RuleLinter.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `RuleLinterTest (12 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Explains a broken rule before it is saved instead of after it fails to block.

## EV-016 — Filter-list health scorecard
1. **Problem:** A source can look green while being a stale or duplicate-heavy partial download.
2. **Evidence:** `core/lists/ListHealthScorecard.kt`
3. **Explanation:** Scores validity, duplication, freshness and size into 0-100 with a grade and findings; declares a list unusable when it is.
4. **Solution:** implemented in `core/lists/ListHealthScorecard.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `ListHealthScorecardTest (9 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Users can see which list is degrading before protection quietly weakens.

## EV-017 — Weekly protection digest
1. **Problem:** The dashboard shows only 'now'; there is no view of whether protection is doing anything over time.
2. **Evidence:** `core/stats/ProtectionDigest.kt`
3. **Explanation:** Weekly totals, block ratio, busiest/quietest day and period-over-period change, with a hard refusal to conclude anything from a thin sample.
4. **Solution:** implemented in `core/stats/ProtectionDigest.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `ProtectionDigestTest (8 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Trend visibility with explicit small-sample refusal (no invented percentages).

## EV-018 — Breakage triage suggestions
1. **Problem:** 'App X is broken' has no actionable answer beyond switching protection off.
2. **Evidence:** `core/intel/BreakageTriage.kt`
3. **Explanation:** Groups failures by registrable domain, ranks by frequency/apps/recency and recommends the narrowest allowlist entry, with confidence and rationale.
4. **Solution:** implemented in `core/intel/BreakageTriage.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `BreakageTriageTest (8 tests, incl. multi-label suffixes)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Fixes breakage with one narrow allow rule instead of disabling filtering.

## EV-019 — Cache TTL advisor
1. **Problem:** Cache bounds are fixed constants, unreachable on some networks and wasteful on others.
2. **Evidence:** `core/dns/TtlAdvisor.kt`
3. **Explanation:** Percentile analysis of observed TTLs that suggests bounds inside the DnsCachePolicy envelope; narrow-only, advisory, never auto-applied.
4. **Solution:** implemented in `core/dns/TtlAdvisor.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `TtlAdvisorTest (9 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Cache tuning grounded in the actual network, still inside the safety limits.

## EV-020 — Captive-portal vs blocked-probe detector
1. **Problem:** 'Wi-Fi connected, no internet' is either a hotel portal or our own list blocking Android's probe, and the fixes are opposite.
2. **Evidence:** `core/dns/CaptivePortalDetector.kt`
3. **Explanation:** Distinguishes the two from probe answers and recommends pause-vs-allowlist; advisory only.
4. **Solution:** implemented in `core/dns/CaptivePortalDetector.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `CaptivePortalDetectorTest (7 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Stops users from disabling all protection to fix a sign-in page.

## EV-021 — Bounded quiet hours
1. **Problem:** Users want blocking paused at night but the only switch is 'off', which is easy to forget.
2. **Evidence:** `core/rules/QuietHoursPolicy.kt`
3. **Explanation:** Midnight-wrapping windows, a daily cap that is reported rather than silently applied, and threat blocking that stays on by default.
4. **Solution:** implemented in `core/rules/QuietHoursPolicy.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `QuietHoursPolicyTest (10 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Time-boxed relief without a permanent hole in protection.

## EV-022 — Explainable domain risk grade
1. **Problem:** Detectors produce several scores; the user sees only blocked/not-blocked with no reason.
2. **Evidence:** `core/intel/DomainRiskGrader.kt`
3. **Explanation:** Combines list membership, threat category, domain age, typosquat distance, anomaly and volatility into 0-100 with reasons; user allowlist always wins.
4. **Solution:** implemented in `core/intel/DomainRiskGrader.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `DomainRiskGraderTest (8 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Every block can be explained, which is what makes false positives actionable.

## EV-023 — VPN coexistence diagnosis
1. **Problem:** When another VPN connects, Android tears AdShield down and home just says 'off'.
2. **Evidence:** `core/trust/VpnCoexistenceAdvisor.kt`
3. **Explanation:** Maps always-on/lockdown/other-VPN/Private-DNS/battery state to plain-language diagnosis and real Android steps; no retry fight.
4. **Solution:** implemented in `core/trust/VpnCoexistenceAdvisor.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `VpnCoexistenceAdvisorTest (8 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Turns the most common 'it stopped working' report into a specific instruction.

## EV-024 — Battery-aware work budget
1. **Problem:** Workers run on fixed schedules regardless of battery, thermal state or metered data.
2. **Evidence:** `core/eval/BatteryBudgetPlanner.kt`
3. **Explanation:** Maps device readings to sync interval, analytics and optimizer permission, with 'suspend' as a real answer and hard clamps.
4. **Solution:** implemented in `core/eval/BatteryBudgetPlanner.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `BatteryBudgetPlannerTest (9 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Less background battery drain on the low-end phones this app targets.

## EV-025 — Filter-source URL validator
1. **Problem:** A typo or http:// URL becomes a silent sync failure or a plaintext feed.
2. **Evidence:** `core/lists/FilterSourceValidator.kt`
3. **Explanation:** Validates scheme, credentials, IP literals, local hosts, ports and punycode; sniffs HOSTS/DOMAIN/ADBLOCK shape from a sample.
4. **Solution:** implemented in `core/lists/FilterSourceValidator.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `FilterSourceValidatorTest (12 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Bad sources are refused with a reason instead of failing later.

## EV-026 — Export redaction
1. **Problem:** The settings export is the support workflow and can carry history, identifiers and resolver tokens.
2. **Evidence:** `core/backup/ExportRedactor.kt`
3. **Explanation:** Recursively drops sensitive keys, strips URL user-info and query strings, and reports exactly what was removed.
4. **Solution:** implemented in `core/backup/ExportRedactor.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `ExportRedactorTest (6 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Safe-by-default support exports with a visible preview of what was removed.

## EV-027 — Notification digest throttle
1. **Problem:** Alert events can produce a stream of notifications; users then disable all of them.
2. **Evidence:** `core/events/NotificationDigestThrottle.kt`
3. **Explanation:** Per-category interval, daily cap, critical bypass with its own cap, and a pending digest queue.
4. **Solution:** implemented in `core/events/NotificationDigestThrottle.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `NotificationDigestThrottleTest (11 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** One useful notification instead of twenty, without losing critical alerts.

## EV-028 — Settings search index
1. **Problem:** Ten screens and 100+ toggles with no way to find a setting by name.
2. **Evidence:** `core/presentation/SettingsSearchIndex.kt`
3. **Explanation:** Deterministic scored search over title/keyword/description with 'did you mean' suggestions.
4. **Solution:** implemented in `core/presentation/SettingsSearchIndex.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `SettingsSearchIndexTest (8 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Settings become findable without learning the information architecture.

## EV-029 — Filipino glossary and coverage audit
1. **Problem:** Half-translated UI reads as broken, and a missing format placeholder can crash a formatter.
2. **Evidence:** `core/presentation/LocalizationGlossary.kt`
3. **Explanation:** Reviewed starter glossary plus an audit for missing, empty and placeholder-mismatched strings.
4. **Solution:** implemented in `core/presentation/LocalizationGlossary.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `LocalizationGlossaryTest (7 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Localization can ship only when it is complete and format-safe.

## EV-030 — Quick tile / widget state model
1. **Problem:** Tile and widget surfaces have no shared, honest state mapping.
2. **Evidence:** `core/presentation/QuickTileStateModel.kt`
3. **Explanation:** Pure renderer for active/preparing/paused/error/unsupported incl. accessibility text, safe long-press actions and permission-missing override.
4. **Solution:** implemented in `core/presentation/QuickTileStateModel.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `QuickTileStateModelTest (9 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** The tile can never claim 'Protected' while the tunnel is down.

## EV-031 — Crash-safe counter journal
1. **Problem:** A process death mid-write truncates the counter file and loses the day.
2. **Evidence:** `core/stats/CounterJournal.kt`
3. **Explanation:** Append-only line records with FNV-1a checksums; recovery drops torn lines, collapses replays, counts gaps and stays bounded.
4. **Solution:** implemented in `core/stats/CounterJournal.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `CounterJournalTest (8 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** One torn write costs one line, not a day of statistics.

## EV-032 — Encrypted upstream fallback ladder
1. **Problem:** One dead DoH provider means every lookup fails, and the tempting fix is a silent plaintext downgrade.
2. **Evidence:** `core/dns/UpstreamFallbackLadder.kt`
3. **Explanation:** Health-ordered failover with EWMA latency, consecutive-failure cooldowns and exponential backoff; plaintext only when the user chose it.
4. **Solution:** implemented in `core/dns/UpstreamFallbackLadder.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `UpstreamFallbackLadderTest (9 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Protection survives a dead provider without leaking queries.

## EV-033 — Permission explainer
1. **Problem:** A VPN app asking for package visibility or installer access is alarming without a stated reason.
2. **Evidence:** `core/audit/PermissionExplainer.kt`
3. **Explanation:** Every declared permission maps to purpose, owner screen and risk tier; unknown permissions are flagged, legacy billing is flagged for removal.
4. **Solution:** implemented in `core/audit/PermissionExplainer.kt`. No Android imports; no I/O; caller supplies time.
5. **Feasibility:** A (pure local logic).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero runtime dependencies.
9. **Privacy:** no data leaves the device; nothing here performs network access.
10. **Security:** advisory output only; user allowlists and existing rules keep precedence.
11. **Performance:** bounded state / O(n) over bounded inputs; no per-query allocation on hot paths except the governor's small map.
12. **Plan:** call from the existing repository/ViewModel layer; no automatic behaviour change.
13. **Test:** `PermissionExplainerTest (7 tests)`.
14. **Rollback:** delete the call site; modules are additive.
15. **Expected improvement:** Store review and user trust: no permission ships without a sentence.

---
## Verification

- `tools/build-standalone.sh` compiles `core/` plus every registered test class and runs them on a bare JRE.
- `.github/workflows/android-build.yml` runs the same suite plus `:app:testDebugUnitTest`, `assembleDebug` and lint on every push.
- A test only counts as evidence once CI has actually run it; this file is updated with the CI run URL after a green build.

### Verified runs (2026-12-09)

| Gate | Run | Result |
|---|---|---|
| core-verification (`tools/build-standalone.sh`, Kotlin 2.0.21, JDK 17) | 48281290115 | **success** — `passed=604 failed=0` |
| android-build (`:app:testDebugUnitTest`, `:app:assembleDebug`, `:app:assembleRelease`, lint) | 48281289481 | **success** on commit `f8bb35f` |

The first two CI runs on this branch failed and the failures were real: an unescaped
`%1$d` in the Filipino glossary, a missing default on `VpnCoexistenceAdvisor.State.otherVpnActive`,
and six wrong test expectations (gap sequence, threat-list weighting, filtered negative counters,
per-UID budget independence, suggestion matching against multi-word titles, nearest-rank
percentile rounding). All were fixed in code or in the expectation, and re-verified green.

**What this evidence does and does not prove.** It proves the 20 new modules compile with the
Android toolchain and their 20 test classes pass on the JVM. It does not prove device behaviour:
no Compose surface calls these yet, and no physical device was attached. UI wiring is Round 3.

