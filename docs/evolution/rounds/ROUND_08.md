# Round 08 — Battery efficiency and power management

**Round purpose:** this app runs a permanent foreground service on a phone the user carries all day.
Battery cost is therefore a product-survival property, not a tuning detail: an ad blocker that costs
2%/hour is uninstalled regardless of how well it blocks.

**Measured starting point (2026-12-09)** — all verified by grep over `app/src/main`:

| Fact | Count | Consequence |
|---|---|---|
| `WAKE_LOCK` | **0** | The app already holds no wakelocks. Nothing to remove — it must stay that way, which is a different item (an audit rule, not a refactor). |
| `AlarmManager` / `setExact` / `setRepeating` | **0** | No alarms exist. Same conclusion: verify, do not "fix". |
| `isPowerSaveMode` | **0** | Battery saver is never consulted. |
| `isThermalStatus` | **0** | Thermal state is never consulted. |
| `NetworkType.CONNECTED` in filter sync | present | Large list downloads may run on metered data. |
| `NotificationChannel(` sites | 7 | Channels are created in several places with no importance audit. |

Features below therefore focus on *decisions the app does not currently make* (power-aware deferral,
reduction, metering, measurement) and on *audits that keep its good properties* — not on removing
things that are already absent.

**Frozen:** DNS availability. Filtering is never deferred, reduced or gated by power state; only
maintenance, analysis and telemetry are.

---

### R08-F01 — Battery-cost measurement procedure

- **Purpose:** There is no procedure and no number for "what does an hour of protection cost", so any battery claim would be invented.
- **Functionality:** A repeatable procedure: fixed workload (N queries/min), screen off, radio fixed, measure battery counter delta and CPU time over 60 minutes; record device, build and settings.
- **User Benefit:** The app's real cost becomes known and improvable.
- **Technical Implementation:** Procedure in `docs/quality/BATTERY.md`; uses `BatteryManager` counters (already used elsewhere) and `SystemClock` monotonic; results recorded per release.
- **Dependencies:** R07-F44 (measurement honesty policy).
- **Resource Impact:** Measurement only.
- **Privacy and Security:** Local counters only.
- **Testing Requirements:** Procedure reproducible; two runs within a stated variance, otherwise re-run.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R08-F02 — Per-query CPU proxy metric

- **Purpose:** CPU time per 1,000 queries predicts battery cost without waiting an hour.
- **Functionality:** Track CPU microseconds per 1,000 queries (from process CPU time deltas) and expose it in diagnostics.
- **User Benefit:** Fast feedback on regressions that would cost battery.
- **Technical Implementation:** `core/perf/LatencyHistogram` (R07-F01) for query timings plus a cumulative CPU counter sampled periodically.
- **Dependencies:** R07-F01.
- **Resource Impact:** Negligible.
- **Privacy and Security:** No query content.
- **Testing Requirements:** Metric responds proportionally to a synthetic workload; insufficient-sample gate respected.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android CPU stats).

### R08-F03 — Keep the app alarm- and wakelock-free (audit rule)

- **Purpose:** The app has zero wakelocks and zero alarms today; a future change could add one silently.
- **Functionality:** A static rule that fails the build if `WAKE_LOCK` permission, `AlarmManager`, `setExact`, `setRepeating` or `keepScreenOn` appears in source or manifest without an explicit, reviewed exception.
- **User Benefit:** The property that makes the app battery-friendly by construction is defended.
- **Technical Implementation:** `CodeAuditor` rule CA-16 over `app/src/main`.
- **Dependencies:** R01-F10.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Auditor self-test with fixture violations; current tree passes.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R08-F04 — Power budget policy for background tasks

- **Purpose:** Background work runs regardless of charging state, battery level, battery saver, thermal state or metered data, so maintenance and analysis can cost power exactly when the device is constrained.
- **Functionality:** A pure policy mapping (task class × device state) → RUN / RUN_REDUCED / DEFER / DEFER_UNTIL_CHARGING / SKIP, with reasons and a stated condition to retry. DNS-critical filtering is never deferred.
- **User Benefit:** Background work costs battery only when the device can afford it, while filtering stays unconditional.
- **Technical Implementation:** `core/power/PowerBudgetPolicy.kt` (pure, no Android types); the scheduler consults it before enqueueing/running and records the decision.
- **Dependencies:** R01-F28, R08-F03.
- **Resource Impact:** Positive by construction.
- **Privacy and Security:** No effect on filtering decisions — asserted by test.
- **Testing Requirements:** Full matrix test over task class × charging × battery × saver × thermal × metering; assertion that `DNS_CRITICAL` is never deferred. **Implemented and tested in this round.**
- **Priority:** Critical
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R08-F05 — Thermal-aware scheduling

- **Purpose:** Thermal state is never read (`isThermalStatus` absent), so heavy maintenance can run while the phone is already hot.
- **Functionality:** At moderate thermal status, heavy tasks are deferred; at severe, all non-critical work is skipped and analysis is reduced.
- **User Benefit:** No contribution to device heat, no thermal-throttled experience caused by the blocker.
- **Technical Implementation:** Thermal input into `PowerBudgetPolicy`; Android signal read in `:app`; no new permission.
- **Dependencies:** R08-F04.
- **Resource Impact:** Positive.
- **Privacy and Security:** Filtering unaffected.
- **Testing Requirements:** Policy matrix (R08-F04) covers thermal; device check on a warming session.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified (policy); Conditional (device signals).

### R08-F06 — Respect battery saver and reduce non-essential work

- **Purpose:** `isPowerSaveMode` is never consulted; under battery saver the app behaves exactly as before.
- **Functionality:** In saver mode: no update checks, no list sync unless stale beyond a threshold, reduced analysis depth, no metrics collection, unchanged DNS.
- **User Benefit:** The app helps the user's own battery-saving intent instead of fighting it.
- **Technical Implementation:** Saver input into the policy; UI shows a "reduced background activity" note so behaviour is not mysterious.
- **Dependencies:** R08-F04.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Policy matrix; UI note rendering test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F07 — Metered-network awareness for list sync

- **Purpose:** `FilterUpdateWorker` requires any connected network, so a large list update may consume mobile data.
- **Functionality:** Large list downloads require unmetered data (or an explicit user override); small delta updates may use metered data when battery allows.
- **User Benefit:** No surprise data usage.
- **Technical Implementation:** `setRequiredNetworkType(UNMETERED)` for full sync, `CONNECTED` for deltas; policy decision from R08-F04.
- **Dependencies:** R08-F04, R07-F18.
- **Resource Impact:** Positive (radio time).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Work-request constraint assertion per sync type.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R08-F08 — Charging-only heavy maintenance by default

- **Purpose:** Database maintenance and evidence compaction cost I/O; there is no reason to run them on battery.
- **Functionality:** Default to charging (or battery ≥ 40%) for maintenance-class tasks, with a user override.
- **User Benefit:** No maintenance cost while running on battery.
- **Technical Implementation:** Constraint from `PowerBudgetPolicy` applied via `WorkRegistry` (R01-F28).
- **Dependencies:** R08-F04.
- **Resource Impact:** Positive.
- **Privacy and Security:** Retention pruning must still eventually run — a maximum deferral window is enforced.
- **Testing Requirements:** Test that deferral is bounded so pruning cannot be postponed indefinitely.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F09 — Screen-state-aware UI refresh

- **Purpose:** UI flows may keep updating while the screen is off, burning CPU for pixels nobody sees.
- **Functionality:** Stop UI collection and metrics refresh when the screen is off or the app is backgrounded; resume without data loss.
- **User Benefit:** Less battery with no functional change.
- **Technical Implementation:** Lifecycle-aware collection (`repeatOnLifecycle`) and a screen-state input to the policy; totals come from the store, not from live counting.
- **Dependencies:** R07-F12.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test that no collection occurs while stopped; totals equal after resume.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R08-F10 — Critical-battery behaviour

- **Purpose:** At very low battery the "helpful" features are the least welcome.
- **Functionality:** Below a threshold (e.g. 5%, not charging): keep filtering, stop analysis, stop metrics, show a one-time notice that background extras are paused.
- **User Benefit:** The phone lasts longer while still blocking ads and trackers.
- **Technical Implementation:** Policy level in `PowerBudgetPolicy`; single notification, not repeating.
- **Dependencies:** R08-F04.
- **Resource Impact:** Positive.
- **Privacy and Security:** Filtering untouched.
- **Testing Requirements:** Matrix test at 1%, 5%, 6%; notification-once test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F11 — Notification-throttling to avoid wakeups

- **Purpose:** Frequent notification updates wake the device display and cost power.
- **Functionality:** Update the ongoing notification at most every N seconds and only when the content actually changes.
- **User Benefit:** Fewer wakeups, less battery, less distraction.
- **Technical Implementation:** Change-detection + rate limit in the notifier (R02-F47).
- **Dependencies:** R02-F47.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Rate-limit test; content-change test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F12 — Notification-channel importance audit

- **Purpose:** Seven channel-creation sites exist; importance choices determine whether the app causes heads-up interruptions.
- **Functionality:** One policy: ongoing protection = low/minimal importance (no sound), errors = default, nothing = high/heads-up unless the user opts in.
- **User Benefit:** The app never shouts about routine state.
- **Technical Implementation:** Central factory (R02-F47) with an importance table; existing channel ids preserved to avoid user-visible resets.
- **Dependencies:** R02-F47.
- **Resource Impact:** Positive (fewer display wakeups).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Channel-importance assertion per channel id.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F13 — Idle-connection trimming for encrypted upstreams

- **Purpose:** Idle HTTP/2 and DoT connections consume radio state and memory.
- **Functionality:** Close idle upstream connections after a documented idle period (screen off or low battery), reopening on demand.
- **User Benefit:** Lower standby cost without affecting correctness.
- **Technical Implementation:** Connection pool eviction on lifecycle events; the next query reconnects (cost: one handshake, disclosed).
- **Dependencies:** R07-F16.
- **Resource Impact:** Positive.
- **Privacy and Security:** Must not change protocol selection.
- **Testing Requirements:** Test that reopening occurs transparently; latency impact measured.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F14 — Coalescing benefit verification

- **Purpose:** The in-flight coalescer saves upstream traffic, but the saving is unmeasured; unmeasured wins get removed by accident.
- **Functionality:** Count coalesced duplicates per session and expose the ratio.
- **User Benefit:** Confirms a battery-relevant optimisation is doing its job.
- **Technical Implementation:** Counters from the existing coalescer into diagnostics/metrics.
- **Dependencies:** Existing coalescer.
- **Resource Impact:** None.
- **Privacy and Security:** Counts only.
- **Testing Requirements:** Deterministic counter test with a scripted duplicate pattern.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F15 — Browser session power discipline

- **Purpose:** The in-app browser is the most expensive component the user can open.
- **Functionality:** Stop timers and defer work when the browser is paused; release resources on exit (R06-F23).
- **User Benefit:** Browsing in-app costs no more than it must.
- **Technical Implementation:** Lifecycle hooks in the browser controller (R03-F11).
- **Dependencies:** R03-F11, R06-F23.
- **Resource Impact:** Positive.
- **Privacy and Security:** Releasing state also clears local traces (disclosed).
- **Testing Requirements:** Device measurement of paused CPU; resource-release assertion.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R08-F16 — Update-check frequency policy

- **Purpose:** Update checks are pointless on a metered, low-battery, power-saved device.
- **Functionality:** Default: at most once per 24 h, only when unmetered or battery ≥ 20%, never in saver mode; the user can check manually anytime.
- **User Benefit:** Security updates still arrive without silent cost.
- **Technical Implementation:** Policy input + existing update gateway (R03-F12).
- **Dependencies:** R08-F04.
- **Resource Impact:** Positive.
- **Privacy and Security:** Manual check always available.
- **Testing Requirements:** Policy matrix; manual-check test bypasses deferral.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F17 — Bounded deferral windows

- **Purpose:** A deferral policy that can postpone forever is a disguised outage (retention never prunes, lists never refresh).
- **Functionality:** Every deferrable task carries a maximum deferral (e.g. retention 7 days, sync 72 h) after which it runs regardless of power state, with a notice.
- **User Benefit:** Correctness guarantees survive power policy.
- **Technical Implementation:** `maxDeferralMs` per task class in the policy, checked against last-run timestamps.
- **Dependencies:** R08-F04.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Retention is a privacy control — it must not be indefinitely deferred; asserted.
- **Testing Requirements:** Test that an expired deferral forces a run.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R08-F18 — Power-state-aware analysis depth

- **Purpose:** Deep analysis is CPU-expensive and optional; filtering is not.
- **Functionality:** Full depth only when charging or battery healthy; reduced depth in saver/low-battery; off under critical battery.
- **User Benefit:** Filtering keeps working; analysis waits for a better moment.
- **Technical Implementation:** Input to the analysis policy (R05-F17) from `PowerBudgetPolicy`.
- **Dependencies:** R05-F17, R08-F04.
- **Resource Impact:** Positive.
- **Privacy and Security:** Verdict for blocked names unchanged — asserted.
- **Testing Requirements:** Blocked-set equality test across power states.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F19 — Wakeup accounting

- **Purpose:** "No alarms" is verified at the code level, but actual wakeups from WorkManager, network and notifications are unmeasured.
- **Functionality:** Count process wakeups per hour in diagnostics and record it in the battery report.
- **User Benefit:** Objective evidence for a low-power claim.
- **Technical Implementation:** Debug/reporting counters around service and worker entry points.
- **Dependencies:** R08-F01.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Counts only.
- **Testing Requirements:** Counter correlates with a known workload.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R08-F20 — Power regression gate

- **Purpose:** Without a gate, battery cost creeps upward release by release.
- **Functionality:** CI compares the CPU-proxy metric and wakeup counts against recorded baselines; a defined regression fails.
- **User Benefit:** Efficiency is maintained.
- **Technical Implementation:** Baseline files + comparison (R07-F29 mechanism).
- **Dependencies:** R08-F02, R08-F19.
- **Resource Impact:** CI only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** A deliberately regressed path fails the gate.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional.

### R08-F21 — Doze maintenance-window catch-up budget

- **Purpose:** After hours in Doze, several tasks may become due at once and all run in the first maintenance window.
- **Functionality:** Order due tasks by importance and cap the total work per window.
- **User Benefit:** No burst of battery and CPU the moment the phone wakes.
- **Technical Implementation:** Ordering + budget in the scheduler; refused tasks remain due (bounded deferral from R08-F17).
- **Dependencies:** R08-F17.
- **Resource Impact:** Positive.
- **Privacy and Security:** Retention task is ordered first so it is never the one starved — asserted.
- **Testing Requirements:** Test ordering and per-window cap.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F22 — Startup work budget

- **Purpose:** Startup work costs battery on every launch, not just once.
- **Functionality:** Bound startup to a stated allocation/time budget and defer non-critical initialisation to first use.
- **User Benefit:** Launching the app does not cost measurable battery.
- **Technical Implementation:** R07-F31 deferral + budget assertion.
- **Dependencies:** R07-F31.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Startup budget test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F23 — Sync backoff bound with failure awareness

- **Purpose:** Repeated failed syncs cost radio time each attempt.
- **Functionality:** Exponential backoff with a cap and quarantine (R05-F09), so failures do not become radio churn.
- **User Benefit:** Less battery wasted on a failing source.
- **Technical Implementation:** `RetryPolicy` (R04-F04) + quarantine.
- **Dependencies:** R04-F04, R05-F09.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Attempt-count test over a failing source.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F24 — Passive mode under critical battery

- **Purpose:** Users at 3% want blocking and nothing else.
- **Functionality:** A single switch that pauses all non-DNS activity, restorable automatically when charged.
- **User Benefit:** Maximum remaining battery with protection intact.
- **Technical Implementation:** A power level in the policy plus an explicit UI state; no new permission.
- **Dependencies:** R08-F10.
- **Resource Impact:** Positive.
- **Privacy and Security:** Filtering untouched.
- **Testing Requirements:** Test that only DNS work remains scheduled.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F25 — User-visible power settings explanation

- **Purpose:** Users cannot make a trade-off they cannot see.
- **Functionality:** Each background behaviour shows what it costs and when it runs (e.g. "list refresh: daily, Wi-Fi only").
- **User Benefit:** Informed control.
- **Technical Implementation:** Settings section text generated from the policy table so it cannot drift.
- **Dependencies:** R08-F04.
- **Resource Impact:** None.
- **Privacy and Security:** Explains data use, which is also a privacy disclosure.
- **Testing Requirements:** Generator test: every task class has an explanation.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F26 — Honest always-on-VPN cost disclosure

- **Purpose:** A permanent VPN service has an unavoidable baseline cost; hiding it invites angry reviews.
- **Functionality:** Onboarding and settings state that protection requires a persistent service, and that DNS-only routing keeps its cost to DNS traffic.
- **User Benefit:** Realistic expectations, fewer abandoned installs.
- **Technical Implementation:** Existing copy updated in place; no new screens (interface preserved).
- **Dependencies:** R14 (localisation) for text extraction.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Copy review; no claim beyond measured numbers (R08-F01).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F27 — Do-not-disturb for non-critical notices

- **Purpose:** Recovery/analysis notices can arrive at bad times.
- **Functionality:** Non-critical notices are silent and grouped; only protection-impairing events use normal importance.
- **User Benefit:** Quiet phone without hidden failures.
- **Technical Implementation:** Cadence policy (R05-F07) + channel importance (R08-F12).
- **Dependencies:** R05-F07.
- **Resource Impact:** Positive.
- **Privacy and Security:** Impairment notices always deliverable.
- **Testing Requirements:** Test that impairment notices bypass quiet policy.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F28 — Statistics write batching evaluated for battery

- **Purpose:** Batching reduces transactions but adds a flush on stop; the net effect should be measured, not assumed.
- **Functionality:** Measure CPU/write count with and without batching; keep the better configuration.
- **User Benefit:** Evidence-based choice.
- **Technical Implementation:** R02-F33 measured under the battery procedure.
- **Dependencies:** R02-F33, R08-F01.
- **Resource Impact:** Informs configuration.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded comparison.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R08-F29 — CPU-frequency awareness

- **Purpose:** Heavy work scheduled during low-frequency states takes longer and costs more energy per unit of work.
- **Functionality:** Defer heavy tasks when the device reports sustained low performance (best-effort heuristic, disclosed as such).
- **User Benefit:** Work completes when it is cheaper.
- **Technical Implementation:** No new API beyond existing signals; heuristic documented and off by default until measured.
- **Dependencies:** R08-F05.
- **Resource Impact:** Uncertain until measured — hence off by default.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Measurement before enabling; if no benefit, the item is rejected and recorded as such.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Experimental

### R08-F30 — Per-1000-query battery slope estimate

- **Purpose:** Users and developers want a single understandable number; estimates are acceptable only if labelled.
- **Functionality:** Report "≈X% per 1,000 queries (estimate)" derived from measured mAh/query, with the derivation shown.
- **User Benefit:** Understandable cost, honestly labelled.
- **Technical Implementation:** Computed in the battery report from R08-F01 data; never hard-coded.
- **Dependencies:** R08-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Must be labelled an estimate everywhere it appears.
- **Testing Requirements:** Test that no unlabelled figure can be rendered.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional.

### R08-F31 — Idle-time behaviour verification

- **Purpose:** Idle cost is what users actually notice overnight.
- **Functionality:** Overnight test (8 h, screen off, no interaction) asserting battery delta below a stated ceiling and zero unexpected wakeups.
- **User Benefit:** The app does not drain the phone in a pocket.
- **Technical Implementation:** Procedure + recorded result per release.
- **Dependencies:** R08-F01, R08-F19.
- **Resource Impact:** None (measurement).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded result; exceeding the ceiling blocks release.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R08-F32 — Charging-state driven catch-up

- **Purpose:** When the user plugs in, deferred work becomes affordable; nothing triggers then.
- **Functionality:** On charging transition, re-evaluate deferred tasks and run those whose deferral is close to expiry.
- **User Benefit:** Maintenance happens cheaply and on time.
- **Technical Implementation:** Broadcast receiver for charging (no permission) → policy re-evaluation.
- **Dependencies:** R08-F04.
- **Resource Impact:** Positive (spreads work to cheap moments).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Transition test triggers eligible tasks only.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F33 — Data-usage accounting per component

- **Purpose:** Radio time is the largest battery cost; bytes per component are unmeasured.
- **Functionality:** Count bytes for sync, update check and bootstrap, shown in diagnostics.
- **User Benefit:** Data and battery cost becomes attributable.
- **Technical Implementation:** Interceptor-level counters (no payload capture).
- **Dependencies:** R03-F40 (egress allowlist).
- **Resource Impact:** Negligible.
- **Privacy and Security:** Counts only; no URLs logged.
- **Testing Requirements:** Counter accuracy test with a local fake server.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F34 — UI refresh cadence cap under saver

- **Purpose:** Charts and counters updating every second keep the CPU awake.
- **Functionality:** Cap refresh to e.g. 1/s normally and 1/10 s in saver mode.
- **User Benefit:** Less battery while the app is open.
- **Technical Implementation:** Cadence input from the policy (R08-F04) into the UI mapping (R07-F12).
- **Dependencies:** R07-F12.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Emission-rate test per mode.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F35 — Post-update battery sanity check

- **Purpose:** A new version can regress power behaviour without anyone noticing until reviews.
- **Functionality:** First-run-after-update records a short idle sample and flags an anomaly against the baseline for the diagnostics report.
- **User Benefit:** Regressions are caught quickly.
- **Technical Implementation:** Bounded sampling (5 min) with explicit opt-in semantics for any reporting; local only by default.
- **Dependencies:** R08-F19.
- **Resource Impact:** Small one-off sample.
- **Privacy and Security:** Local only; no automatic upload.
- **Testing Requirements:** Anomaly detection test with synthetic data.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Experimental.

### R08-F36 — Documentation of what is *not* running

- **Purpose:** Users and reviewers cannot verify the absence of background work; distrust follows.
- **Functionality:** A published list: no analytics, no wakelocks, no alarms, no background location, no periodic wakeups other than two workers.
- **User Benefit:** Trust backed by verifiable claims.
- **Technical Implementation:** Section in `docs/quality/BATTERY.md` with the grep commands used to verify at each release.
- **Dependencies:** R08-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Direct transparency.
- **Testing Requirements:** Commands re-run per release; results recorded.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F37 — Battery-saver notification content

- **Purpose:** When background activity is reduced, silence is ambiguous.
- **Functionality:** A single low-importance notice when saver-driven reductions begin, and none when they end.
- **User Benefit:** No mystery about changed behaviour.
- **Technical Implementation:** One-shot notification with dedupe (R05-F07).
- **Dependencies:** R08-F06.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Emit-once test.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F38 — Analysis scheduling into cheap windows

- **Purpose:** Analysis is deferred by power state but not rescheduled; it simply waits for a query.
- **Functionality:** Deferred analysis is queued and run in the next affordable window (charging or screen-off idle), not on the next user-visible query.
- **User Benefit:** Analysis results stay current without costing the user's active time.
- **Technical Implementation:** Bounded deferred-analysis queue (R05-F41) drained by the scheduler.
- **Dependencies:** R05-F41, R08-F18.
- **Resource Impact:** Positive (shifted to cheap time).
- **Privacy and Security:** Queue holds subject references — bounded and cleared on stop (R06-F43).
- **Testing Requirements:** Queue-drain test; clearing test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F39 — Efficiency of the DNS cache (hit rate vs cost)

- **Purpose:** A larger cache costs memory and lookup time; the trade-off is unquantified (R06-F29 measures hit rate only).
- **Functionality:** Measure lookup cost against hit rate across cache sizes on the target profile and record the chosen size with evidence.
- **User Benefit:** Efficient caching instead of a guess.
- **Technical Implementation:** Benchmark harness over synthetic workloads; size constants documented.
- **Dependencies:** R06-F29, R07-F01.
- **Resource Impact:** Informs configuration.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded table per size.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device/benchmark).

### R08-F40 — Power metrics in diagnostics

- **Purpose:** Users asking "why is this using battery" deserve an answer inside the app.
- **Functionality:** Diagnostics shows wakeups/hour, bytes/day by component, current power level, deferred tasks and their reasons.
- **User Benefit:** Self-service answers.
- **Technical Implementation:** Reads from R08-F19/F33 and the policy state.
- **Dependencies:** R08-F19, R08-F33.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Aggregates only.
- **Testing Requirements:** Rendering test with fixed inputs.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F41 — Battery report per release

- **Purpose:** One-off measurements decay; releases change behaviour.
- **Functionality:** Per-release report: idle delta, per-1,000-query cost, wakeups, bytes, deferred-task summary.
- **User Benefit:** Efficiency is tracked over time.
- **Technical Implementation:** Template in `docs/reports/BATTERY_<version>.md`, filled from R08-F01.
- **Dependencies:** R08-F01, R08-F31.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Report exists with device and method stated.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional.

### R08-F42 — Thermal-throttle-safe notification pacing

- **Purpose:** When the device is hot, notification updates that wake the display compound the problem.
- **Functionality:** In severe thermal state, notification updates are suspended except for protection-impairing events.
- **User Benefit:** No added heat from UI churn.
- **Technical Implementation:** Thermal input to notifier rate limiting (R08-F11).
- **Dependencies:** R08-F11, R08-F05.
- **Resource Impact:** Positive.
- **Privacy and Security:** Impairment notices unaffected — asserted.
- **Testing Requirements:** Policy test at each thermal level.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F43 — Avoid redundant DNS work on repeated lookups

- **Purpose:** Clients repeat lookups for the same name within seconds; each cache hit still costs parse + match.
- **Functionality:** A short-lived negative/positive decision memo keyed by question, bypassing rule evaluation for identical repeats inside a small window.
- **User Benefit:** Lower CPU for the most common traffic pattern.
- **Technical Implementation:** Bounded memo in the loop (R06-F03 budget), invalidated on snapshot change.
- **Dependencies:** R06-F03, R07-F06.
- **Resource Impact:** Positive CPU.
- **Privacy and Security:** Memo must be invalidated on any rule or mode change — asserted.
- **Testing Requirements:** Invalidation test; verdict equality test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F44 — Bound the cost of a single query

- **Purpose:** Tail latency is also a battery cost: one 3.5 s wait keeps the radio and CPU busy.
- **Functionality:** A total per-query work budget (existing timeouts composed) that guarantees a query ends within a stated bound, with fail-closed behaviour.
- **User Benefit:** Predictable battery and latency per query.
- **Technical Implementation:** `DnsTimings` composition validated by test; breaker short-circuits known-down upstreams (R04-F03).
- **Dependencies:** R02-F11, R04-F03.
- **Resource Impact:** Positive.
- **Privacy and Security:** Fail-closed preserved.
- **Testing Requirements:** Worst-case bound test with a stalled upstream.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R08-F45 — Screen-off filtering cost profile

- **Purpose:** Most hours are screen-off; the cost profile there is what users experience overnight.
- **Functionality:** Measure per-1,000-query cost with the screen off and record it separately from screen-on.
- **User Benefit:** Honest, relevant numbers.
- **Technical Implementation:** Procedure variant of R08-F01.
- **Dependencies:** R08-F01.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded separately from screen-on figures.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional.

### R08-F46 — Power-policy test matrix in CI

- **Purpose:** Policy logic is easy to break silently during refactors.
- **Functionality:** The full (task × state) matrix runs in the core suite on every change, including the invariant that DNS-critical work is never deferred.
- **User Benefit:** Power behaviour stays correct.
- **Technical Implementation:** Matrix test already required by R08-F04; ensure it runs in the standalone harness.
- **Dependencies:** R08-F04.
- **Resource Impact:** CI only.
- **Privacy and Security:** Asserts the no-defer invariant.
- **Testing Requirements:** The matrix itself; deliberately break the policy and confirm failure.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F47 — OS battery-optimisation guidance (not circumvention)

- **Purpose:** Some OEMs kill background services; fighting the OS is both futile and dishonest.
- **Functionality:** If the service is repeatedly killed by the system, show guidance to exempt the app (user action in system settings) — never attempt to defeat Doze.
- **User Benefit:** Working protection with informed consent.
- **Technical Implementation:** Detection via repeated restarts (R04-F35) + guidance text; no forbidden APIs.
- **Dependencies:** R04-F35.
- **Resource Impact:** None.
- **Privacy and Security:** No workarounds; the user makes the decision.
- **Testing Requirements:** Guidance appears only after confirmed repeated kills.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R08-F48 — Efficiency review of periodic work intervals

- **Purpose:** Worker intervals were chosen by intuition; their cost/benefit is unmeasured.
- **Functionality:** Compare list freshness and update latency against interval cost and record the chosen intervals with evidence.
- **User Benefit:** No background work that costs more than it delivers.
- **Technical Implementation:** Measurement + recorded decision in `docs/quality/BATTERY.md`.
- **Dependencies:** R08-F01.
- **Resource Impact:** Informs configuration.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded comparison; interval change justified.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional.

### R08-F49 — Battery budget statement

- **Purpose:** The app should state a target cost rather than avoid the question.
- **Functionality:** A published target (e.g. <1% per hour under a stated workload on the reference device), with the measurement that supports it and the conditions under which it does not hold.
- **User Benefit:** A concrete expectation.
- **Technical Implementation:** Stated in `docs/quality/BATTERY.md`; only after R08-F01 produces numbers.
- **Dependencies:** R08-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Must include the conditions (DNS volume, screen state) or it is misleading.
- **Testing Requirements:** Target exists only with a recorded run behind it.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional.

### R08-F50 — Power review per release

- **Purpose:** Efficiency drifts without a review step.
- **Functionality:** Per-release checklist: battery report present, gates green, deferral windows respected, no new wakelocks/alarms.
- **User Benefit:** Efficiency survives releases.
- **Technical Implementation:** Release template entry; results recorded.
- **Dependencies:** R08-F41, R08-F20, R08-F03.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded review; no release claim without it.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 08 gate self-check

| Gate | Result |
|---|---|
| Exactly 50 unique records | ✅ R08-F01 … R08-F50 |
| Duplicate check vs R01–R07 | ✅ R01-F28 centralises constraints, R08-F04 decides *whether and how much* to run and adds thermal/saver/battery/metering. R07-F39 measures logging cost; R08-F28 decides the batching configuration. R04-F03 short-circuits failing upstreams; R08-F44 bounds total per-query work |
| Claims about today | ✅ the "0 wakelocks / 0 alarms / 0 power-saver reads" facts were measured; the round therefore proposes audits and new decisions, not removals of things that do not exist |
| Filtering never gated | ✅ F04, F10, F18, F24 each assert DNS-critical work is exempt |
| Privacy | ✅ F33/F40 counts only; F36 publishes what is *not* collected |
| Dependencies | ✅ none new |
| Resource impact | ✅ 24 items net-positive; five are measurement-only |
| Testing criteria | ✅ the policy matrix is JVM-testable; device measurements state their requirement |
| Implementation status honest | ✅ 1 Implemented (F04), 49 Proposed |
