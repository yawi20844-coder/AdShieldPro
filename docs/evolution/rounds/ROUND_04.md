# Round 04 — Application reliability and stability

**Round purpose:** make protection survive the things that actually happen on a phone: a resolver
that stops answering, a network that changes mid-query, an out-of-memory kill, a full disk, a clock
jump, a revoked permission, a corrupted file, and a process that died without cleanup. The product
promise is "your DNS filtering keeps working"; this round is where that promise is engineered.

**Reality check used to write this round:** the app already has strong hot-path guards (global
in-flight ceiling, duplicate coalescing, tunnel loop guard, fail-closed encrypted DNS). It has **no**
watchdog, no circuit breaker, no crash-loop detection, no low-memory handling, no disk-full handling,
no time-change policy, and no fault-injection harness. Those absences are what this round addresses.

**Frozen:** DNS wire behaviour, encrypted-DNS fail-closed, DNS-only routing.

---

### R04-F01 — Per-client DNS fairness guard

- **Purpose:** The global in-flight ceiling bounds total concurrency but not per caller; one app can hold every slot and give every other app SERVFAIL.
- **Functionality:** Soft per-client cap, a reserve that always admits a newcomer, token-checked release, per-client rejection counters.
- **User Benefit:** One misbehaving app can no longer make the whole phone's DNS fail.
- **Technical Implementation:** `core/dns/ClientFairnessGuard.kt`, consumed by the admission path next to `QueryDispatcher`; caller supplies the client key (package or address) and `nowMs`.
- **Dependencies:** None beyond the JDK.
- **Resource Impact:** A few map entries per active client; no allocations on the reject path.
- **Privacy and Security:** Client keys stay in memory only; rejections are counters, never per-domain records.
- **Testing Requirements:** 12 tests covering fairness, reserve, stale-token release, blank identity, eviction and bounded tracking.
- **Priority:** Critical
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R04-F02 — DNS loop watchdog with one-shot self-recovery

- **Purpose:** If the packet loop stalls (blocked socket, deadlock, suspended coroutine), protection silently stops while the UI still says active.
- **Functionality:** A heartbeat is updated per processed packet; if no packet is processed for N seconds while the tunnel is up, the service tears down and re-establishes the tunnel once, records the event, and only escalates to the user if the stall repeats.
- **User Benefit:** Transient stalls self-heal instead of requiring a manual toggle.
- **Technical Implementation:** `core/service/LoopWatchdog.kt` (pure state machine: `Healthy → Suspect → Recovering → Failed`), fed by the loop's monotonic timestamp; the service performs the restart.
- **Dependencies:** R01-F12 (tunnel state).
- **Resource Impact:** One timestamp write per packet; no timer thread in the ideal design (checked by the loop's own tick).
- **Privacy and Security:** Watchdog decisions are counts only; no query data involved.
- **Testing Requirements:** Pure-state tests for stall detection, one-shot recovery, escalation, and "no packets because the phone is idle" (must not trigger on an idle device).
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified (logic); Conditional (device verification).

### R04-F03 — Per-upstream circuit breaker

- **Purpose:** A dead resolver is currently retried on every query, paying a full timeout each time; one bad upstream makes every lookup slow.
- **Functionality:** Consecutive failures open the breaker for a cool-down; a single probe (half-open) re-closes it on success. Fail-closed semantics are preserved: no plaintext fallback, SERVFAIL while open.
- **User Benefit:** Lookups stop waiting on a resolver that is known to be down, and recover automatically when it returns.
- **Technical Implementation:** `core/dns/UpstreamCircuitBreaker.kt` (pure, clock injected), keyed by upstream id; states `Closed → Open → HalfOpen`; success resets the count.
- **Dependencies:** None.
- **Resource Impact:** Positive — avoids repeated timeouts (battery and latency).
- **Privacy and Security:** Must not change which protocol is used; open breaker = SERVFAIL, never a downgrade.
- **Testing Requirements:** State tests including the interleaved-success case, clock jumps, and an explicit assertion that the breaker cannot select plaintext for an encrypted upstream. **Implemented and tested in this round (`core/dns/UpstreamCircuitBreaker.kt`, 13 tests).**
- **Priority:** High
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R04-F04 — Retry with exponential backoff and jitter for network maintenance

- **Purpose:** List sync and update checks retry with fixed timing, so a transient outage produces synchronised retries and battery cost.
- **Functionality:** Backoff with full jitter, capped attempts, and a typed final outcome.
- **User Benefit:** Faster recovery after a brief outage without draining battery.
- **Technical Implementation:** `core/service/RetryPolicy.kt` (pure: attempt → delay, seeded random), consumed by workers; WorkManager backoff kept for process death.
- **Dependencies:** R03-F45 (seeded randomness).
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Deterministic sequence tests with a fixed seed; cap enforcement; no retry on non-retryable `DomainError`.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F05 — Generalised atomic file store (write, fsync, rename, verify)

- **Purpose:** Atomic write exists for blocklists but not for every persisted artefact (snapshots, evidence, exports); a crash mid-write can leave a truncated file that later fails to load.
- **Functionality:** A reusable `AtomicFileStore` writing to a temporary sibling, syncing, renaming, then verifying a checksum, with a documented recovery of the `.tmp` leftover.
- **User Benefit:** No configuration or list loss after a crash, force-stop or power cut.
- **Technical Implementation:** `core/storage/AtomicFileStore.kt` using `java.nio` (pure JVM, testable); callers supply a checksum function.
- **Dependencies:** None.
- **Resource Impact:** One extra rename per write.
- **Privacy and Security:** Rejects partial/checksum-mismatched files instead of loading them.
- **Testing Requirements:** Simulated crash between write and rename (leftover tmp), checksum mismatch, concurrent write, and successful round-trip.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F06 — Explicit shutdown ordering and flush guarantees

- **Purpose:** On stop, sockets, work and queued statistics are torn down in whatever order the code path happens to use, so counts are lost and sockets may outlive the tunnel.
- **Functionality:** Defined order: stop admitting → drain in-flight (bounded) → flush buffered statistics → close sockets → cancel child scopes → mark `Stopped`.
- **User Benefit:** Statistics do not lose their last minute, and no socket leaks into a stopped state.
- **Technical Implementation:** Ordered suspend function in the service; each step bounded with a timeout and individually logged (counts only).
- **Dependencies:** R01-F12, R02-F33.
- **Resource Impact:** Shutdown takes up to a fixed bound (e.g. 2 s) instead of unbounded.
- **Privacy and Security:** Guarantees that no query is answered after the user stopped protection.
- **Testing Requirements:** Test that a stop during a query yields a SERVFAIL/close rather than a late answer; test flush-on-stop.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device/instrumentation).

### R04-F07 — ANR prevention: no blocking work on the main thread

- **Purpose:** ANRs are the most visible reliability failure; the repo has no mechanical protection against disk or network calls in UI/service lifecycle callbacks.
- **Functionality:** StrictMode policy (R01-F46) plus a CI check that lifecycle callbacks contain no direct I/O, and a debug-only reporting surface.
- **User Benefit:** No frozen screens during startup, list sync or statistics writes.
- **Technical Implementation:** StrictMode install in debug; a source-scan rule for `runBlocking`/`Thread.sleep`/`.get()` inside `ui/` and service callbacks.
- **Dependencies:** R01-F46.
- **Resource Impact:** Debug only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** A deliberate violation fails the check; release build carries no StrictMode.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F08 — One timeout policy for every network operation

- **Purpose:** Timeouts are per-call literals; a new call can ship with no timeout and hold a thread indefinitely.
- **Functionality:** A shared wrapper enforcing connect/read/total timeouts per operation class, with the value recorded in diagnostics.
- **User Benefit:** No single network operation can hang the app or the service.
- **Technical Implementation:** `core/service/Timeouts.kt` + OkHttp interceptor defaults; DNS uses `DnsTimings` (R02-F11) rather than duplicating values.
- **Dependencies:** R02-F10, R02-F11.
- **Resource Impact:** Positive.
- **Privacy and Security:** A hanging TLS handshake cannot silently extend a fail-closed window.
- **Testing Requirements:** Test that a stalled server produces the expected timeout error class within the bound.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F09 — Low-memory response (`onTrimMemory` → bounded caches)

- **Purpose:** On memory pressure the process is killed; a smaller footprint at that moment is the difference between staying alive and losing protection.
- **Functionality:** On trim signals, shrink DNS cache, drop evidence caches, clear formatting/UI caches, and record the event.
- **User Benefit:** Protection survives on low-end devices and under heavy multitasking.
- **Technical Implementation:** `ComponentCallbacks2` handler; cache sizes are already bounded (`DnsCachePolicy`); a `MemoryPressurePolicy` decides what to drop first.
- **Dependencies:** Existing cache policy.
- **Resource Impact:** Positive (fewer restarts, less paging).
- **Privacy and Security:** Dropping caches never changes filtering decisions; rule snapshots are retained.
- **Testing Requirements:** Test the policy ordering; device test with `adb shell am send-trim-memory`.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device verification).

### R04-F10 — Disk-full handling that keeps filtering alive

- **Purpose:** A full device makes every statistics write fail; unhandled, that turns into a crash loop in the service.
- **Functionality:** Detect write failure due to space, disable detailed logging and buffering, surface a notice, and keep DNS filtering unaffected.
- **User Benefit:** Protection keeps working on a full phone, and the user learns why history stopped.
- **Technical Implementation:** Typed `StorageFull` error from the stats writer; service continues; UI shows a banner; logging resumes automatically when space returns.
- **Dependencies:** R01-F22.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect on filtering.
- **Testing Requirements:** Simulated `SQLiteFullException` path test; assert filtering continues and the notice appears.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android runtime).

### R04-F11 — Runtime invariant assertions that fail closed

- **Purpose:** Invariants (DNS-only routes, no plaintext fallback, one tunnel) are enforced by code shape, not by a check that runs.
- **Functionality:** Cheap invariant checks at safe boundaries in debug (and a minimal subset in release) that, on violation, refuse the unsafe action and record the event.
- **User Benefit:** A regression becomes a contained failure instead of a silent privacy leak.
- **Technical Implementation:** `core/service/Invariants.kt` with named checks and outcomes; release keeps the ones that guard data exposure (no query content in logs) and route width.
- **Dependencies:** R02-F48 (`TunnelPlan.isDnsOnly`).
- **Resource Impact:** Negligible (a few comparisons at setup).
- **Privacy and Security:** Direct.
- **Testing Requirements:** Each invariant tested with a violating input.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F12 — Fault-injection harness for transports and storage

- **Purpose:** Failure behaviour is asserted only for cases someone remembered to write; there is no systematic way to inject timeouts, partial reads, malformed packets or IO errors.
- **Functionality:** A test harness that wraps transports and stores with programmable failures (fail after N bytes, timeout, throw, return truncated) and runs the resolver/statistics paths against them.
- **User Benefit:** Failure paths are exercised continuously, so they work the day they matter.
- **Technical Implementation:** `:test-fixtures` fakes with failure scripts; used by `ResolverTransport` conformance tests (R03-F06).
- **Dependencies:** R03-F06.
- **Resource Impact:** Test only.
- **Privacy and Security:** Asserts fail-closed under every injected upstream failure.
- **Testing Requirements:** Matrix of injected failures × expected outcome, all asserted.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified for pure paths; Conditional for Android transports.

### R04-F13 — Long-run soak harness with memory-growth assertion

- **Purpose:** Nothing proves the service does not leak over hours of browsing; the structures are "bounded" by statement, not by measurement.
- **Functionality:** A JVM soak test driving 1M synthetic queries through admission, cache, tally and log policy, asserting bounded memory and stable timings.
- **User Benefit:** Protection stays stable during a full day of use instead of degrading until the process is killed.
- **Technical Implementation:** JUnit test tagged `soak`, run nightly in CI, with `System.gc()`-free measurement of live-set growth between checkpoints.
- **Dependencies:** FX-01, FX-02, `DnsCachePolicy`.
- **Resource Impact:** CI minutes only.
- **Privacy and Security:** Synthetic names only.
- **Testing Requirements:** Live-set growth below a stated threshold between two checkpoints; timing p95 within budget.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified (JVM harness exists).

### R04-F14 — Local crash journal without network reporting

- **Purpose:** When the app crashes, nothing is retained; the user cannot report what happened, and the developer cannot see it.
- **Functionality:** A bounded local ring of the last N crash summaries (timestamp, component, top frames of app code only, no user data), exportable by explicit user action.
- **User Benefit:** Actionable bug reports without any silent telemetry.
- **Technical Implementation:** `Thread.setDefaultUncaughtExceptionHandler` chain that writes a small file then delegates; scrubbing removes paths and any query/package strings.
- **Dependencies:** R01-F24.
- **Resource Impact:** A few KB, bounded.
- **Privacy and Security:** No automatic transmission; explicit export only; scrubbed content.
- **Testing Requirements:** Test the scrubbing (a stack containing a domain string must not retain it); test the bound.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified (logic); Conditional (handler installation).

### R04-F15 — Last-resort failure marker and restore-on-next-start

- **Purpose:** After a crash during startup, the app may repeatedly fail before the user sees anything.
- **Functionality:** A start marker is written before initialisation and cleared after; an unclean marker increments a counter that feeds safe mode (R04-F45).
- **User Benefit:** A crash loop resolves into a usable app rather than an app that closes instantly.
- **Technical Implementation:** Atomic marker file (R04-F05); counter read at startup.
- **Dependencies:** R04-F05, R04-F45.
- **Resource Impact:** One file write per start.
- **Privacy and Security:** Contains no user data.
- **Testing Requirements:** Simulated unclean shutdown increments the counter exactly once.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F16 — Network-change resilience for upstream sockets

- **Purpose:** Switching Wi-Fi→mobile data can leave an upstream socket bound to a dead interface; the query then times out rather than failing over.
- **Functionality:** On a validated connectivity change, close idle upstream connections, refresh bootstrap addresses, and keep the current query's fail-closed outcome.
- **User Benefit:** Lookups recover immediately after a network switch instead of stalling.
- **Technical Implementation:** `ConnectivityManager.NetworkCallback` for *validated* networks only; purge idle pool; DoH bootstrap cache invalidated (existing `DohBootstrap`).
- **Dependencies:** Existing resolver; ACCESS_NETWORK_STATE (present).
- **Resource Impact:** Positive (no dead-socket timeouts).
- **Privacy and Security:** Must not switch protocols; encrypted stays encrypted.
- **Testing Requirements:** Device test: toggle airplane mode and Wi-Fi; assert recovery within one query and no plaintext fallback.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R04-F17 — Cache integrity check on read

- **Purpose:** A cached answer is trusted on read; a corrupted or poisoned entry would be served without revalidation.
- **Functionality:** Cached entries carry a validation tag (question hash + answer digest); on read, mismatches are dropped and refetched.
- **User Benefit:** No stale or malformed answer is served from a damaged cache.
- **Technical Implementation:** Extend `DnsCachePolicy` entry structure; validation is a cheap digest compare; metrics count drops.
- **Dependencies:** `DnsResponseValidator` (present).
- **Resource Impact:** A few microseconds per cached hit.
- **Privacy and Security:** Defence in depth against cache poisoning.
- **Testing Requirements:** Tests: tampered entry dropped and refetched; legitimate entry served; digest mismatch counted.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F18 — Single-instance enforcement for tunnel and workers

- **Purpose:** Two tunnel instances or duplicate workers can exist after a race (boot receiver + user toggle).
- **Functionality:** An in-process guard plus a service-level check makes a second start a no-op returning the existing state.
- **User Benefit:** No duplicate notifications, no conflicting routes.
- **Technical Implementation:** Combine `TunnelStateMachine` (R01-F12) with an atomic start token; workers already unique (R01-F27).
- **Dependencies:** R01-F12, R01-F13.
- **Resource Impact:** Positive.
- **Privacy and Security:** Prevents a second tunnel with different configuration.
- **Testing Requirements:** Concurrency test starting twice in parallel yields one tunnel.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R04-F19 — Restart-storm protection with user-visible state

- **Purpose:** If the tunnel fails immediately on start (e.g. another VPN holds it), auto-restart can loop, draining battery and hiding the cause.
- **Functionality:** Attempts are counted within a window with backoff; after a threshold the app stops trying and reports the specific reason with a manual retry.
- **User Benefit:** The user sees "another VPN is active" instead of a phone that keeps vibrating with notifications.
- **Technical Implementation:** Reuse `VpnStartFailure` categories; pure attempt window logic; state surfaced in `TunnelState.Failed`.
- **Dependencies:** R01-F12, R02-F22.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Window tests: 3 failures in 60 s → give up; success resets.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified (logic).

### R04-F20 — Rule snapshot integrity verification

- **Purpose:** A partially built snapshot could block some domains and not others with no way to tell.
- **Functionality:** Snapshots carry a count and checksum; the engine refuses a snapshot whose counts disagree and keeps the previous one.
- **User Benefit:** A failed list update never leaves half-applied rules.
- **Technical Implementation:** Checksum at build time (already computed for deltas in `core/lists`); engine validates on swap.
- **Dependencies:** `core/lists/ListDelta`.
- **Resource Impact:** One pass over the snapshot at build.
- **Privacy and Security:** Prevents silent partial protection.
- **Testing Requirements:** Test a snapshot with a dropped entry is refused and the old one stays active.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F21 — Statistics write failure without crash loops

- **Purpose:** A failing write inside a coroutine that retries can spin; a failing write that throws can kill the service.
- **Functionality:** Writes are best-effort with a bounded retry, a failure counter and a degraded state; the query answer path never depends on them.
- **User Benefit:** Statistics can fail without affecting browsing.
- **Technical Implementation:** Decouple (R03-F13); write failures map to a typed error and a diagnostic counter.
- **Dependencies:** R03-F13, R01-F22.
- **Resource Impact:** Positive.
- **Privacy and Security:** Counters remain honest: dropped writes are reported.
- **Testing Requirements:** A store that always fails leaves the service running and the counter incrementing.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F22 — Permission revocation handling

- **Purpose:** Notification permission and always-on VPN can be revoked while the app runs; the app currently behaves as if they still exist.
- **Functionality:** Detect revocation, degrade gracefully (service keeps filtering without notifications where possible), and tell the user what to restore.
- **User Benefit:** No silent loss of visibility or protection.
- **Technical Implementation:** Checks at start and on resume; typed `PermissionError` (R01-F22).
- **Dependencies:** R01-F22.
- **Resource Impact:** None.
- **Privacy and Security:** Never request a permission via a workaround; explain instead.
- **Testing Requirements:** Device test revoking notification permission while active.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R04-F23 — Doze and app-standby resilience

- **Purpose:** Periodic work is deferred in Doze; anything relying on wall-clock intervals silently stops.
- **Functionality:** Use WorkManager semantics only, never assume a timer fired; on resume, recompute what is due and catch up deterministically.
- **User Benefit:** Maintenance resumes correctly after the phone has been asleep for hours.
- **Technical Implementation:** Catch-up logic in workers based on `lastRunMs`; no `AlarmManager` reliance.
- **Dependencies:** R01-F27.
- **Resource Impact:** Positive (no wakeups).
- **Privacy and Security:** Retention pruning must still happen after long sleep — asserted.
- **Testing Requirements:** Test catch-up with a simulated 3-day gap.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified (logic).

### R04-F24 — Monotonic time for every interval

- **Purpose:** Retention, backoff, rate windows and watchdogs use wall-clock time in places, so a time change can widen a window, skip pruning, or delay a retry for hours.
- **Functionality:** Intervals use `elapsedRealtime`; calendar facts (epoch day) use wall clock; conversion is explicit at one boundary.
- **User Benefit:** Changing the clock cannot disable protection or retention.
- **Technical Implementation:** `TimeProvider` gains both clocks (R01-F15); a static check forbids `currentTimeMillis` for durations.
- **Dependencies:** R01-F15.
- **Resource Impact:** None.
- **Privacy and Security:** Prevents deliberate clock manipulation from extending data retention.
- **Testing Requirements:** Tests with backwards and forwards clock jumps for each interval consumer.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F25 — UI state survives configuration change and process recreation

- **Purpose:** Rotating the device or returning after a kill resets scroll positions and in-progress dialogs.
- **Functionality:** Screen state uses `rememberSaveable` for transient UI and the snapshot for durable state; dialogs reopen where they were.
- **User Benefit:** No lost work while adding a rule or reading a long finding.
- **Technical Implementation:** Audit `remember` vs `rememberSaveable` (9 uses today); move durable state to the ViewModel/snapshot.
- **Dependencies:** R01-F07.
- **Resource Impact:** None.
- **Privacy and Security:** Saved state must not include full domains in the task snapshot; review `SavedStateHandle` contents.
- **Testing Requirements:** Compose test with activity recreation; test that no domain appears in saved instance state.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F26 — Migration failure recovery

- **Purpose:** A failed Room migration currently leaves the app unable to open the database, which blocks statistics and rules.
- **Functionality:** Migration failure is caught, the database is preserved (renamed) for diagnosis, and a fresh database is created with a clear notice — rules are recoverable from the last export if one exists.
- **User Benefit:** An app that still runs, with an explanation, rather than one that crashes at launch.
- **Technical Implementation:** `RoomDatabase.Callback` + fallback path; never silently destructive without notice.
- **Dependencies:** R01-F19.
- **Resource Impact:** Duplicate file until cleanup.
- **Privacy and Security:** The preserved file stays app-private; deletion is user-initiated.
- **Testing Requirements:** Test a deliberately failing migration yields the recovery path and a notice.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android runtime).

### R04-F27 — Deterministic error budget reporting

- **Purpose:** "How often does this fail?" is unanswerable today, so reliability work cannot be prioritised with evidence.
- **Functionality:** Each component counts successes/failures by category and exposes rates with denominators, plus an explicit "insufficient samples" state.
- **User Benefit:** Reported reliability is measured rather than asserted.
- **Technical Implementation:** Reuse `DetectionMetrics` discipline (minimum sample gate) for operational counters.
- **Dependencies:** R03-F26.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Counters only.
- **Testing Requirements:** Test that low-sample rates are reported as insufficient, not as 0%.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F28 — Typed startup failure surface

- **Purpose:** Startup can fail for several distinct reasons (VPN permission denied, another VPN active, invalid config, no network) that currently collapse into a generic error.
- **Functionality:** Each reason has a typed outcome, a message and a suggested action; the UI shows exactly one.
- **User Benefit:** The user knows what to fix, which is the difference between a fixable problem and a broken app.
- **Technical Implementation:** Extend `core/service/VpnStartFailure.kt`; mapping table tested.
- **Dependencies:** R01-F22.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Table test covering every failure reason and its action text.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F29 — Evidence store exhaustion behaviour

- **Purpose:** Unbounded evidence growth can fill storage; deleting it silently would remove the justification for findings.
- **Functionality:** At the cap, the oldest closed findings' evidence is dropped first, open findings are never truncated, and the UI states that older evidence expired.
- **User Benefit:** Recent findings remain explainable; storage stays bounded.
- **Technical Implementation:** Cap policy in `core/evidence/EvidenceRetention.kt` (pure), applied by the store (R03-F23).
- **Dependencies:** R03-F23.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Retention is disclosed, not silent.
- **Testing Requirements:** Cap tests preserving open findings.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F30 — No blocking calls on the hot path (mechanical check)

- **Purpose:** A future change could add a `runBlocking`, a `synchronized` I/O or a disk read into the packet path; nothing currently catches it.
- **Functionality:** A source scan plus a review checklist item forbidding blocking primitives in `engine/dns` and the packet loop.
- **User Benefit:** DNS latency cannot regress through an unrelated edit.
- **Technical Implementation:** Extend `CodeAuditor` with CA-14 (no `runBlocking`, `Thread.sleep`, `File` I/O in the DNS hot-path packages).
- **Dependencies:** R01-F10.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Auditor self-test; current tree green.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F31 — Queue depth monitoring and shedding

- **Purpose:** Admission, event and log queues can fill without anyone noticing until latency degrades.
- **Functionality:** Depth and drop counters per queue, exposed in diagnostics; when full, the documented shed policy applies (SERVFAIL, drop telemetry, fold logs).
- **User Benefit:** Overload is visible and handled consistently.
- **Technical Implementation:** Shared `BoundedQueueMetrics`; each queue reports.
- **Dependencies:** R03-F28.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Shedding never changes blocking decisions, only telemetry.
- **Testing Requirements:** Fill each queue and assert the policy and the counter.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F32 — Idempotent, resumable list synchronisation

- **Purpose:** An interrupted sync can leave duplicate or partial rules; re-running it is not guaranteed to converge.
- **Functionality:** Sync writes to a staging list, verifies, then atomically swaps; re-running converges; byte-range resume for large lists.
- **User Benefit:** List updates never double-count or half-apply.
- **Technical Implementation:** Reuse existing atomic write + `ListDelta`; add ETag/`If-Range` handling and a staging file per source.
- **Dependencies:** R04-F05.
- **Resource Impact:** Fewer full re-downloads.
- **Privacy and Security:** List URLs are fetched without identifiers (no cookies, no auth headers).
- **Testing Requirements:** Test interrupted sync resumes and produces the same final state as a clean sync.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F33 — Downloaded list verification before activation

- **Purpose:** A corrupted or truncated download silently reduces protection.
- **Functionality:** Verify size, checksum (when published) and parse success; otherwise retain the last good list and report the failure.
- **User Benefit:** Protection never degrades silently because a download was bad.
- **Technical Implementation:** Verification step in the sync pipeline; last-good retained with its timestamp shown in the UI.
- **Dependencies:** R04-F32.
- **Resource Impact:** One hash pass.
- **Privacy and Security:** Prevents a tampered list from being applied without evidence.
- **Testing Requirements:** Truncated/corrupted fixture is rejected and the previous list remains active.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F34 — Resume for interrupted APK downloads

- **Purpose:** A dropped connection during an update download forces a full restart, which on mobile data is a real cost.
- **Functionality:** Range-based resume with hash verification of the completed file, and a strict "no partial install" rule.
- **User Benefit:** Updates complete on unreliable connections without consuming extra data.
- **Technical Implementation:** Existing `UpdateFileStore` staging plus `Range` requests; hash must match before handoff; signature verification unchanged.
- **Dependencies:** Existing update code.
- **Resource Impact:** Positive (less data).
- **Privacy and Security:** No install until hash and signature both verify.
- **Testing Requirements:** Test resume after truncation; test hash mismatch refusal.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F35 — Crash-loop detector for the service

- **Purpose:** A service that starts, crashes and restarts repeatedly is worse than a stopped service: it drains battery and hides the cause.
- **Functionality:** Counts starts within a window; beyond the threshold, auto-start is disabled and a specific error is surfaced with manual restart.
- **User Benefit:** Clear failure reporting instead of a phone that gets hot.
- **Technical Implementation:** Reuse R04-F19 window logic; persist the counter across process death via R04-F15 marker.
- **Dependencies:** R04-F15, R04-F19.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Simulated three starts in a minute disable auto-start.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified (logic).

### R04-F36 — Expanded DNS framing fuzz corpus

- **Purpose:** The framing/parsing hardening tests exist but cover a fixed corpus; new parser paths are untested.
- **Functionality:** Adds structured fuzzing (length prefixes, truncated headers, nested compression pointers, EDNS oddities) to the JVM suite with a fixed seed.
- **User Benefit:** A malformed packet from a malicious network cannot crash the loop.
- **Technical Implementation:** Extend `AdversarialLab` and `DnsProtocolHardeningTest`; bounded iterations to keep CI fast.
- **Dependencies:** Existing hardening tests.
- **Resource Impact:** CI time only.
- **Privacy and Security:** Directly hardens the attack surface.
- **Testing Requirements:** Fuzz run asserts no exception escapes and no unbounded allocation.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F37 — Property tests for cache TTL invariants

- **Purpose:** TTL, negative caching and eviction rules interact; example-based tests cover only hand-picked cases.
- **Functionality:** Property tests: monotonic expiry, no serving after expiry, bounded size, prefer-fresher-on-collision.
- **User Benefit:** No stale answer is served beyond its TTL.
- **Technical Implementation:** Generated TTL/latency sequences with a fixed seed against `DnsCachePolicy`.
- **Dependencies:** Existing cache policy tests.
- **Resource Impact:** Test only.
- **Privacy and Security:** Stale-answer control is part of DNS integrity.
- **Testing Requirements:** Properties asserted over ≥5,000 generated cases.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R04-F38 — End-to-end DNS simulation harness (JVM)

- **Purpose:** Block/allow/fail-closed behaviour across resolver + validator + cache has no single test that runs the whole chain.
- **Functionality:** A harness wiring the real core components with a fake transport, covering: allowed query, blocked query, cached repeat, validator rejection, upstream failure, cache poisoning attempt.
- **User Benefit:** The product's core promise is verified as a chain, not as isolated units.
- **Technical Implementation:** `ResolverTransport` fake (R03-F06) + real validator/cache/engine; assertions on emitted bytes where relevant.
- **Dependencies:** R01-F41, R03-F06, R04-F12.
- **Resource Impact:** Test only.
- **Privacy and Security:** Asserts SERVFAIL, never plaintext leak, never a forged answer.
- **Testing Requirements:** Six end-to-end scenarios, each with explicit expected bytes/outcomes.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified (all components are JVM-safe).

### R04-F39 — Configuration repair suggestions

- **Purpose:** Restore refuses unsafe files (good), but the message does not tell the user how to fix the file.
- **Functionality:** Each refusal reason gains a specific remedy ("remove rule #12 with an invalid pattern", "export from a newer app version").
- **User Benefit:** A failed restore becomes fixable instead of a dead end.
- **Technical Implementation:** Extend `RestorePlan` notes to remedies; presentation mapping tested.
- **Dependencies:** Existing `RestorePlanner`.
- **Resource Impact:** None.
- **Privacy and Security:** Remedies never suggest skipping validation.
- **Testing Requirements:** Every refusal reason has a remedy string asserted.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F40 — Partial-data honesty in statistics

- **Purpose:** When writes are dropped or sampled, sums can look authoritative while being incomplete.
- **Functionality:** Every aggregate carries a `completeness` flag derived from drop counters; the UI marks sampled periods.
- **User Benefit:** Numbers never imply certainty they do not have.
- **Technical Implementation:** Extend `StatsAggregator` (R02-F37) with completeness input from `LogWritePolicy.counters()`.
- **Dependencies:** FX-02, R02-F37.
- **Resource Impact:** None.
- **Privacy and Security:** Honesty about data quality.
- **Testing Requirements:** Test that a non-zero drop count marks the aggregate incomplete.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F41 — Watchdog thread-dump capture in debug

- **Purpose:** When the loop stalls, the reason is invisible; the next occurrence should produce evidence.
- **Functionality:** Debug builds capture a single thread dump on stall detection into the debug ring (R01-F24).
- **User Benefit:** Stalls become diagnosable rather than mysterious.
- **Technical Implementation:** `Thread.getAllStackTraces()` on stall in debug only; scrubbed and bounded.
- **Dependencies:** R04-F02.
- **Resource Impact:** Debug only.
- **Privacy and Security:** Stack traces can contain domains via local variables — scrub and cap; debug-only.
- **Testing Requirements:** Test that capture is bounded and stripped in release.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F42 — Worker retry caps and backoff configuration

- **Purpose:** Default WorkManager retries can repeat indefinitely for a permanently failing task.
- **Functionality:** Explicit `runAttemptCount` handling with a terminal failure state and a diagnostic entry.
- **User Benefit:** No endless background retries; failures are visible.
- **Technical Implementation:** Worker base class enforcing the cap; `Result.failure()` on exhaustion with a reason.
- **Dependencies:** Existing workers.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test that the fourth failure returns `failure` and records the reason.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F43 — Accurate notification during degraded operation

- **Purpose:** During a partial failure the notification can still say "Protected", which is a false security claim.
- **Functionality:** Notification text is derived from `TunnelState` and component health, with a specific degraded wording.
- **User Benefit:** The shade never overstates protection.
- **Technical Implementation:** `NotificationText.forState` (R03-F21) gains a degraded variant; state machine drives it.
- **Dependencies:** R03-F21, R03-F26.
- **Resource Impact:** None.
- **Privacy and Security:** Truthful protection status is a security property.
- **Testing Requirements:** Test each state's text, including degraded.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F44 — Safe mode after repeated unclean starts

- **Purpose:** A configuration that crashes the app on load leaves the user with an app that cannot be opened to fix it.
- **Functionality:** After two unclean starts, the app starts with shipping defaults, keeps user data intact, and offers "restore my configuration" once the cause is fixed.
- **User Benefit:** The app is always openable.
- **Technical Implementation:** Counter from R04-F15; safe mode is a flag on the settings snapshot, not a data wipe.
- **Dependencies:** R04-F15.
- **Resource Impact:** None.
- **Privacy and Security:** Defaults are the shipping defaults; no data is deleted.
- **Testing Requirements:** Two simulated crashes lead to safe mode; user data unchanged.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified (logic).

### R04-F45 — Debug-only leak detection

- **Purpose:** Activity/Context leaks in a long-lived service are invisible until they cause restarts.
- **Functionality:** LeakCanary in debug builds only, with a documented exclusion for the VPN service's intentional lifetime.
- **User Benefit:** Leaks are found in development, not on user devices.
- **Technical Implementation:** `debugImplementation` dependency (Apache-2.0); no release impact.
- **Dependencies:** New dev-only library.
- **Resource Impact:** Debug only.
- **Privacy and Security:** Debug only; no data leaves the device.
- **Testing Requirements:** Debug build starts; leak canary reports nothing on a 10-minute session.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F46 — Bounded executors and thread audit

- **Purpose:** Thread count is unbounded by design in `Dispatchers.IO`; combined with per-packet work this is how a phone gets hot.
- **Functionality:** A bounded dispatcher for packet work and an audit of every executor created by the app.
- **User Benefit:** Lower and predictable CPU/thread usage under load.
- **Technical Implementation:** `DispatcherProvider` (R01-F14) with `limitedParallelism`; thread dump test asserting a cap in a burst scenario.
- **Dependencies:** R01-F14.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Burst test asserts thread count stays under the cap.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F47 — Graceful analysis degradation under CPU pressure

- **Purpose:** On a hot or busy device, running full analysis per query competes with the DNS path.
- **Functionality:** Analysis is sampled and deferred when the device reports sustained load/thermal pressure; blocking decisions never depend on analysis.
- **User Benefit:** Filtering stays fast on a hot phone; analysis catches up later.
- **Technical Implementation:** Signal from `PowerManager.isThermalStatus`/`isPowerSaveMode` (no new permission) gates analysis depth, not filtering.
- **Dependencies:** R03-F03.
- **Resource Impact:** Positive.
- **Privacy and Security:** Filtering decisions must not change with thermal state — asserted.
- **Testing Requirements:** Test that the block verdict set is identical with analysis disabled.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device signals).

### R04-F48 — Reliability test matrix document

- **Purpose:** Which failure modes are covered, by which test, at which level, is unknown.
- **Functionality:** `docs/quality/RELIABILITY_MATRIX.md`: failure mode × test type (unit/instrumented/device) × status.
- **User Benefit:** Gaps are visible instead of presumed covered.
- **Technical Implementation:** Hand-maintained table with a check that every entry names an existing test.
- **Dependencies:** R04-F12.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Script asserts every referenced test exists.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R04-F49 — Pre-release chaos checklist

- **Purpose:** Release checks are ad hoc; the failures that hurt users (airplane mode during sync, storage full, permission revoked) are not systematically tried.
- **Functionality:** A scripted checklist of ten scenarios with expected behaviour and a results table recorded per release.
- **User Benefit:** Releases ship with failure behaviour actually exercised.
- **Technical Implementation:** Document + manual/device steps; results recorded in `docs/reports/`.
- **Dependencies:** R04-F48.
- **Resource Impact:** None.
- **Privacy and Security:** Includes the fail-closed scenario as mandatory.
- **Testing Requirements:** Checklist completed and recorded before release; no claim without the record.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs a device).

### R04-F50 — Reliability regression budget

- **Purpose:** Without a number, "we improved reliability" is an opinion.
- **Functionality:** Track (a) core suite size and pass rate, (b) instrumented suite pass rate, (c) crash-journal counts per release, (d) watchdog/restart events from diagnostics.
- **User Benefit:** Reliability is measured and can be shown to improve.
- **Technical Implementation:** `docs/quality/METRICS.md` section fed by the same script as R02-F50.
- **Dependencies:** R02-F50, R04-F14, R04-F27.
- **Resource Impact:** None.
- **Privacy and Security:** Aggregate counts only.
- **Testing Requirements:** The report generates deterministically; every number has a stated source.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

---

## Round 04 gate self-check

| Gate | Result |
|---|---|
| Exactly 50 unique records | ✅ R04-F01 … R04-F50 |
| Duplicate check vs R01–R03 | ✅ R01 handled state ownership, R02 code quality, R03 component independence. R04 adds failure handling that none of them contained (watchdog, breaker, crash-loop, low-memory, disk-full, clock policy, soak/fuzz harnesses). R04-F01 is the ledger-linked owner of FX-01 |
| Existing behaviour protected | ✅ every DNS-touching item states "no plaintext fallback / no route widening / no protocol change" |
| Dependencies | ✅ LeakCanary is the only new library (dev-only, Apache-2.0) |
| Security / privacy review | ✅ F11, F17, F20, F33, F34, F43 each name a concrete failure mode |
| Resource impact | ✅ 14 items are net-positive for battery/CPU; two are debug-only |
| Testing criteria | ✅ 47 items are verifiable on the JVM; 12 need a device (marked Conditional) |
| Implementation status honest | ✅ 2 Implemented (F01 = FX-01, F03 = FX-05), 48 Proposed |
