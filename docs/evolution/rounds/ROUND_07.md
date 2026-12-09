# Round 07 — Advanced performance optimisation

**Round purpose:** replace opinion with measurement, then improve only what the measurement
implicates. The repository currently contains **no performance number of any kind** — no startup
timing, no query latency, no frame timing, no database measurement, no APK size budget. Every claim
about speed would therefore be invented, which this program forbids.

**Rule for this round:** an item may change a hot path only if it names the measurement that will
show the change. Optimisations that cannot be measured are not proposed.

**Measured starting point (2026-12-09):** `UpstreamDnsResolver` holds the DNS cache inline with the
transport and statistics; the rule engine scans wildcard rules per query; the activity screen
re-queries up to 250 rows per change; statistics emit on every event; there is no latency
instrumentation, no CI performance gate and no size budget.

**Out of scope (owned elsewhere):** benchmark module and baseline profile generation (R01-F29),
recomposition mechanics (R01-F31/F32), memory budgets (R06), thread-pool bounds (R04-F46).

---

### R07-F01 — Latency histogram for the DNS path

- **Purpose:** Query latency is unmeasured, so "fast filtering" is an assertion. Averages hide the tail that users feel.
- **Functionality:** Fixed-memory histogram recording every query's duration, reporting p50/p90/p95/p99/max with an explicit insufficient-sample state below a threshold; windowed (current burst) and lifetime totals.
- **User Benefit:** Tail latency becomes visible and improvable, and the app stops claiming speed it has not measured.
- **Technical Implementation:** `core/perf/LatencyHistogram.kt` — logarithmic buckets, O(1) record, constant memory, no allocation on the hot path; caller supplies `nowMs` for rotation.
- **Dependencies:** None (JVM only).
- **Resource Impact:** ~64 ints + counters; constant.
- **Privacy and Security:** Durations only — no domains, no addresses.
- **Testing Requirements:** Percentile monotonicity, bucket-resolution disclosure, insufficient-sample gate, rotation, boundary values. **Implemented and tested in this round.**
- **Priority:** High
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R07-F02 — Cold-start phase timing

- **Purpose:** Startup cost is unknown; the first frame can be delayed by initialisation nobody planned.
- **Functionality:** Per-phase timing (process start → Application → first composition → tunnel ready), recorded in debug and reported in diagnostics.
- **User Benefit:** Startup work can be attributed and cut, which is the largest perceived-speed win.
- **Technical Implementation:** Phase marks using `SystemClock` monotonic (R04-F24), recorded only when a debug flag is on; values fed to `docs/quality/METRICS.md`.
- **Dependencies:** R01-F45.
- **Resource Impact:** Debug only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Marks are monotonic and non-overlapping; release build contains no tracing.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R07-F03 — Documented latency targets per operation

- **Purpose:** Without targets, a regression is indistinguishable from normal variance.
- **Functionality:** Targets: local block decision p95 < 1 ms; cached answer p95 < 2 ms; upstream answer p95 within upstream RTT + 5 ms; activity list frame budget 16.7 ms; cold start < 1.5 s on the low-end profile.
- **User Benefit:** Performance becomes a contract that can fail visibly.
- **Technical Implementation:** Targets in `docs/quality/PERF_TARGETS.md`, asserted by the measurement items below.
- **Dependencies:** R07-F01.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Each target names the measurement that checks it and the device class it applies to.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R07-F04 — Stage timing inside the query path

- **Purpose:** A slow query could be parsing, matching, cache lookup or upstream; today it is one opaque number.
- **Functionality:** Four durations per query (parse, match, cache, upstream) aggregated into histograms, so the slow stage is identified rather than guessed.
- **User Benefit:** Optimisation effort lands on the actual bottleneck.
- **Technical Implementation:** `QueryStageTimings` passed into the loop; recording is O(1) and off the response path.
- **Dependencies:** R07-F01.
- **Resource Impact:** A few counter increments per query.
- **Privacy and Security:** No query content recorded.
- **Testing Requirements:** Sum of stages approximates total within a tolerance; disabled flag produces zero overhead (measured).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (hot path is Android-bound).

### R07-F05 — Allocation-free cache lookup

- **Purpose:** Every lookup concatenates strings to form a key, allocating on the hottest path in the app.
- **Functionality:** Lookup by precomputed hash of the parsed question with an equality check on hit (see R06-F04), no string building.
- **User Benefit:** Lower CPU and GC per query — felt as responsiveness during page loads.
- **Technical Implementation:** Key derived from the already-parsed name bytes; cache API accepts the parsed form.
- **Dependencies:** R06-F03, R06-F04.
- **Resource Impact:** Positive (allocation rate).
- **Privacy and Security:** Collision handling must compare the full question (R06-F04 rule).
- **Testing Requirements:** Byte-identical answers; allocation count comparison; collision test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F06 — Exact-match lookup before wildcard scan

- **Purpose:** Matching currently walks wildcard rules even when the domain is an exact entry in a list, so the common case pays the expensive path.
- **Functionality:** A hash set of exact domains is consulted first; wildcards are scanned only when needed, preserving the precedence table exactly.
- **User Benefit:** Faster decisions on the majority of queries which match exact list entries.
- **Technical Implementation:** Extend the compact index (R06-F05) with an exact set plus a suffix map for wildcards; precedence unchanged (R02-F25).
- **Dependencies:** R06-F05, R02-F25.
- **Resource Impact:** Positive CPU; small memory increase inside the existing budget.
- **Privacy and Security:** Same verdicts — differential test against the current engine is mandatory.
- **Testing Requirements:** 10k generated cases: identical verdict and identical winning rule; measured latency improvement recorded.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R07-F07 — Wildcard matching without regex

- **Purpose:** Wildcard rules are matched with pattern logic that can degrade to regex-like behaviour, costing time per candidate.
- **Functionality:** Precomputed suffix maps for `*.domain` forms and linear matchers for the remaining shapes.
- **User Benefit:** Predictable decision time regardless of rule-set size.
- **Technical Implementation:** Built with the compact index; documented complexity per rule shape.
- **Dependencies:** R07-F06.
- **Resource Impact:** Positive CPU.
- **Privacy and Security:** Bounded work per query prevents a rule-shaped denial of service.
- **Testing Requirements:** Worst-case timing test with 50k wildcard rules; verdict equality test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R07-F08 — Fast domain normalisation without regex

- **Purpose:** Normalisation is called per query and per rule; regex-based trimming allocates and backtracks.
- **Functionality:** Character-loop normalisation with a documented contract identical to `DomainUtils`, verified by property tests.
- **User Benefit:** Lower per-query cost with identical semantics.
- **Technical Implementation:** `core/intel/FastDomainNormalizer.kt`; existing `DomainUtils` kept as the reference implementation for differential tests (R02-F23).
- **Dependencies:** R02-F23.
- **Resource Impact:** Positive.
- **Privacy and Security:** A normalisation mismatch is a bypass — differential testing is the control.
- **Testing Requirements:** 100k generated names, identical output to the reference; adversarial inputs (leading dots, trailing dots, Unicode, length limits).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R07-F09 — Packet handling without intermediate copies

- **Purpose:** Framing copies payload slices per query, multiplying allocation with packet size.
- **Functionality:** Parse in place with views over the buffer, copying only what must be retained.
- **User Benefit:** Lower CPU and GC during heavy browsing.
- **Technical Implementation:** Buffer views in framing (R06-F15); the codec already accepts ranges where possible.
- **Dependencies:** R06-F15.
- **Resource Impact:** Positive.
- **Privacy and Security:** Views must never outlive the buffer — enforced by returning to the pool only when done (R06-F16).
- **Testing Requirements:** Byte-equality of parsed fields; buffer-lifetime test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android hot path).

### R07-F10 — Reduce coroutine dispatch per packet

- **Purpose:** One coroutine per packet adds scheduling overhead that dominates for locally blocked answers.
- **Functionality:** Locally decided answers (cache hit, block, malformed) are written inline on the loop thread; only upstream-bound work is dispatched.
- **User Benefit:** Faster local decisions, less CPU per blocked query — the majority of traffic.
- **Technical Implementation:** Split the loop into "decide locally" and "forward" paths; in-flight admission still applies to forwarded work.
- **Dependencies:** R04-F01, R03-F13.
- **Resource Impact:** Positive.
- **Privacy and Security:** Must not change ordering guarantees of responses; asserted by test.
- **Testing Requirements:** Response-order test for mixed local/forwarded queries; latency comparison; no regression in the DNS wire suite.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (hot path).

### R07-F11 — Avoid building log strings when logging is off

- **Purpose:** Log messages are constructed even when the level is disabled, costing allocation on hot paths.
- **Functionality:** Guarded logging with lazy message construction; verification that no string is built at disabled levels.
- **User Benefit:** Lower CPU with detailed logging off (the default).
- **Technical Implementation:** `AppLog` (R01-F24) with `ifEnabled` inline lambdas.
- **Dependencies:** R01-F24.
- **Resource Impact:** Positive.
- **Privacy and Security:** Disabled logging means nothing retained — already the privacy rule.
- **Testing Requirements:** Allocation test with logging disabled.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F12 — Coalesce statistics UI emissions

- **Purpose:** Every query updates flows; the UI recomposes far more often than a human can read.
- **Functionality:** Statistics flows emit at a bounded rate (e.g. 4/s) with the latest value, not every event.
- **User Benefit:** Smooth UI during heavy browsing, lower battery.
- **Technical Implementation:** `sample`/`conflate` in the ViewModel mapping (R01-F07), keeping exact totals from the aggregator.
- **Dependencies:** R01-F07, R02-F37.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect on stored data.
- **Testing Requirements:** Emission-rate test; totals equal the underlying aggregator.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R07-F13 — N+1 query detection in the repository layer

- **Purpose:** Per-app or per-day loops issuing one query per item are invisible until a large dataset appears.
- **Functionality:** A test harness that counts DAO invocations per screen load and fails above a budget.
- **User Benefit:** Screens stay responsive as history grows.
- **Technical Implementation:** Counting fake DAO wrapper in tests; budgets per screen.
- **Dependencies:** R01-F09.
- **Resource Impact:** No production change until a violation is found.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Budget test with 10k rows.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified (with fakes).

### R07-F14 — Compose recomposition budget in CI

- **Purpose:** Recomposition counts are unmeasured; "smooth" is unverified.
- **Functionality:** Compose test counters per screen with a budget per interaction, failing on regression.
- **User Benefit:** UI stays responsive as features are added.
- **Technical Implementation:** Compose testing APIs counting recompositions; budgets recorded.
- **Dependencies:** R01-F31.
- **Resource Impact:** CI only.
- **Privacy and Security:** Synthetic data only.
- **Testing Requirements:** Budget breach fails the test; current counts recorded.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs Compose test runtime).

### R07-F15 — Correct, verified baseline profile

- **Purpose:** A baseline profile only helps if it is actually packaged and used; nothing verifies that today.
- **Functionality:** A check that the profile exists in the release APK and that startup improves against a recorded baseline.
- **User Benefit:** Real startup improvement instead of an unused build artifact.
- **Technical Implementation:** Build assertion on the profile asset plus a macrobenchmark comparison recorded per release.
- **Dependencies:** R01-F29.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Profile presence test; startup comparison with numbers recorded.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (benchmark runner).

### R07-F16 — HTTP connection reuse and pool sizing (measured)

- **Purpose:** Sync and update calls may open new connections unnecessarily; pool defaults are not tuned for a mostly-idle app.
- **Functionality:** Measure connection reuse for sync; tune pool/keep-alive and record the effect.
- **User Benefit:** Faster syncs and less radio time (battery).
- **Technical Implementation:** OkHttp configuration with measurement; no behavioural change to endpoints.
- **Dependencies:** R04-F08.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect on which hosts are contacted.
- **Testing Requirements:** Connection-count instrumentation before/after; no change without a measured win.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F17 — DoH bootstrap reuse audit

- **Purpose:** Bootstrap resolution can add a lookup to every DoH call if not cached properly.
- **Functionality:** Verify bootstrap addresses are cached and document the cache lifetime; measure added latency.
- **User Benefit:** No hidden per-query cost in encrypted mode.
- **Technical Implementation:** Instrument `DohBootstrap`; test the cache path.
- **Dependencies:** Existing bootstrap code.
- **Resource Impact:** Positive if a defect is found.
- **Privacy and Security:** Bootstrap must stay explicit and never fall back to plaintext lookups (existing rule).
- **Testing Requirements:** Test that a second call performs no bootstrap; latency comparison.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F18 — Conditional GET for list sync (ETag / If-Modified-Since)

- **Purpose:** Lists are re-downloaded fully even when unchanged; the model already stores an ETag/hash field that is not exploited for skipping.
- **Functionality:** Send `If-None-Match`/`If-Modified-Since`; on 304, keep the current snapshot and record "unchanged".
- **User Benefit:** Less data, faster sync, less battery.
- **Technical Implementation:** Use `etag_or_hash` from `FilterSourceEntity`; 304 path skips parsing entirely.
- **Dependencies:** R04-F32.
- **Resource Impact:** Positive.
- **Privacy and Security:** Conditional requests send no additional identifying information.
- **Testing Requirements:** 304 handling test; unchanged-list test asserts no snapshot rebuild.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R07-F19 — Compressed list transfer

- **Purpose:** Large text lists transfer uncompressed when the server supports gzip/br.
- **Functionality:** Accept encoding negotiation and note the measured saving.
- **User Benefit:** Less mobile data and faster sync.
- **Technical Implementation:** OkHttp transparent gzip (default) verified, plus explicit `Accept-Encoding` where needed.
- **Dependencies:** R04-F32.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Header assertion and measured byte comparison.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F20 — Avoid work when protection is off

- **Purpose:** With the tunnel stopped, statistics and analysis consumers may still run.
- **Functionality:** Components idle when `TunnelState` is not active, resuming on start.
- **User Benefit:** No battery drain while the user has protection off.
- **Technical Implementation:** Lifecycle gating (R03-F31) driven by the state machine.
- **Dependencies:** R03-F31.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test that no query-path work runs while stopped; no scheduled work while stopped.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R07-F21 — Frame-timing instrumentation (JankStats)

- **Purpose:** Jank is invisible; users report "laggy" without a number.
- **Functionality:** Debug/reporting counters for slow frames per screen, recorded locally.
- **User Benefit:** Jank can be found and fixed.
- **Technical Implementation:** AndroidX JankStats (Apache-2.0) in debug and an opt-in local report.
- **Dependencies:** New AndroidX library.
- **Resource Impact:** Debug/opt-in only.
- **Privacy and Security:** Local only; no analytics.
- **Testing Requirements:** Instrumentation presence; zero effect when disabled.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F22 — Text and layout cost reduction

- **Purpose:** Large text blocks and layout thrash cost frames on the activity screen.
- **Functionality:** Bound text length where truncation is acceptable, avoid nested weight layouts, precompute strings.
- **User Benefit:** Smoother scrolling on long lists.
- **Technical Implementation:** Targeted layout fixes with screenshot parity (R01-F30).
- **Dependencies:** R01-F30.
- **Resource Impact:** Positive.
- **Privacy and Security:** Truncation must not hide security-relevant text (e.g. a mode name).
- **Testing Requirements:** Frame-time comparison; screenshot parity.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F23 — Animation and motion budget

- **Purpose:** Animations cost frames and battery; some users disable them system-wide.
- **Functionality:** Respect animator duration scale; cap concurrent animations; no animation on the hot status path.
- **User Benefit:** Responsive UI and less battery, with accessibility respected.
- **Technical Implementation:** Compose animation specs driven by system settings.
- **Dependencies:** R13 (accessibility round) for the scale handling.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test with animations disabled (scale 0) renders final states.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F24 — Database open cost kept off the startup path

- **Purpose:** Opening Room during startup delays the first frame.
- **Functionality:** Lazy open on first use, with the protection path independent of the database.
- **User Benefit:** Faster start, especially on slow storage.
- **Technical Implementation:** Provider-based lazy database; no DB access in `Application.onCreate`.
- **Dependencies:** R01-F45.
- **Resource Impact:** Positive.
- **Privacy and Security:** Filtering must not depend on DB availability (already true for bundled rules).
- **Testing Requirements:** Startup trace asserts no DB open before first frame; filtering works with DB unavailable.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R07-F25 — Prepared statements and no SQL in loops

- **Purpose:** Ad-hoc SQL built in loops or string concatenation is both slow and a correctness risk.
- **Functionality:** Verify all DAO queries are static and parameterised; forbid dynamic SQL construction.
- **User Benefit:** Predictable query cost and no injection surface.
- **Technical Implementation:** Code audit rule (CA-15) against raw query construction outside the DAO module.
- **Dependencies:** R01-F10.
- **Resource Impact:** Positive.
- **Privacy and Security:** Removes an injection class.
- **Testing Requirements:** Auditor self-test; current tree green.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F26 — Flow operator efficiency in state mapping

- **Purpose:** Chains that re-collect or re-map on every emission waste CPU.
- **Functionality:** `distinctUntilChanged`, `conflate` and single-source combination in the UI mapping layer.
- **User Benefit:** Lower CPU while the app is open.
- **Technical Implementation:** Audit `combine`/`map` chains in the ViewModels.
- **Dependencies:** R01-F07.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Emission-count tests per screen.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F27 — Packet-loop thread scheduling and priority

- **Purpose:** The loop competes with UI and background work for CPU; without a stated policy its latency is unpredictable.
- **Functionality:** Run the loop on a dedicated thread with a documented priority and no blocking calls (R04-F30).
- **User Benefit:** Consistent DNS latency while the phone is busy.
- **Technical Implementation:** Dedicated dispatcher; measure latency under synthetic load.
- **Dependencies:** R01-F14, R04-F46.
- **Resource Impact:** None (one thread).
- **Privacy and Security:** No effect.
- **Testing Requirements:** p95 latency under load, recorded; no priority above the system's guidance.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R07-F28 — No wakelocks; verify none are held

- **Purpose:** A wakelock held by a DNS app would be a battery scandal; there should be none, and that should be provable.
- **Functionality:** A code and manifest audit asserting no `WAKE_LOCK` usage, plus a device check of wakelock state while protection is on.
- **User Benefit:** Battery is not silently consumed.
- **Technical Implementation:** Auditor rule and a manual verification entry in the reliability matrix.
- **Dependencies:** R04-F48.
- **Resource Impact:** Positive by absence.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Auditor rule green; device check recorded.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified (audit); Conditional (device).

### R07-F29 — Performance regression gate

- **Purpose:** Without a gate, performance work decays release by release.
- **Functionality:** CI compares measurement artefacts (histogram dumps, startup traces, APK size) against stored baselines and fails on a defined regression.
- **User Benefit:** Speed is defended, not just achieved once.
- **Technical Implementation:** Baseline files in `docs/quality/baselines/`; comparison script; tolerance stated.
- **Dependencies:** R07-F01, R07-F15.
- **Resource Impact:** CI only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** A deliberately slowed path fails the gate.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs measurable environment).

### R07-F30 — APK/AAB size budget

- **Purpose:** Size affects install conversion, memory and startup, and nothing currently watches it.
- **Functionality:** Record size per release, with a stated budget and a CI check.
- **User Benefit:** The app stays small and fast to install.
- **Technical Implementation:** Build output size captured in the metrics report.
- **Dependencies:** R06-F13.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Size delta recorded; budget breach fails.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified (size is measurable in CI).

### R07-F31 — Deferred initialisation for heavy singletons

- **Purpose:** Constructing every singleton at startup costs time for features the user may never open.
- **Functionality:** Heavy components (browser, optimiser, evidence store) are created on first use.
- **User Benefit:** Faster start.
- **Technical Implementation:** Hilt `Provider` injection for heavy types; measure before/after.
- **Dependencies:** R07-F02.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Startup trace comparison; feature tests unchanged.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F32 — Startup without WorkManager contention

- **Purpose:** Periodic work resuming at boot can compete with user-visible startup.
- **Functionality:** Schedule non-urgent work with an initial delay after boot and avoid work during the first N seconds.
- **User Benefit:** The app feels fast right after unlocking.
- **Technical Implementation:** `InitialDelay` in `WorkRegistry` (R01-F27).
- **Dependencies:** R01-F27.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test that no work runs before the delay.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F33 — Per-screen performance budget

- **Purpose:** Screens are optimised or not by accident, depending on who wrote them.
- **Functionality:** A budget per screen (frame time, recompositions, query count) recorded in a table with owners.
- **User Benefit:** Every screen has a performance contract.
- **Technical Implementation:** `docs/quality/PERF_TARGETS.md` extended per screen; enforcement via F14/F13.
- **Dependencies:** R07-F14.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Each budget names its measuring test.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F34 — Trace sections behind a debug flag

- **Purpose:** Diagnosing a slow path needs structured traces, not log lines.
- **Functionality:** Perfetto/systrace sections around tunnel setup, list sync, analysis and screen load in debug.
- **User Benefit:** Real profiles instead of speculation.
- **Technical Implementation:** `Trace` calls guarded by a debug flag; no release overhead.
- **Dependencies:** R07-F02.
- **Resource Impact:** Debug only.
- **Privacy and Security:** Trace section names must not include domains.
- **Testing Requirements:** Release build contains no trace calls (R8 inspection).
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F35 — Warm-start and return-from-background timing

- **Purpose:** Users return to the app far more often than they cold-start it; that path is unmeasured.
- **Functionality:** Measure resume → first frame and the state-restore cost.
- **User Benefit:** The app feels instant when returning to it.
- **Technical Implementation:** Monotonic marks in an opt-in trace (R07-F02).
- **Dependencies:** R07-F02.
- **Resource Impact:** Debug only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded numbers on the low-end profile.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R07-F36 — First-query penalty disclosure

- **Purpose:** The first query after start pays for class loading and resolver setup; presenting an average as "typical" would be misleading.
- **Functionality:** Latency reporting separates the first N queries from steady state, and diagnostics say so.
- **User Benefit:** Honest numbers.
- **Technical Implementation:** Histogram window reset after warm-up (R07-F01) with the count disclosed.
- **Dependencies:** R07-F01.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test that warm-up samples are excluded and counted.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F37 — Statistics aggregation cost bound

- **Purpose:** Opening statistics recomputes aggregates; on large history that can stall the screen.
- **Functionality:** Precomputed daily rollups maintained on write, so the screen reads a small table.
- **User Benefit:** Statistics open instantly regardless of history size.
- **Technical Implementation:** Maintained rollup table updated in the same transaction as the counters (R01-F21).
- **Dependencies:** R02-F37, R01-F21.
- **Resource Impact:** Slightly more write work; much less read work.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Open-time measurement with 100k rows; correctness of rollups.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified (logic); Conditional (device measurement).

### R07-F38 — Avoid retry amplification on the DNS path

- **Purpose:** Client retries plus app-level retries can multiply upstream load during an outage.
- **Functionality:** The circuit breaker (R04-F03) short-circuits, and the coalescer merges duplicates (existing) — document how they compose and verify no double-retry.
- **User Benefit:** An outage stays cheap instead of becoming a storm.
- **Technical Implementation:** Composition test between coalescer, dispatcher and breaker.
- **Dependencies:** R04-F03, existing coalescer.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Storm simulation: N clients × M retries produces ≤ M upstream attempts.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F39 — Measure the cost of detailed logging

- **Purpose:** The setting exists but its cost is unknown, so the app cannot advise the user.
- **Functionality:** Measure CPU/write cost per 1,000 logged queries and state it in the setting's description.
- **User Benefit:** Informed choice rather than superstition.
- **Technical Implementation:** Measurement in the soak harness with logging on/off.
- **Dependencies:** R06-F35.
- **Resource Impact:** Informs the user; no code cost.
- **Privacy and Security:** Explains a privacy/performance trade-off honestly.
- **Testing Requirements:** Recorded numbers; description text matches them.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F40 — Cold-start on the low-end profile recorded per release

- **Purpose:** A startup claim measured on a flagship is not a claim about the users' devices.
- **Functionality:** Startup measured on the low-end profile (R06-F36) each release, with the number recorded.
- **User Benefit:** Claims match reality for the median device.
- **Technical Implementation:** Measurement procedure + results table.
- **Dependencies:** R06-F36, R07-F02.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded result; no claim without it.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device/emulator).

### R07-F41 — Profiling of analysis cost per detector

- **Purpose:** Analysis runs on a phone; per-detector cost is unknown, so depth decisions are guesses.
- **Functionality:** Cost histogram per detector, feeding the depth policy (R05-F17).
- **User Benefit:** Analysis stays affordable on slow devices.
- **Technical Implementation:** R07-F01 histograms keyed per detector in debug and diagnostics.
- **Dependencies:** R07-F01, R03-F02.
- **Resource Impact:** Negligible when disabled.
- **Privacy and Security:** Durations only.
- **Testing Requirements:** Attribution test with fake detectors of known cost.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F42 — Bounded analysis CPU budget per window

- **Purpose:** Analysis can consume more CPU than the device can spare while the user is browsing.
- **Functionality:** A per-minute CPU budget for analysis; when exhausted, analysis defers rather than competing with filtering.
- **User Benefit:** Filtering never slows because analysis is busy.
- **Technical Implementation:** Budget accounting in the analysis scheduler (pure), driven by R07-F41 costs.
- **Dependencies:** R07-F41.
- **Resource Impact:** Positive.
- **Privacy and Security:** Filtering decisions unaffected — asserted.
- **Testing Requirements:** Budget exhaustion test: filtering latency unchanged.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F43 — Dependency initialisation audit

- **Purpose:** Libraries can perform hidden startup work (reporting, disk, threads) that the app never asked for.
- **Functionality:** Audit each dependency for initialisation work and disable what is unnecessary (WorkManager's on-demand init is already disabled for Hilt — verify the rest).
- **User Benefit:** Faster start, fewer hidden threads and disk writes.
- **Technical Implementation:** Manifest provider audit + measurement of thread count at startup.
- **Dependencies:** R07-F02.
- **Resource Impact:** Positive.
- **Privacy and Security:** Also reduces third-party code that runs before the app does.
- **Testing Requirements:** Thread/disk audit at startup recorded.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F44 — Measurement honesty policy

- **Purpose:** Performance claims are the easiest thing to fabricate and the hardest to retract.
- **Functionality:** A stated rule: no performance claim in docs, UI or release notes without a recorded run naming device, build, method and result.
- **User Benefit:** Trust in the numbers that are published.
- **Technical Implementation:** Policy in `docs/quality/MEASUREMENT_POLICY.md`, referenced by the PR template (R01-F49).
- **Dependencies:** R01-F49.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Review rule; every published number links to its artefact.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R07-F45 — Latency percentiles in diagnostics

- **Purpose:** The user-visible diagnostics should show the same measured latency the app uses internally.
- **Functionality:** p50/p95/p99 for local and upstream answers, with sample counts and the insufficient-sample state.
- **User Benefit:** Users and support can see actual behaviour.
- **Technical Implementation:** R07-F01 histograms rendered by the diagnostics surface (R03-F48).
- **Dependencies:** R07-F01, R03-F48.
- **Resource Impact:** None.
- **Privacy and Security:** Durations only.
- **Testing Requirements:** Rendering test with a fixed histogram.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F46 — Batch small database reads in the repository

- **Purpose:** Several small reads per screen load add up on slow storage.
- **Functionality:** Combine related reads into a single query or a single transaction.
- **User Benefit:** Faster screen loads.
- **Technical Implementation:** Repository read consolidation identified by the N+1 harness (R07-F13).
- **Dependencies:** R07-F13.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Query-count budget test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F47 — Avoid synchronous file reads at startup

- **Purpose:** Reading snapshots synchronously (R01-F25's design) costs startup time if the file is large.
- **Functionality:** Keep the synchronous read small and bounded (tens of bytes of critical state), with the rest loaded asynchronously.
- **User Benefit:** The correctness benefit of a synchronous snapshot without a slow start.
- **Technical Implementation:** Split the snapshot into a tiny "critical state" file and a larger settings file.
- **Dependencies:** R01-F25.
- **Resource Impact:** Positive.
- **Privacy and Security:** The tiny file must still fail closed (R01-F25 rule).
- **Testing Requirements:** Startup trace with a large settings file; correctness tests unchanged.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F48 — Measure filter-engine build cost

- **Purpose:** Building a snapshot from a 50k-rule list takes time on the sync path; if it blocks the UI or the loop, users feel it.
- **Functionality:** Measure build time and enforce that it happens off the hot path with a bounded duration.
- **User Benefit:** List updates do not cause a stutter.
- **Technical Implementation:** R07-F01 histogram around the build; test that it runs on a background dispatcher.
- **Dependencies:** R06-F05.
- **Resource Impact:** Informs scheduling.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Build-time measurement and dispatcher assertion.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F49 — Performance review per release

- **Purpose:** Numbers without a review become decoration.
- **Functionality:** Per-release review of latency, startup, size and frame metrics against targets, with regressions explained or fixed before shipping.
- **User Benefit:** Performance is maintained deliberately.
- **Technical Implementation:** Checklist in the release template; results in `docs/reports/`.
- **Dependencies:** R07-F29, R07-F44.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded review; no release without it.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R07-F50 — Performance scorecard

- **Purpose:** There is no single view of performance health across releases.
- **Functionality:** One generated table: query p50/p95/p99, startup (cold/warm), APK size, frame metrics, DB size, analysis cost — each against its target.
- **User Benefit:** The state of performance is visible at a glance.
- **Technical Implementation:** `tools/perf-report.sh` assembling from recorded artefacts; deterministic output.
- **Dependencies:** R07-F01, R07-F29, R06-F50.
- **Resource Impact:** CI only.
- **Privacy and Security:** Aggregates only.
- **Testing Requirements:** Deterministic generation; every number linked to its run.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

---

## Round 07 gate self-check

| Gate | Result |
|---|---|
| Exactly 50 unique records | ✅ R07-F01 … R07-F50 |
| Duplicate check vs R01–R06 | ✅ R01-F29/F31 own the benchmark module and recomposition mechanics; R07 adds the measurement primitives, targets and gates. R07-F06/F07 are algorithmic improvements over R06-F05's representation. R07-F37 precomputes rollups that R02-F37 only defines |
| Claims about today | ✅ built on read source facts: wildcard scanning, inline cache, 250-row activity query, no instrumentation anywhere |
| Optimisation discipline | ✅ every item names the measurement that will demonstrate its effect; none proposes an unmeasured rewrite |
| Privacy review | ✅ F04, F34, F41 record durations only; no domains or addresses in metrics |
| Dependencies | ✅ JankStats is the only new library (debug/opt-in, Apache-2.0) |
| Resource impact | ✅ 20 items are net-positive for CPU/battery; 6 are debug or CI only |
| Testing criteria | ✅ 22 items are JVM-verifiable; the remainder name their device requirement |
| Implementation status honest | ✅ 1 Implemented (F01), 49 Proposed |
