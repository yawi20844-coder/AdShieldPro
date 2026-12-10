# BUG HUNT 4 — Fake-hunt report

Scope: **fabricated metrics/data, placebo actions, fake progress/timers, misleading
capability labels**. Follows BUG_HUNT_3 (UI-button hunt); already-fixed areas were
re-verified, not re-litigated.

Method: repository-wide greps (Random, `delay(`, `while (true)`, fake/simulate/dummy/
placeholder/mock, 100%/military/guarantee/AI, every telemetry field and label), full
reads of the telemetry engines and the agent/intel core, and end-to-end trace of every
"smart"/"AI" number to its OS or engine source.

---

## 1. Findings and fixes

### F1 — Dead intelligence panels rendered as a feature but never writable (FIXED: wired to the real pipeline)

`IntelligenceScreen` had three panels — **"Module health"**, **"Security research"**,
**"Proposed improvements"** — bound to `IntelligenceUiState.health/researchNotes/
evolutionProposals`. Greps proved **no code path ever wrote those fields**: the panels
could never render on any build. Meanwhile the complete, tested agent stack
(`core/agents/AgentRuntime.kt` — deterministic action gate, conflict resolver, health
state with automatic failure isolation) and `AetherPlaybook.suggestBlockRules`
(documented "never silently writes rules … so the UI can ask for consent") had **zero
callers in the app**.

Fix — one honest pipeline in `AdShieldViewModel.runIntelligenceAnalysis()`:

- `AgentCoordinator` (now a real ViewModel field, accumulating run health) executes two
  tasks per analysis: **SENTINEL** returns the threat assessments `ThreatEngine` just
  produced (already `engineId="SENTINEL"`, so the action gate's engine lookup works
  natively), **EVOLUTION** runs `AetherPlaybook.suggestBlockRules` over the real session
  hosts. The coordinator merges/gates findings and records each run's audit entry.
- **"Module health"** now renders `healthOf()` per agent: status label + real
  consecutive-failure counts from this coordinator (a failing module really is
  isolated by the runtime).
- **"Proposed improvements"** now renders the playbook's recommendations as
  `EvolutionProposalUi` (domain, rationale, real breakage-risk), filtered against
  already-adopted block rules. A new **"Approve & add block rule"** button calls the new
  `AdShieldViewModel.adoptProposal()`, which adds a real `RuleType.BLOCK` /
  `RuleMatchType.SUBDOMAIN` custom rule — consent-gated exactly as the contract demands.
- The run's coordinator audit joins the TrustCompiler violations in the audit trail.
- **"Security research" (`researchNotes`) was deleted outright** — there is no real
  source for that content in the app; inventing notes would be the very thing this hunt
  exists to remove.

### F2 — Battery/thermal telemetry fabricated 80% / 31.0°C when the OS reports nothing (FIXED: nullable readings, honest "—" labels)

`SystemOptimizerEngine.readBatteryThermalSnapshot()` fell back to `else 80` (battery
percent), `?: 310` (temperature tenths) and `"Normal"` (health) when the sticky
`ACTION_BATTERY_CHANGED` broadcast is absent or has no readings — i.e. on battery-less
Android TV/boxes the app displayed **invented live telemetry**.

Fix:

- `BatteryThermalSnapshot.batteryPercent/temperatureCelsius/voltageMillivolts/isCharging`
  are now nullable; the reader returns `null` for unreported values (with explicit
  `Int.MIN_VALUE` sentinels on the extras) and labels them `"Unavailable"` / "—".
- New honest formatters (`RuleBasedOptimizationPredictor.formatPercent /
  formatTemperatureCelsius / formatMillivolts`) used at every display site (Home
  optimizer card, Optimizer "Temp & Bat" pill, Game Booster pills, Battery & Thermal
  tab pills and alerts).
- `isOverheating`/`isLowBattery` require real readings; smart-boost "verified battery
  health" now says "Battery and temperature sensors are unavailable on this device"
  when nothing was reported; `GameSessionRecord` start readings are nullable too
  (kotlinx-serialized; old records still decode).
- All consumers updated (`SmartOptimizationWorker`, game-boost thermal gate, battery
  profiles' message strings).

### F3 — "AI" labels over a rule-based engine (FIXED: truthful labels)

"AI Smart Boost & Phone Optimizer" (Home) and "AI smart boost" (Optimizer hero) name a
feature that is `RuleBasedOptimizationPredictor` + measured snapshots — no ML, no
network model. README admitted this ("The 'AI' feature name refers to local, rule-based
analysis … it does not call a cloud AI service") but the app itself did not.

Fix: labels renamed to **"Smart Boost & Phone Optimizer"** / **"Smart boost"**; README
kept the disclosure and records the rename. ("AI Reels & Short-Drama Ads" names a
content genre — ad networks used by AI-generated-reel/short-drama apps — and is not a
claim about AdShield's technology; kept.)

---

## 2. Verified real (audited this pass — no action needed)

| Item | Evidence |
| --- | --- |
| Battery/thermal/RAM/storage telemetry | `registerReceiver(ACTION_BATTERY_CHANGED)`, `ActivityManager.MemoryInfo`, `StatFs`, `PowerManager.currentThermalStatus` (BUG_HUNT_3 §1.1) |
| `delay(5000)` telemetry loop (`AdShieldViewModel:620`) | calls the real readers + `refreshIntelligenceState()` every 5s — honest polling |
| Session counters (`sessionTotalQueries/BlockedQueries/…`) | incremented per real query outcome in `AdShieldRepository.recordDnsQuery`-path (repository:324-340), latency is an explicit EWMA |
| "Real-Time RAM Usage Trend" | ring buffer appended on every real `readRamSnapshot()` (engine:231-233); determinate bar bound to real `usagePercent` |
| "Live top apps" (Activity) | real per-app session records, honest empty-state about attribution limits |
| "Live Rule Engine Diagnostic Tester" (Rules) | interactive test against the real rule engine |
| Progress indicators (3 sites) | indeterminate during real work, determinate from real values — no fake timers |
| `StatsAndBillingMetrics` | **does not exist in the repo** (stale session note; nothing to audit) |
| ThreatPack, SecurityEventBus, UpdatePromptActivity, AdShieldApplication, eval labs, IntelligenceText, docs/index.html | verified real/honest in the pre-fix audit (see §3) |

## 3. Pre-fix audit inventory (grep/read pass before the fixes)

- `Random` uses are seeded eval corpora (`AdversarialLab`), DNS-0x20 (`UpstreamDnsResolver:104`) and SecureRandom ISN (`AdShieldVpnService:139`) — legitimate.
- `fake|simulate|dummy|placeholder|mock` matches are honest comments + checksum placeholders (`IpPacketFraming.kt`).
- Core copy claims no "100%", no "military-grade", no guarantees; `ThreatEngine` states it is "not machine learning".
- All settings toggles trace to real effects (detailedDnsLogging→repository, adaptiveRules→service, autoStartOnBoot→BootCompletedReceiver, excludedAppPackages→service).
- `docs/index.html` demo labels itself "Simulated" everywhere.

## 4. Verification

- `tools/build-standalone.sh` — **EXIT 0, 436/436** with the nullable battery schema.
- `tools/verification/verify_room_migration.py` — **MIGRATION 2→3 VALID** (first run of this tool).
- UI structural compile (kotlinc, core on classpath): zero errors on all new symbols
  (AgentCoordinator/AgentId/AgentTask/AgentContext/EvolutionProposalUi/adoptProposal/
  statusLabel/…); one real miss caught and fixed (missing `TextButton` import in
  `IntelligenceScreen`). Residual errors are the BUG_HUNT_3 §4 noise classes; new noise
  member noted: `RuleBasedOptimizationPredictor` is unresolved in this check because
  `engine/optimizer/` is outside the standalone core set (its 26 pre-existing uses show
  the same message).
- `tools/website-smoke.mjs` — PASS (unchanged site).

## 5. Deliberate non-fixes

- Seeded `Random` in eval labs (correct test practice).
- EWMA latency smoothing (documented math, not fabrication).
- "Smart Boost" name kept (the feature is real; only the "AI" claim was removed).

---

# Pass 2 — "find more"

Method: traced the remaining un-audited surfaces end-to-end — browser toggles vs.
real WebView actions, boot restore, filter sync/counts, scheduling settings, log
retention, notification text, update download/verify, decorative visuals, and every
maintenance button. Ground truth for rule counts came from executing the real
`FilterRuleEngine.parseFilterListContent` on the bundled assets.

## 6. Pass 2 findings and fixes

### F5 — Filters screen showed a stale, wrong rule count (FIXED)

The seed hardcoded `ruleCount = 215` for the bundled core baseline, but the real
parser extracts **248** valid rules from `default_blocklist.txt` (verified by running
`parseFilterListContent` — 239 subdomain + 3 wildcard + 6 allow rules, 0 duplicates).
The count feeds the "compiled rules" headline and the per-source line — a fake
metric. Fix: `BundledFilterCatalog.CORE_RULE_COUNT = 248` (matching the three other
constants, all verified exact: 94/48/32), and `rebuildActiveFilterListsLocked` now
persists the freshly parsed count whenever it differs from stored metadata
(was: only when 0), so a future asset edit self-heals instead of drifting.

### F6 — Browser telemetry labels overclaimed (FIXED)

"Live Layer-3 Browser Telemetry Strip" / "Blocked Ads: N" / "Layer 4 FilterRuleEngine":
the interceptor works at the application layer (WebView `shouldInterceptRequest` +
hostname rules), and the counter includes tracker/malware list matches, not only ads.
Fixed to "Blocked: N" and accurate comments.

### F7 — `readinessScore` floor hid severity (FIXED)

Model documents "0..100 based on real measured metrics" but the computation clamped
`coerceIn(35, 100)` — a critically degraded device still showed ≥ 35/100. Tests pin
only 100 (healthy) and <50 (stressed), so the floor is removed: `(100 - penalty).coerceIn(0, 100)`.

## 7. Pass 2 verified real (no action)

| Item | Evidence |
| --- | --- |
| Browser request blocking | real `shouldInterceptRequest` → rule engine + third-party ad-path heuristics → empty blocked response; counter from real blocks |
| Browser toggles (cosmetic/popup/cookies/JS) | each drives a real WebView/`CookieManager` setting; cosmetic script injects only when enabled |
| "Clear Cookies & Cache" | actually clears cookies, WebStorage, cache, history |
| Browser scope disclosure | sheet states non-root apps cannot inject CSS into external browsers |
| Boot auto-restore | consent-checked (`VpnService.prepare`), gated on prior-active + opt-in, honestly defers on background-start restrictions; toggle labelled "Auto-Restore" |
| Filter sync | real OkHttp HTTPS downloads, insecure-redirect rejection, counts from `parsed.totalValidRules`, honest "Tap Sync Now" initial status |
| Bundled constants 94/48/32 | match assets exactly (real parser) |
| Game boost | DNS cache trim (measured count), disk-logging pause, DND with honest permission fallback, thermal check, session record, real launch |
| Smart auto-optimize | real `WorkManager` periodic work with battery constraint; scheduled at startup and on toggle |
| Log retention | real DAO pruning by cutoff (logs + app stats) |
| Notification | "Blocked X of Y DNS queries • PROTOCOL" from live session state |
| Update check/download | real GitHub API, version-code compare, SHA-256 verified (constant-time `MessageDigest.isEqual`), trusted-URL + redirect checks before install prompt |
| "Score N/100" | penalty-derived from real RAM/storage/junk/thermal readings (floor removed — F7) |
| FuturisticKit gauges | self-documented decorative; gauge values bound to real metrics |
| "Clear Statistics and Logs" | clears DNS logs + daily stats tables and resets live counters |
| DND grant, protection-mode select, DNS presets | wired to real system/resolver APIs (prior audits; re-confirmed wiring points) |
