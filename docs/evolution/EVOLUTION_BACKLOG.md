# Infinity evolution backlog (Part 28)

Each proposal carries the 15 required fields. Ordered by value ÷ risk. Nothing here authorises
silent production changes; every item needs approval and its own gates.

---
## EV-001 — Wire DNS response validation into the resolver  **[IMPLEMENTED 2026-12-06]**
1. **Problem:** upstream answers are only ID-checked (baseline B1/B2).
2. **Evidence:** `core/dns/DnsResponseValidator.kt` + 5 tests; `docs/audit/DNS_PRESERVATION_PLAN.md`.
3. **Explanation:** an on-path attacker with a matching ID can inject answers; question-echo and
   ancestry checks make trivial injection fail closed (SERVFAIL).
4. **Solution:** call validator in `UpstreamDnsResolver.resolve` before cache insert/return.
5. **Feasibility:** A (pure local).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero.
9. **Privacy:** no new data leaves the device.
10. **Security:** strictly increases; adds small CPU cost (~µs per answer).
11. **Performance:** measured in benchmark test; budget < 1% of resolver time.
12. **Plan:** preference `validateUpstreamAnswers` default on; cache only validated answers.
13. **Test:** `dnsValidator_*`, plus resolver integration test with a fake upstream.
14. **Rollback:** flip preference.
15. **Expected improvement:** eliminates a class of forged-answer acceptance; measurable as
    "rejected answers" counter > 0 in the adversarial lab.

---
## EV-002 — Provider health and latency intelligence
- Problem: users cannot tell when their chosen DoH/DoT provider is degraded.
- Evidence: `UpstreamResult.latencyMs`, `ProviderFact` already modelled.
- Solution: EWMA latency + consecutive-failure counter per protocol/endpoint, surfaced in Settings
  next to the existing resolver picker; no automatic provider switching (would change behaviour).
- Feasibility A · Permissions none · Cost zero · Privacy local only.
- Test: unit test of EWMA/failure state machine.
- Rollback: additive UI only.
- Expected improvement: faster self-diagnosis of "internet slow" reports caused by a dead provider.

---
## EV-003 — On-device detection corpus and calibration
- Problem: detection accuracy is only measured on 24 samples; calibration table is a prior.
- Solution: opt-in private labelled corpus (user-reported good/bad) stored locally; weekly
  `DetectionMetrics` report; fit `CalibrationTable` when ≥100 scored samples exist.
- Feasibility A · Privacy: stays on device, export only by user action.
- Test: metrics unit tests + report generation test.
- Rollback: delete corpus preference.
- Expected improvement: replaces prior calibration with measured calibration.

---
## EV-004 — Room batching for DNS statistics
- Problem: one mutex-guarded DB write per query.
- Solution: bounded queue + periodic flush (250 ms) behind a preference.
- Test: throughput benchmark on JVM (pure batching logic) + device profiling.
- Rollback: preference off.
- Expected improvement: measurable write reduction; no change to counters exposed to UI.

---
## EV-005 — APK inspector with signature verification
- Problem: users install APKs they download; no inspection exists.
- Solution: SAF picker → AXML + risk assessor; for installed packages use
  `PackageManager.getPackageInfo(..., GET_SIGNING_CERTIFICATES)` to report signer digest and
  scheme version.
- Feasibility B · Permissions: none beyond SAF.
- Test: core parser tests + instrumented test with a known-signed APK.
- Rollback: feature flag.
- Expected improvement: actionable pre-install signal; never called "malware detection".

---
## 2026-12-07 intake — EV-006 … EV-013

Eight proposals, grouped by tier (value ÷ risk ordered within each tier). **All eight cores are now
implemented and tested (371-test suite) as of 2026-12-07** — see each item's status line for what
remains (UI wiring, pipelines, and the EV-012 server design review). Tier 1 = shippable
soon with strict safety rails; Tier 2 = new capability, moderate work; Tier 3 = large,
needs its own approved design before any code.

### Tier 1 — coverage growth with zero steady-state breakage

## EV-006 — Adaptive vendor rules with probation and auto-revert

**Status: WIRED 2026-12-07** — `core/rules/AdaptiveRuleEngine.kt` + 9 tests (consent gate, probation, auto-revert on user report and on anchored failures, allowlist precedence, feature-flag rollback, duplicate-proposal refusal). **Live**: `AdaptiveRulesCoordinator` home, VPN-service DNS verdict (after the curated engine; an explicit user allowlist always wins), Settings "Adaptive Privacy" panel (master switch + per-rule consent + breakage report), proposals from the behavioural pipeline. Master switch defaults **OFF** — nothing learned blocks until the user opts in.
1. **Problem:** heuristic detections (CNAME cloaking, beacon shapes) only ever count as measure-only evidence; brand-new ad domains stay unblocked until a curated list catches up.
2. **Evidence:** `core/intel/AetherPlaybook.kt` (BREAKAGE_RISK / MEASURE_ONLY classes, "recommendations only — never silently writes rules"), `core/intel/CnameAnalyzer.kt`, `core/intel/DnsAnomalyDetector.kt`, `core/agents/AgentRuntime.kt` (DeterministicActionGate).
3. **Explanation:** grouping heuristic signals per vendor yields actionable rules. The breakage risk is contained not by never blocking but by **probation**: every accepted rule auto-reverts when breakage signals appear (resolution failures anchored to the affected site/app, or an explicit user report), and the revert is recorded as a labelled sample for EV-003.
4. **Solution:** `core/rules/AdaptiveRuleEngine.kt`: vendor-level proposal from aggregated evidence → user consent → rule enters PROBATION with TTL → monitor window → auto-revert on trigger, promote on clean window. User allowlist precedence is unchanged (allowlist beats adaptive rules).
5. **Feasibility:** B.
6. **Permissions:** none (DNS metadata already available).
7. **Dependencies:** none required; EV-003 improves revert labelling.
8. **Cost:** one engine module + one consent sheet.
9. **Privacy:** all aggregation local; learned rules exported only by user action.
10. **Security:** strictly increases; auto-revert bounds the downside to one probation window.
11. **Performance:** per-query rule check is a set lookup (<1 µs); probation monitor is one bounded counter per active rule.
12. **Plan:** preference `adaptiveRulesEnabled` default **OFF**; per-vendor consent before the first rule; a visible "learned rules" list with full revert history.
13. **Test:** proposal math; probation state machine (revert on trigger, promote on clean window); allowlist precedence; action gate refuses an adaptive rule without the consent flag.
14. **Rollback:** preference off deactivates all adaptive rules; curated rules unaffected.
15. **Expected improvement:** blocks ad domains that are in **no** list at all, at zero steady-state breakage risk.

## EV-007 — Signed blocklist delta updates

**Status: CORE IMPLEMENTED 2026-12-07** — `core/lists/ListDelta.kt` (signed delta format, detached ECDSA P-256 verification, atomic applier with revert + expiry) + 6 tests. Delta authoring pipeline and bundled public key pending.
1. **Problem:** the curated feed is bundled at build time; new ad/domains age in only with an app release.
2. **Evidence:** `EvidenceSource.BUNDLED_CURATED_FEED` is static; release cadence is manual (v2.2.6).
3. **Explanation:** the release channel the app already trusts and verifies (tag→versionCode mapping, SHA-256 asset digest, `update/GitHubUpdate.kt`) can carry list deltas signed the same way.
4. **Solution:** delta files (added/removed entries + as-of date) published on a `lists-v*` release series; verify an ed25519 signature over the delta with a bundled public key; atomic apply with rollback on parse failure; deltas expire (a dead channel degrades safely back to the bundled snapshot).
5. **Feasibility:** A/B.
6. **Permissions:** none new (reuses the update download path).
7. **Dependencies:** GitHubUpdate transport reuse.
8. **Cost:** a delta-authoring script (diff of upstream list snapshots).
9. **Privacy:** plain download; no queries reported anywhere.
10. **Security:** signature mandatory; a hostile delta's worst case is overblocking, bounded by allowlist + revert + expiry.
11. **Performance:** apply is O(delta size); zero per-query cost.
12. **Plan:** preference `autoUpdateLists` default **OFF** with an explicit prompt.
13. **Test:** bad-signature rejection; apply/rollback; expiry fallback to bundled.
14. **Rollback:** clear applied deltas → bundled snapshot.
15. **Expected improvement:** list freshness goes from months to days.

### Tier 2 — capabilities that make it personal

## EV-008 — Per-app privacy dashboard

**Status: WIRED 2026-12-07** — `core/stats/AppPrivacySummary.kt` + 3 tests (grouping, vendor breakdown, 7-day retention pruning). **Live**: bounded in-memory (app x domain) window in `AdShieldRepository` (4000 rows; memory-only like the per-app counters), summarised in the analysis pipeline, shown in the Settings panel.
1. **Problem:** users cannot see WHICH app produced blocked/allowed ad traffic; stats are aggregate.
2. **Evidence:** `core/dns/UidAttributionCache.kt` (query→uid attribution exists), `core/stats/AppBlockTally.kt` (top apps).
3. **Explanation:** attribution turns "1,200 trackers blocked" into "GCash tried 3 ad endpoints; TikTok tried 240" — the feature that makes the value legible per app.
4. **Solution:** per-app screen: registrable-domain list per app (first/last seen), vendor breakdown via `AetherPlaybook.classify`, exportable per-app evidence card (receipt-integrity style).
5. **Feasibility:** A.
6. **Permissions:** none new.
7. **Dependencies:** none.
8. **Cost:** UI work + DB index on (uid, registrable domain).
9. **Privacy:** all local; 7-day retention default; exports are explicit user action and redact by default.
10. **Security:** no detection change; never expose uid↔domain beyond the device.
11. **Performance:** counters exist; bounded rows + index.
12. **Plan:** feature flag `perAppDashboardEnabled` default ON (additive view).
13. **Test:** aggregation + retention pruning (attribution cache tests already exist).
14. **Rollback:** flag off hides the screen; data unaffected.
15. **Expected improvement:** the noisiest offender is visible in seconds; trust in the numbers rises.

## EV-009 — App-update tracker drift detection

**Status: CORE IMPLEMENTED 2026-12-07** — `core/stats/UpdateDriftDetector.kt` + 4 tests (shared-parent suppression, empty-baseline rule, honest describe). PACKAGE_REPLACED wiring + notification pending.
1. **Problem:** an app update can silently add new tracker endpoints and nobody notices.
2. **Evidence:** UidAttributionCache first-seen tracking; `ACTION_PACKAGE_REPLACED` is a normal broadcast.
3. **Explanation:** compare an app's observed endpoint set across its versions; domains newly seen after an update are "drift leads" (evidence only — they can feed EV-006 proposals with consent, never auto-block).
4. **Solution:** on PACKAGE_REPLACED snapshot the app's trailing 30-day domain set as baseline; flag new registrable domains post-update as DRIFT-category leads; optional notification "App X now talks to Y".
5. **Feasibility:** B.
6. **Permissions:** none new.
7. **Dependencies:** EV-008 aggregation.
8. **Cost:** small per-package state.
9. **Privacy:** local only.
10. **Security:** visibility increase; drift leads are evidence, never policy.
11. **Performance:** event-driven, negligible.
12. **Plan:** `driftDetectionEnabled` default ON; notifications default OFF.
13. **Test:** baseline-vs-new set diff with shared-parent dedup (a CDN subdomain of the same parent is not drift).
14. **Rollback:** preference off.
15. **Expected improvement:** catches "the update snuck in a tracker" — currently invisible in every blocker.

## EV-010 — DoH / Private-DNS bypass visibility (detection only)

**Status: WIRED 2026-12-07** — `core/dns/BypassVisibility.kt` + 4 tests (exact endpoint matching, Private-DNS parsing incl. "Hostname" mode, coverage labels that never claim the whole device). **Live**: `readPrivateDnsState()` (Settings.Global, read-only), coverage label from live totals + observed in-app-DoH/Private-DNS signals, per-visibility switch in the Settings panel.
1. **Problem:** apps using their own DoH, or the device's Private DNS setting, can bypass local DNS filtering silently while the user believes coverage is total.
2. **Evidence:** architecture invariant "DNS-only routing, fail-closed resolver" (`core/agents/AgentRuntime.kt`); the known-gaps list below.
3. **Explanation:** interception is deliberately off the table (it needs TLS interception). Detection is not: we can check the Private DNS setting, match connections to known public-resolver endpoints where our routing sees them, and name apps with known in-app DoH — then report coverage honestly.
4. **Solution:** phase 1 (this item): settings check + bundled public-resolver endpoint set + app reputation note; coverage line reads "100% of queries that reached us" instead of an implied total. Phase 2 (opt-in "route but don't touch" for port 853/443 metadata) needs its own review.
5. **Feasibility:** B (phase 1 A).
6. **Permissions:** none new (phase 1).
7. **Dependencies:** none (phase 2 would change routing opt-in).
8. **Cost:** small endpoint set maintenance.
9. **Privacy:** local checks; metadata only, payloads never inspected.
10. **Security:** visibility increase; must never grow into interception.
11. **Performance:** phase 1 negligible; phase 2 opt-in and measured.
12. **Plan:** `bypassVisibilityEnabled` default ON (phase 1).
13. **Test:** settings detection; endpoint-set matching; honest-label formatting test.
14. **Rollback:** preference off.
15. **Expected improvement:** trust through honest coverage reporting instead of implied perfection.

## EV-011 — Philippine threat pack

**Status: CORE IMPLEMENTED 2026-12-07** — `core/intel/ThreatPack.kt` (boundary-safe loader + PH brand watchlist derived from `SENSITIVE_BRANDS` + golden lookalike rule) + 4 tests. Ad-network domain entries deliberately ship via EV-007 deltas after curation review — none are fabricated here.
1. **Problem:** generic global lists under-detect local PH ad networks and PH-brand phishing.
2. **Evidence:** `UrlInspector.SENSITIVE_BRANDS` is already PH-weighted (gcash, maya/paymaya, bpi, bdo, unionbank, landbank, metrobank, securitybank, chinabank, rcbc, …).
3. **Explanation:** a curated local pack (PH ad-network tracker domains + active PH-brand phishing domains) compounds with the existing brand-lookalike heuristics — same tooling, better priors.
4. **Solution:** a separate bundled pack with its own as-of date, entries marked `source=PH_PACK` for evidence transparency; refreshed through EV-007 deltas when that exists.
5. **Feasibility:** A.
6. **Permissions:** none.
7. **Dependencies:** EV-007 for freshness (otherwise static).
8. **Cost:** curation time + upstream licence review.
9. **Privacy:** bundled, nothing leaves the device.
10. **Security:** increases; overblocking bounded by allowlist + removal deltas.
11. **Performance:** identical to existing feed lookup.
12. **Plan:** `phThreatPackEnabled` default ON (these domains are ad/phish anywhere, not just in PH).
13. **Test:** golden entries — a gcash lookalike is flagged, gcash.com itself never is.
14. **Rollback:** toggle off.
15. **Expected improvement:** hit rate on this user base's actual threat landscape rises sharply.

### Tier 3 — the large future (needs its own approved design first)

## EV-012 — Federated, privacy-preserving new-tracker discovery

**Status: CLIENT GATE IMPLEMENTED 2026-12-07** — `core/federated/ShareGate.kt` + 4 tests (consent, local threshold, payload = domain+shape only). The server/relay/aggregate still requires its own approved design before any networked part exists.
1. **Problem:** one device only sees its own traffic; a brand-new tracker is invisible locally until it ages into lists.
2. **Evidence:** EV-003 corpus thresholds; `DetectionMetrics.MIN_SAMPLES_FOR_RATE`.
3. **Explanation:** count-only, threshold-gated sharing: a device shares a domain + a coarse shape label only after a local threshold, through a relay that strips IP/timing; a result is published only after ≥ N independent devices report it; every client verifies the signed aggregate and cross-checks against local evidence before applying. Documented k-anonymity floor.
4. **Solution:** requires a new approved design (server component, threat model, poisoning defence: per-device keys, rate limits, cross-checks).
5. **Feasibility:** C — deliberately.
6. **Permissions:** explicit opt-in for any sharing.
7. **Dependencies:** EV-003 (local threshold gates any share), EV-007 (result distribution).
8. **Cost:** server infrastructure + a formal design review.
9. **Privacy:** nothing but domain+shape past the threshold; no history, no timing, no identity — and a visible "what we would share" preview.
10. **Security:** aggregate poisoning is the new attack surface; results are advisory until local evidence agrees.
11. **Performance:** background, batched, negligible.
12. **Plan:** default **OFF**; explicit opt-in only.
13. **Test:** local threshold gate; poisoned-aggregate rejection; k-anonymity floor enforcement.
14. **Rollback:** stop consuming federated results; local detection unaffected.
15. **Expected improvement:** tracker discovery latency from weeks to hours — without a surveillance business model.

## EV-013 — Rules CI: replay rulesets against recorded DNS flows before shipping

**Status: GATE LIVE 2026-12-07** — `RulesCiReplayTest` runs in the standalone suite on every push (3 tests: known-good never blocked, known-bad always blocked, label-boundary matching) with the corpus mirrored at `tools/verification/rules-ci/`. Advisory → blocking after one release cycle, per field 12.
1. **Problem:** any rule or delta can break an app; EV-006's probation only catches it AFTER shipping.
2. **Evidence:** BUG_HUNT_2's methodology ("defects found by making the code run") applied to rules.
3. **Explanation:** a CI harness replays the DNS question flows of a corpus (top sites + documented PH-app endpoints — queries only, no user data) against the proposed ruleset; any resolution regression blocks the delta.
4. **Solution:** `tools/verification/rules-ci` harness + recorded question corpus; a blocking gate in `core-verification`; deltas carry a "rules-CI green" attestation.
5. **Feasibility:** A/B.
6. **Permissions:** none (CI-side only).
7. **Dependencies:** EV-007 (gate for deltas).
8. **Cost:** corpus maintenance + CI minutes.
9. **Privacy:** corpus is synthetic and public-toplist queries only.
10. **Security:** strictly increases (fewer breakage ships).
11. **Performance:** CI-time only; zero runtime cost.
12. **Plan:** gate starts advisory, becomes blocking after one release cycle.
13. **Test:** the harness IS the test; ship it with known-good/known-bad fixtures.
14. **Rollback:** demote the gate to advisory.
15. **Expected improvement:** "the rules don't break apps" becomes a checked property instead of a hope.

---
## Known gaps that stay gaps (deliberately)
- No DNSSEC validation, no TLS interception, no root features, no universal video-ad removal,
  no real-time packet capture of non-DNS traffic. Adding any requires a new approved design.

---

## 2026-12-09 intake — EV-014 … EV-033 (Rounds 1 and 2)

Twenty additions, ten per round, each implemented as platform-free Kotlin in `core/` with a JUnit
test class registered in both the Gradle unit tests and the standalone suite. The full 15-field
records, the verification runs and the honest limits of that evidence live in
`docs/reports/EVOLUTION_ROUNDS_1_2.md`; the scope of Rounds 3–25 is fixed in
`docs/evolution/ROADMAP_25_ROUNDS.md`.

| ID | Addition | Module | Status |
|---|---|---|---|
| EV-014 | Per-app DNS request budget | `core/dns/QueryBudgetGovernor.kt` | core + tests, CI green |
| EV-015 | Custom-rule linter | `core/rules/RuleLinter.kt` | core + tests, CI green |
| EV-016 | Filter-list health scorecard | `core/lists/ListHealthScorecard.kt` | core + tests, CI green |
| EV-017 | Weekly protection digest | `core/stats/ProtectionDigest.kt` | core + tests, CI green |
| EV-018 | Breakage triage suggestions | `core/intel/BreakageTriage.kt` | core + tests, CI green |
| EV-019 | Cache TTL advisor | `core/dns/TtlAdvisor.kt` | core + tests, CI green |
| EV-020 | Captive portal vs blocked probe | `core/dns/CaptivePortalDetector.kt` | core + tests, CI green |
| EV-021 | Bounded quiet hours | `core/rules/QuietHoursPolicy.kt` | core + tests, CI green |
| EV-022 | Explainable domain risk grade | `core/intel/DomainRiskGrader.kt` | core + tests, CI green |
| EV-023 | VPN coexistence diagnosis | `core/trust/VpnCoexistenceAdvisor.kt` | core + tests, CI green |
| EV-024 | Battery-aware work budget | `core/eval/BatteryBudgetPlanner.kt` | core + tests, CI green |
| EV-025 | Filter-source URL validator | `core/lists/FilterSourceValidator.kt` | core + tests, CI green |
| EV-026 | Export redaction | `core/backup/ExportRedactor.kt` | core + tests, CI green |
| EV-027 | Notification digest throttle | `core/events/NotificationDigestThrottle.kt` | core + tests, CI green |
| EV-028 | Settings search index | `core/presentation/SettingsSearchIndex.kt` | core + tests, CI green |
| EV-029 | Filipino glossary + coverage audit | `core/presentation/LocalizationGlossary.kt` | core + tests, CI green |
| EV-030 | Quick tile / widget state model | `core/presentation/QuickTileStateModel.kt` | core + tests, CI green |
| EV-031 | Crash-safe counter journal | `core/stats/CounterJournal.kt` | core + tests, CI green |
| EV-032 | Encrypted upstream fallback ladder | `core/dns/UpstreamFallbackLadder.kt` | core + tests, CI green |
| EV-033 | Permission explainer | `core/audit/PermissionExplainer.kt` | core + tests, CI green |

**Not yet true:** none of these is reachable from a Compose screen yet. Wiring is Round 3 and is
tracked as such in the roadmap; until then the app's user-visible behaviour is unchanged.
