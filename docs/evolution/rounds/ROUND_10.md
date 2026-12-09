# Round 10 — Observability and self-diagnostics

**Round purpose:** make the app able to explain itself — to its user and to whoever supports them —
without turning the explanation into a new privacy leak. A DNS-filtering VPN holds data that most
apps never see, so diagnostics are the easiest place in this codebase to accidentally undo the
product's central promise.

**Measured starting point (2026-12-09):**

- There is **no** support bundle, no structured event log, no redaction policy, no health snapshot,
  no crash breadcrumbs, no counter registry and no on-device self-test. A user who reports a problem
  can be asked for a screenshot and nothing more.
- `core/dns/DnsFailureDiagnostics.kt` is the only observability code: it maps throwables to six
  categories and builds a human sentence. It is good, and it is the model this round generalises.
- There are exactly **four** `android.util.Log` call sites:
  `AdShieldVpnService.kt:479` (`Log.w("AdShieldVpn", "DNS path error for ${query.questionDomain}; …")`),
  `BootCompletedReceiver.kt:48` and `:55`, plus the Conscrypt logging level in
  `AdShieldApplication.kt:28`. The service one writes the **raw queried domain** into logcat
  alongside a throwable — the precise thing the product exists to keep private. This round treats
  that as a defect to fix, not a style issue.
- No analytics, telemetry or crash-reporting SDK is present in `app/build.gradle.kts` (grep for
  firebase/crashlytics/sentry/analytics/telemetry returns nothing). That property is treated as a
  requirement to keep, and is recorded as an explicit decision below rather than left implicit.

**Already owned elsewhere:** DNS failure categories (existing), memory diagnostics card in
`OptimizerScreen`, latency histogram (R07-F01, FX-07), storage accounting (R09-F01), audit/honesty
rules (R07 measurement policy, R09-F50). This round adds **what is recorded, how it is redacted, what
may leave the device, and how the app says "I do not know"**.

---

### R10-F01 — Support-bundle planner with a byte budget and redaction

- **Purpose:** Support needs some state to help, but an ad-hoc "send us your logs" request is how private data leaves devices.
- **Functionality:** Given candidate items (build info, counters, error digest, settings, query samples, evidence, memory snapshot) and a policy (byte cap, whether user data may be included at all), produce an explicit plan: included items with the redaction each needs, excluded items with the reason, total bytes, and whether the bundle is complete.
- **User Benefit:** A user can share something useful without guessing what is inside it.
- **Technical Implementation:** `core/diagnostics/SupportBundlePlanner.kt` (pure, deterministic); no raw domain can ever appear because user-data items are only ever included with a non-`NONE` redaction, and security-relevant items require an explicit policy opt-in.
- **Dependencies:** R09-F01 (sizes), existing DNS failure diagnostics.
- **Resource Impact:** Planning is arithmetic over a handful of items; the export itself is capped by policy.
- **Privacy and Security:** The planner is the enforcement point: it refuses to include security-relevant evidence by default, refuses raw domains unconditionally, and reports a shortfall instead of silently trimming required context.
- **Testing Requirements:** No-user-data-by-default test, no-raw-domain property, budget test, determinism test, missing-required-item test. **Implemented and tested in this round.**
- **Priority:** Critical
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R10-F02 — Remove raw query domains from logcat

- **Purpose:** `AdShieldVpnService` currently logs the domain it just failed to resolve, which is the one datum the product promises to keep private.
- **Functionality:** Failure logging records the failure class and a stable error key, never the question name; the user-facing message keeps the existing category-based guidance.
- **User Benefit:** A support or adb capture of the app no longer contains browsing history.
- **Technical Implementation:** Replace the two interpolations at the log call with `DnsFailureDiagnostics.categorize(t).name`; keep the thrown type only as `javaClass.simpleName`.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Direct removal of a privacy defect, verifiable by grep in CI.
- **Testing Requirements:** Unit test on the formatting helper proves a supplied domain never appears; a CI grep asserts no `questionDomain` in a log call.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F03 — Typed event schema instead of free-text logging

- **Purpose:** Free-text logs cannot be aggregated, bounded, or proven free of private data.
- **Functionality:** Events are `(code, severity, counters)` tuples with a closed code enum; no string interpolation of user data is possible by construction.
- **User Benefit:** Diagnostics become consistent and safe rather than depending on each call site's care.
- **Technical Implementation:** `core/diagnostics/EventCode.kt` enum + `Event` data class; the log sink accepts only `Event`.
- **Dependencies:** R10-F02.
- **Resource Impact:** Positive — fixed-size records, no formatting allocations.
- **Privacy and Security:** Closed schema means an accidental domain cannot be smuggled in a message string.
- **Testing Requirements:** Enum exhaustiveness test; serialisation round-trip; a test asserting the sink has no `String` message overload.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F04 — Per-install salted domain hashing

- **Purpose:** Support sometimes genuinely needs to see *which* domains failed, and a plain copy is unacceptable.
- **Functionality:** Domains are reduced to a short hash with a salt generated per install and stored locally; the salt never leaves the device, and the same input yields the same code within one install.
- **User Benefit:** Reproducible reports without handing over browsing history.
- **Technical Implementation:** `core/diagnostics/DomainFingerprint.kt` using a documented keyed hash; salt rotation documented and versioned in the bundle header.
- **Dependencies:** R10-F01.
- **Resource Impact:** One hash per included domain, bounded by the bundle budget.
- **Privacy and Security:** An 8-hex-character fingerprint of a salted hash resists dictionary recovery for common domains only partially — the honest limitation is stated in the bundle and the docs.
- **Testing Requirements:** Same domain → same fingerprint within a salt; different salt → different fingerprint; output length fixed; no plaintext substring present.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F05 — Deduplicated error digest

- **Purpose:** One recurring failure produces hundreds of identical log lines and hides the second problem.
- **Functionality:** Errors are grouped by `(code, errorClass)` with first/last seen timestamps and a count; the digest is bounded to the top N by count.
- **User Benefit:** Support sees the shape of the problem, not a wall of repetition.
- **Technical Implementation:** `core/diagnostics/ErrorDigest.kt`, bounded map with eviction of the least-recently-seen group.
- **Dependencies:** R10-F03.
- **Resource Impact:** Fixed maximum number of groups.
- **Privacy and Security:** Groups hold codes and class names only.
- **Testing Requirements:** Grouping, counting, ordering, bounded growth, eviction, determinism.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F06 — One-screen health snapshot

- **Purpose:** Diagnosing "the internet is broken" currently means visiting four screens and guessing.
- **Functionality:** A single snapshot states VPN state, DNS path in use, rule counts, last successful query, storage pressure and last worker outcome — each with `known` / `unknown`, never a fabricated zero.
- **User Benefit:** The user can see which layer is failing before asking for help.
- **Technical Implementation:** `core/diagnostics/HealthSnapshot.kt` pure model populated by the service/repository; UI renders it read-only.
- **Dependencies:** FX-03, FX-08, R09-F01.
- **Resource Impact:** Snapshot assembled on demand only.
- **Privacy and Security:** Counts and states only; no hostnames, no per-app detail.
- **Testing Requirements:** Unknown-vs-zero distinction; every field has a source; snapshot is immutable.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F07 — Monotonic clock for durations, wall clock for display

- **Purpose:** Durations computed from wall clock jump when the user travels or the network corrects time.
- **Functionality:** Diagnostics durations use a monotonic source; wall-clock timestamps are labelled as display values and never subtracted.
- **User Benefit:** Latency and uptime figures stop being occasionally absurd.
- **Technical Implementation:** A `Clock` abstraction injected into diagnostics; durations come from `elapsedRealtime`-equivalent, timestamps from wall clock.
- **Dependencies:** FX-07.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** A clock that jumps backwards produces no negative duration; a monotonic-only flow never reads wall clock.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F08 — Namespaced, bounded counter registry

- **Purpose:** Ad-hoc counters accrete and eventually carry unbounded cardinality (one per domain, per app).
- **Functionality:** Counters are declared statically with namespace and unit; the registry rejects undeclared names, so cardinality is fixed at compile time.
- **User Benefit:** Diagnostics stay small and comparable across versions.
- **Technical Implementation:** `core/diagnostics/Counters.kt` backed by a `LongArray` indexed by enum ordinal.
- **Dependencies:** R10-F03.
- **Resource Impact:** Constant memory, no allocation per increment.
- **Privacy and Security:** No key can encode user data because keys are enum constants.
- **Testing Requirements:** Undeclared name cannot be recorded; increment/reset; snapshot ordering stable.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F09 — Bounded ring buffer for recent events

- **Purpose:** Diagnostics storage must not become the growth problem that round 09 just fixed for the query log.
- **Functionality:** A fixed-capacity ring keeps the most recent events; the oldest is overwritten, and the count of dropped events is itself reported.
- **User Benefit:** No surprise storage growth from diagnostics.
- **Technical Implementation:** `core/diagnostics/EventRing.kt`, capacity by policy, drops counted.
- **Dependencies:** R10-F03.
- **Resource Impact:** Fixed and small.
- **Privacy and Security:** Bounded retention limits exposure if the buffer is ever captured.
- **Testing Requirements:** Overflow keeps newest; drop count accurate; capacity zero handled; iteration order oldest→newest.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F10 — Crash breadcrumbs without stack traces in exports

- **Purpose:** Stack traces contain file paths, class names and sometimes interpolated data.
- **Functionality:** A crash leaves a breadcrumb of the last N event codes and the exception class name; the export carries the breadcrumb, never the trace.
- **User Benefit:** Crashes become diagnosable without shipping internals.
- **Technical Implementation:** Uncaught-exception handler writes the breadcrumb to a bounded file, then defers to the platform handler.
- **Dependencies:** R10-F09.
- **Resource Impact:** One small file per crash, rotated.
- **Privacy and Security:** Class names only; no messages, no paths.
- **Testing Requirements:** Breadcrumb ordering; handler rethrows/delegates; rotation cap.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs device verification; no device here)

### R10-F11 — Crash-loop detection and gentle quarantine

- **Purpose:** A crash on every start leaves the user with an app that cannot be opened or explained.
- **Functionality:** Start attempts are counted in a small window; after three consecutive failures the app starts in a reduced mode with filtering off and a plain-language notice, plus a one-tap "send a report" path.
- **User Benefit:** A recoverable failure instead of an unusable app.
- **Technical Implementation:** Start-attempt record in DataStore; `RestoreDecision` (FX-04) consults it before auto-starting the tunnel.
- **Dependencies:** FX-04, R10-F10.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Reduced mode must fail open honestly: the UI must state that protection is off.
- **Testing Requirements:** Counter reset on clean start; quarantine after threshold; reduced mode never silently enables the tunnel.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device verification needed)

### R10-F12 — Startup phase timeline

- **Purpose:** "Slow start" is currently unactionable because no phase is timed.
- **Functionality:** Records duration for application init, DI graph, database open, rule load, tunnel establishment; reports total and the slowest phase.
- **User Benefit:** A user-visible, honest answer to "why does it take five seconds".
- **Technical Implementation:** `core/diagnostics/StartupTimeline.kt`, marks recorded once per process; reuses FX-07-style percentiles for repeat runs.
- **Dependencies:** FX-07.
- **Resource Impact:** A handful of timestamps per start.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Phase ordering; missing mark reported as unknown; total equals sum within tolerance.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F13 — DNS failure histogram by category

- **Purpose:** The existing diagnostics describe one failure; nobody can see whether timeouts or TLS errors dominate.
- **Functionality:** Counts failures per category over a rolling window and shows the leading category with its share.
- **User Benefit:** Turns a vague "DNS keeps failing" into a specific, fixable complaint.
- **Technical Implementation:** Counter registry (R10-F08) keyed by `DnsFailureDiagnostics.Category`.
- **Dependencies:** R10-F08.
- **Resource Impact:** Fixed size array.
- **Privacy and Security:** Categories only.
- **Testing Requirements:** Distribution sums to total; empty window reports unknown, not 0%.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F14 — Upstream health summary

- **Purpose:** With several resolvers configured, the user cannot tell which one is failing.
- **Functionality:** Per-upstream state (closed/open/half-open), recent failure count and last success age, labelled by configured resolver name rather than internal object identity.
- **User Benefit:** The obvious action — switch resolver — becomes discoverable.
- **Technical Implementation:** Reads FX-05 state through a read-only view; no new state.
- **Dependencies:** FX-05.
- **Resource Impact:** Read-only projection.
- **Privacy and Security:** Resolver names are user-chosen configuration, not browsing data.
- **Testing Requirements:** Unseen upstream reported as unknown; state mapping exact; no mutation of breaker state from a read.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F15 — Sampled rule-decision trace

- **Purpose:** "Why was this blocked?" is answerable today only by re-deriving the rule set.
- **Functionality:** For a small sample of queries, records the deciding rule id, the match kind (exact/wildcard/custom) and the precedence branch — never the domain.
- **User Benefit:** Wrong blocks become explainable and fixable.
- **Technical Implementation:** Decision hook returns a compact trace struct; sampling rate bounded and off by default.
- **Dependencies:** Filter rule engine, R10-F04.
- **Resource Impact:** Bounded sample buffer; disabled by default keeps cost at zero.
- **Privacy and Security:** Rule ids are content hashes; the domain is never stored, so a trace cannot be turned into a browsing log.
- **Testing Requirements:** Sample cap; no-domain property; precedence branch matches engine behaviour for known fixtures.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F16 — Cache hit/miss accounting

- **Purpose:** The DNS cache (`LruCache(1024)`, count-only) has no observable effectiveness.
- **Functionality:** Hit, miss, eviction counters and a derived hit ratio over a window.
- **User Benefit:** Cache tuning stops being guesswork and, if ineffective, the cache can be justified or removed.
- **Technical Implementation:** Counter registry at the existing lookup point.
- **Dependencies:** R10-F08.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Counts only.
- **Testing Requirements:** Ratio arithmetic; zero-lookups reports unknown; counters monotonic.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F17 — Worker run history

- **Purpose:** Background work is invisible; a worker that never runs looks identical to one that runs and no-ops.
- **Functionality:** Keeps the last N runs per worker: outcome, duration bucket, deferral reason (from FX-08), and next scheduled time.
- **User Benefit:** "Updates stopped" becomes diagnosable without a debugger.
- **Technical Implementation:** Bounded per-worker ring in `core/diagnostics/WorkerHistory.kt`.
- **Dependencies:** FX-08, R10-F09.
- **Resource Impact:** Fixed maximum.
- **Privacy and Security:** No payloads recorded.
- **Testing Requirements:** Ring bounds; deferral reason mapping; outcome enum exhaustiveness.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F18 — Network-change event log

- **Purpose:** Reconnects and network switches are the most common correlate of "it broke", and nothing records them.
- **Functionality:** Records transport type, metered flag, validated state and timestamp on each change, in a bounded ring.
- **User Benefit:** A support conversation can start from "it broke when I left Wi-Fi".
- **Technical Implementation:** `ConnectivityManager` callback writes typed events (R10-F03).
- **Dependencies:** R10-F03.
- **Resource Impact:** Bounded ring.
- **Privacy and Security:** Transport class only; **no SSID, no BSSID, no IP address** — asserted by test.
- **Testing Requirements:** No-SSID property; bounded growth; ordering.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (callback needs device)

### R10-F19 — Local settings change trail

- **Purpose:** After a puzzling behaviour change, neither user nor support can tell which setting moved.
- **Functionality:** Records setting key, old→new bucket and timestamp locally; values that are free text are recorded as "changed", not as their contents.
- **User Benefit:** Explains behaviour changes without exposing entered text.
- **Technical Implementation:** Append during settings writes into the diagnostics ring.
- **Dependencies:** R10-F09.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Custom resolver hostnames and excluded-app lists are recorded as counts, never values.
- **Testing Requirements:** Free-text values never appear; bounded growth; key names stable.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F20 — Battery and thermal context on background events

- **Purpose:** A deferred job with no recorded reason looks like a bug.
- **Functionality:** Each background event carries the battery percent bucket, charging flag, saver flag and thermal bucket that FX-08 used.
- **User Benefit:** Deferrals explain themselves later.
- **Technical Implementation:** Reuse FX-08's `Device` snapshot; bucket values to protect precision.
- **Dependencies:** FX-08.
- **Resource Impact:** None beyond existing reads.
- **Privacy and Security:** Bucketed values only.
- **Testing Requirements:** Bucket boundaries; no raw percent in export; consistency with the decision recorded.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F21 — Budgeted export with progress and cancellation

- **Purpose:** A bundle that grows without limit will eventually fail mid-write on a full device.
- **Functionality:** Export honours the planner's byte cap, writes to app-private storage first, streams to the share intent, and can be cancelled without leaving a partial file.
- **User Benefit:** No half-written files, no silent truncation.
- **Technical Implementation:** Streaming writer with a running byte count and a temp-then-rename commit.
- **Dependencies:** R10-F01.
- **Resource Impact:** Peak memory independent of bundle size.
- **Privacy and Security:** Temporary file deleted on cancellation and on failure.
- **Testing Requirements:** Cap respected; cancellation removes temp; progress monotonic.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F22 — On-device self-test

- **Purpose:** Most "it doesn't work" reports can be narrowed by four checks the app can run itself.
- **Functionality:** Runs tunnel presence, DNS resolution through the configured upstream, rule-set load, and storage-write checks; reports pass/fail/skip per check with one sentence of advice.
- **User Benefit:** The user gets a verdict before opening a support thread.
- **Technical Implementation:** `core/diagnostics/SelfTest.kt` orchestrates existing components; each check returns a typed result, never throws.
- **Dependencies:** FX-05, FX-06, R09-F01.
- **Resource Impact:** Runs only on user request; each check independently timed out.
- **Privacy and Security:** Resolution check uses a fixed documentation domain, not a user domain.
- **Testing Requirements:** Each check's failure path; overall verdict aggregation; a throwing check becomes FAIL, not a crash.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (two checks need a device)

### R10-F23 — Mandatory bundle preview

- **Purpose:** Sharing a file the user has not seen is a consent problem.
- **Functionality:** The exact content that will be shared is rendered first, itemised by section, with byte sizes and the redaction applied.
- **User Benefit:** Informed consent, in the literal sense.
- **Technical Implementation:** Render the same plan the exporter consumes, so preview and export cannot diverge.
- **Dependencies:** R10-F01, R10-F21.
- **Resource Impact:** None.
- **Privacy and Security:** Preview is generated from the plan, not a parallel description.
- **Testing Requirements:** Preview sections equal export sections; excluded items are listed too.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F24 — No automatic upload, ever

- **Purpose:** A VPN with silent telemetry is indistinguishable from spyware, whatever its privacy policy says.
- **Functionality:** The only outbound path for diagnostics is the platform share sheet, initiated by a user tap; there is no endpoint, no retry queue and no background send.
- **User Benefit:** A verifiable promise rather than a slogan.
- **Technical Implementation:** No network code in the diagnostics package; a CI grep forbids HTTP clients there.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Removes an entire class of exfiltration risk.
- **Testing Requirements:** Grep-based CI check; architecture test asserting the package has no OkHttp dependency.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F25 — No raw domains on diagnostics screens

- **Purpose:** A screenshot is the most common way users share state, and a screenshot of a diagnostics screen showing raw domains is a leak that no redaction policy can undo.
- **Functionality:** Diagnostics surfaces show categories, counts and fingerprints only; raw domains remain visible solely in the query log, where the user expects them.
- **User Benefit:** Screenshots stay safe by default.
- **Technical Implementation:** Separate view model for diagnostics that has no access to raw log rows.
- **Dependencies:** R10-F01, R10-F04.
- **Resource Impact:** None.
- **Privacy and Security:** Prevents the accidental-leak path that survives every export control.
- **Testing Requirements:** Diagnostics view-model API exposes no raw domain type; UI snapshot test on fixture data.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified
### R10-F26 — Separate retention class for diagnostics

- **Purpose:** Diagnostics should expire on their own schedule, not be dragged along by the query-log retention setting.
- **Functionality:** Diagnostics have a fixed short retention (default 24 h of events, 7 days of digests) that the query-log setting neither lengthens nor shortens.
- **User Benefit:** Turning the log retention up does not silently multiply diagnostic exposure.
- **Technical Implementation:** A `diagnostics` store class in the FX-09 planner policy, with its own cap and no protected floor.
- **Dependencies:** FX-09.
- **Resource Impact:** Bounded by policy.
- **Privacy and Security:** Independence is the point: a privacy-minded setting change cannot be undermined by diagnostics.
- **Testing Requirements:** Changing log retention leaves diagnostics retention unchanged; diagnostics class is volatile in the planner.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F27 — Schema-versioned structured export

- **Purpose:** A human-readable bundle that changes shape every release is unparseable by support tooling.
- **Functionality:** Export is JSON with an explicit `schemaVersion`, a documented field set, and unknown-field tolerance on read.
- **User Benefit:** Reports stay useful across app versions.
- **Technical Implementation:** Serialisation at the export boundary only; runtime models stay typed.
- **Dependencies:** R10-F03.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Schema documents exactly which fields may exist — an audit surface.
- **Testing Requirements:** Round-trip; version rejection of unknown major; field-set snapshot test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F28 — Plain-language summary alongside the JSON

- **Purpose:** Support engineers read JSON; users read sentences.
- **Functionality:** The export opens with a short summary: what state the app is in, what failed most often, and what to try next.
- **User Benefit:** Understanding without a parser.
- **Technical Implementation:** Generated from the same plan and digest; no separate truth.
- **Dependencies:** R10-F23.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Inherits the redaction of its inputs.
- **Testing Requirements:** Summary mentions nothing absent from the structured body; empty state yields an honest sentence.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F29 — Units and naming discipline for metrics

- **Purpose:** A counter called `latency` with no unit is worse than no counter: it invites confident wrong conclusions.
- **Functionality:** Every metric declares unit (`ms`, `bytes`, `count`) and aggregation (`sum`, `max`, `histogram`); a missing declaration fails compilation.
- **User Benefit:** Numbers in a report mean what they say.
- **Technical Implementation:** Enum-carried metadata; renderer prints units.
- **Dependencies:** R10-F08.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every declared counter has a unit; rendering includes it.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F30 — Last-known-good markers per subsystem

- **Purpose:** "When did this last work?" is the most useful question in a support conversation and currently unanswerable.
- **Functionality:** Records the timestamp and version of the last successful DNS resolution, rule load, worker run and tunnel establishment.
- **User Benefit:** Distinguishes "never worked" from "worked until Tuesday".
- **Technical Implementation:** Small fixed record per subsystem, updated only on success.
- **Dependencies:** R10-F06.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Timestamps and versions only.
- **Testing Requirements:** Failure does not update the marker; version recorded correctly; monotonic timestamps.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F31 — Threshold-based anomaly flags

- **Purpose:** Raw counters require the user to know what is normal.
- **Functionality:** Flags when an upstream failure rate, cache miss rate, memory growth or worker failure count crosses a documented threshold, with the threshold named in the output.
- **User Benefit:** Turns data into a next step.
- **Technical Implementation:** `core/diagnostics/Anomalies.kt`, pure function from counters to flags.
- **Dependencies:** R10-F08.
- **Resource Impact:** None.
- **Privacy and Security:** Counts only.
- **Testing Requirements:** Exactly-at-threshold behaviour; each flag names its threshold; no flag without sufficient samples.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F32 — Ran-but-did-nothing detection

- **Purpose:** A worker that wakes, does nothing and reschedules is a battery leak that looks healthy in logs.
- **Functionality:** Each run records whether it changed anything; a streak of no-op runs raises a diagnostic flag.
- **User Benefit:** Sneaky battery drain becomes visible.
- **Technical Implementation:** Boolean outcome on worker history plus streak counter.
- **Dependencies:** R10-F17.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Streak counting; a single productive run resets it.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F33 — Clock-skew detection

- **Purpose:** A device whose clock is wrong breaks TLS and makes every diagnostic timestamp misleading.
- **Functionality:** Compares wall-clock delta against monotonic delta across a session; a divergence beyond a threshold is flagged with an explanation.
- **User Benefit:** Explains a whole class of mysterious TLS failures.
- **Technical Implementation:** Uses R10-F07's dual clocks; no network time source is contacted.
- **Dependencies:** R10-F07.
- **Resource Impact:** None.
- **Privacy and Security:** No time server is contacted — the check is local by design.
- **Testing Requirements:** Backward jump flagged; small drift not flagged; message names the cause.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F34 — Ephemeral session identifier

- **Purpose:** Correlating events across one session is useful; a stable per-device identifier is a tracking key.
- **Functionality:** A random identifier per process start, included in the bundle, never persisted across restarts.
- **User Benefit:** Coherent reports without becoming a trackable installation.
- **Technical Implementation:** Random 64-bit value at init; documented as non-persistent.
- **Dependencies:** R10-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Rotates every launch; cannot be joined across sessions.
- **Testing Requirements:** Two processes produce different ids; no persistence write occurs.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F35 — Feature-flag state report

- **Purpose:** Half the confusing reports in a flag-driven app come from the reporter being on a different flag set.
- **Functionality:** Bundle lists every flag name and its current value, including defaults that were never overridden.
- **User Benefit:** Ends "it works on mine".
- **Technical Implementation:** Read the existing default-off wiring flags into the bundle.
- **Dependencies:** R10-F01.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Flag names and booleans only.
- **Testing Requirements:** Defaults appear; unknown flag reported as unknown; no user identifier attached.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F36 — Build fingerprint block

- **Purpose:** Every report must state version, version code, ABI, SDK level and toolchain, or it cannot be triaged.
- **Functionality:** A fixed block with those six values, plus the schema version of the bundle.
- **User Benefit:** Fewer round trips before a real answer.
- **Technical Implementation:** `BuildConfig` and `Build` values assembled once.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Deliberately excludes device model and serial, which are identifying and rarely needed.
- **Testing Requirements:** All six present; device model absent by construction.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F37 — Remote telemetry upload

- **Purpose:** Considered because aggregate crash data would improve the product, and rejected because it cannot be reconciled with what this app is.
- **Functionality:** Would upload diagnostics to a server automatically.
- **User Benefit:** Arguably better fixes; not worth the trust cost.
- **Technical Implementation:** Not implemented.
- **Dependencies:** Would require a server, a policy, and an off switch — none exist.
- **Resource Impact:** None.
- **Privacy and Security:** A VPN that phones home about DNS behaviour is the failure mode users install a VPN to avoid. Rejected.
- **Testing Requirements:** Instead, a CI grep asserts no diagnostics network path exists (R10-F24).
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R10-F38 — Crash-reporting SDK

- **Purpose:** Considered alongside F37 and rejected for the same reason, with one concrete difference: crash SDKs also capture the stack traces F10 deliberately excludes.
- **Functionality:** Would forward crashes to a third-party service.
- **User Benefit:** Faster crash triage, at the cost of shipping exactly the data this round removes.
- **Technical Implementation:** Not implemented; no such dependency is present today (verified by dependency grep).
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Third-party SDK in a VPN process is an unpriced supply-chain and exfiltration risk. Decision recorded: **never**.
- **Testing Requirements:** A CI check fails if such a dependency appears in the build file.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R10-F39 — Release-build log level

- **Purpose:** Verbose logging in release builds is a data-leak channel that nobody needs.
- **Functionality:** Release builds accept only WARN-and-above typed events; debug builds allow the full ring buffer.
- **User Benefit:** Fewer accidental leak paths in shipping binaries.
- **Technical Implementation:** Build-type check at the sink; no runtime setting can raise the level in release.
- **Dependencies:** R10-F03.
- **Resource Impact:** Positive.
- **Privacy and Security:** Narrows exposure by construction.
- **Testing Requirements:** Release variant drops INFO events; no setting affects release level.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (variant test needs the Android build)

### R10-F40 — Accessible diagnostics screen

- **Purpose:** A screen that explains failures is worthless if it cannot be read by a screen reader or at large font sizes.
- **Functionality:** Every health field has a content description naming its value and its unknown state; layout reflows without truncating a state.
- **User Benefit:** Diagnostics usable by everyone, including when things are already going wrong.
- **Technical Implementation:** Compose semantics on each field; no state conveyed by colour alone.
- **Dependencies:** R10-F06.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every field has a semantics label; unknown state is spoken, not silent.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs UI tooling)

### R10-F41 — No string concatenation in diagnostic messages

- **Purpose:** Concatenated sentences cannot be translated and hide data inside prose.
- **Functionality:** Messages are format strings with typed arguments drawn from enums; the exporter renders them at the edge.
- **User Benefit:** Diagnostics read correctly in every locale.
- **Technical Implementation:** Resource-format indirection for UI text; JSON export keeps machine-readable codes.
- **Dependencies:** R10-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Typed arguments mean a raw domain cannot be passed as a string.
- **Testing Requirements:** Every message has a format string; no message accepts a free `String` argument.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Blocked (no string extraction yet)

### R10-F42 — Explicit copy-to-clipboard confirmation

- **Purpose:** A one-tap copy of diagnostics into a clipboard visible to other apps should be deliberate.
- **Functionality:** Copy shows exactly what will be copied and requires confirmation; clipboard content is marked as sensitive so the platform masks previews.
- **User Benefit:** No accidental paste of diagnostic details into the wrong app.
- **Technical Implementation:** `ClipDescription` sensitive flag plus a confirmation dialog rendering the plan.
- **Dependencies:** R10-F23.
- **Resource Impact:** None.
- **Privacy and Security:** Uses the platform's clipboard privacy markers.
- **Testing Requirements:** Confirmation required; sensitive flag set; content equals the previewed plan.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs device)

### R10-F43 — Locale and time-zone context

- **Purpose:** A report with timestamps that silently mean a different time zone produces wrong conclusions.
- **Functionality:** Records locale tag, time-zone offset and 24-hour preference as context, never as identity.
- **User Benefit:** Timestamps in a report can be interpreted correctly.
- **Technical Implementation:** Values read once at export.
- **Dependencies:** R10-F27.
- **Resource Impact:** None.
- **Privacy and Security:** Locale and offset are coarse; no geolocation, no IP.
- **Testing Requirements:** Offset recorded in minutes; changing the offset changes the record but not the event times.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F44 — Permission and consent state summary

- **Purpose:** The most common setup failure is a missing permission, and the report never says whether it was granted.
- **Functionality:** Lists VPN permission, notification permission, battery-optimisation exemption and always-on VPN state as granted/denied/unknown.
- **User Benefit:** The answer is often visible before the first reply.
- **Technical Implementation:** Read-only checks at export time; no prompt is triggered by the export.
- **Dependencies:** R10-F06.
- **Resource Impact:** None.
- **Privacy and Security:** States only; no permission history.
- **Testing Requirements:** Denied state distinguishable from unknown; export never prompts.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs device)

### R10-F45 — VPN capability summary

- **Purpose:** "Not working" frequently means the tunnel was never established or is being bypassed by another VPN.
- **Functionality:** Reports tunnel established, always-on, lockdown mode and whether another VPN owns the interface.
- **User Benefit:** Points at the actual cause instead of the wrong layer.
- **Technical Implementation:** Reads `VpnService` and `ConnectivityManager` state; no mutation.
- **Dependencies:** R10-F06.
- **Resource Impact:** None.
- **Privacy and Security:** Booleans only.
- **Testing Requirements:** Each state mapping; unknown when the service is not running.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs device)

### R10-F46 — Unknown instead of fabricated zero

- **Purpose:** A zero where a value is merely unavailable is a wrong claim and gets acted on.
- **Functionality:** Every diagnostic field is `Known(value)` or `Unknown(reason)`; renderers must handle both.
- **User Benefit:** No more "0 blocked domains" from a device where counting never started.
- **Technical Implementation:** `DiagnosticValue<T>` sealed type used throughout round 10.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Honest absence.
- **Testing Requirements:** Every field type is the sealed one; JSON export encodes unknown explicitly.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F47 — Redaction verification as a test, not a review

- **Purpose:** Redaction rules reviewed by eye erode with every new field.
- **Functionality:** A generated bundle is checked against the set of domains and free-text values fed into it; any occurrence fails the test.
- **User Benefit:** The guarantee survives future contributors.
- **Technical Implementation:** Fixture-based property test over the exporter.
- **Dependencies:** R10-F01, R10-F21.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Makes the privacy claim mechanically checkable.
- **Testing Requirements:** Canary domain, canary setting value and canary file path appear in no export channel.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F48 — Diagnostics cost budget

- **Purpose:** Instrumentation that costs more than it explains is a net loss on a battery-sensitive app.
- **Functionality:** Recording an event is allocation-free, bounded and measurable; a micro-benchmark asserts a per-event cost ceiling.
- **User Benefit:** Diagnostics do not become the performance problem.
- **Technical Implementation:** Enum-indexed arrays, preallocated ring, no string formatting on the hot path.
- **Dependencies:** R10-F09, R10-F08.
- **Resource Impact:** Explicitly bounded.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Allocation-free recording (verified by inspection and a benchmark); event cost below the declared ceiling on the test host.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F49 — Deterministic, reproducible bundles

- **Purpose:** Two bundles of the same state that differ make diffing impossible and invite "it changed" conclusions from noise.
- **Functionality:** Ordering, formatting and derived fields are deterministic; only timestamps and the session id vary, and both are labelled.
- **User Benefit:** Support can diff two reports instead of eyeballing them.
- **Technical Implementation:** Stable ordering from the planner; fixed key order in JSON.
- **Dependencies:** R10-F01, R10-F27.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Same inputs minus timestamps produce byte-identical output; ordering stable across runs.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R10-F50 — Diagnostics honesty policy

- **Purpose:** Everything above can still mislead if the app states conclusions it has not measured.
- **Functionality:** A written rule, enforced in review: no diagnostic claim without a source, a unit and a timestamp; "unknown" is always preferred to an invented value; a bundle never describes the device as "healthy" — it lists states.
- **User Benefit:** The app's explanations can be trusted, which is the entire point of a diagnostic surface.
- **Technical Implementation:** `docs/quality/DIAGNOSTICS_HONESTY.md` plus the `DiagnosticValue` type (F46) making the rule structural.
- **Dependencies:** R10-F46.
- **Resource Impact:** None.
- **Privacy and Security:** Prevents privacy claims from being made without evidence, too.
- **Testing Requirements:** Review checklist; every UI diagnostic string traces to a typed field.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 10 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | **F01** `SupportBundlePlanner` (pure planner, 15 tests) |
| Rejected by policy | **F37** (remote telemetry), **F38** (crash-reporting SDK) |
| Proposed | 47 |
| Wired into the app | **0** — the planner has no call site; the logcat defect in F02 is recorded, not yet fixed |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=561 failed=0` |

**Known gap carried forward:** the raw-domain log line at `AdShieldVpnService.kt:479` still exists. It
is a one-line fix and a test, but it belongs to F02, which is not this round's implemented feature.
It is listed here rather than quietly dropped.
