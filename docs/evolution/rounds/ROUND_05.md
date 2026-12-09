# Round 05 — Advanced error detection and automatic recovery

**Round purpose:** Round 04 kept the app *alive* through failures. This round makes it *recover*:
classify what went wrong, choose a proportionate response, cap the effort so recovery cannot become
its own outage, and tell the user the truth about what happened and what the app did.

**Design stance.** Recovery is a policy, not a reflex. Every item below answers three questions
before it acts: *what class of failure is this*, *what is the cheapest action that can work*, and
*what stops this from looping*. Anything that cannot answer all three is not in this round.

**Measured starting point (2026-12-09):** the repo has good failure *text*
(`DnsFailureDiagnostics`, `VpnStartFailure`) and no recovery *policy*: no retry budget, no incident
correlation, no rollback for a bad list snapshot, no self-test, no repair action, no post-failure
verification. Those absences define the work.

**Frozen:** DNS wire behaviour, encrypted-DNS fail-closed (recovery may change *which encrypted
transport* is tried, never the encryption requirement), DNS-only routing.

---

### R05-F01 — One recovery classification for every failure

- **Purpose:** Failures are described in three vocabularies (DNS categories, VPN start failures, generic exceptions), so no component can decide how to react without knowing the others.
- **Functionality:** A single `RecoveryClass` (`TRANSIENT`, `CAPACITY`, `CONFIGURATION`, `PERMISSION`, `UPSTREAM_DOWN`, `DATA_CORRUPT`, `INTERNAL`) mapped from every existing error type.
- **User Benefit:** Every failure gets a proportionate response instead of a generic retry.
- **Technical Implementation:** `core/recovery/RecoveryClass.kt`; adapters map `DnsFailureDiagnostics.Category` and `VpnStartFailure` onto it (their user text unchanged); table-driven tests.
- **Dependencies:** R01-F22.
- **Resource Impact:** None.
- **Privacy and Security:** Classification is by type, never by message text, so a peer-supplied string cannot change behaviour.
- **Testing Requirements:** Exhaustive mapping test: every existing error type maps to exactly one class; unmapped types fall to `INTERNAL`.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F02 — Recovery ladder with attempt caps

- **Purpose:** Different failures deserve different responses, and today the response is whatever the nearest `catch` block does.
- **Functionality:** A ladder per class: `TRANSIENT` → retry same (bounded) → alternate encrypted transport → pause and notify; `CONFIGURATION`/`PERMISSION` → never retry, guide the user; `DATA_CORRUPT` → rollback (R05-F03); `CAPACITY` → shed (R04-F10).
- **User Benefit:** The cheapest effective action is tried first, and the app stops trying when trying cannot help.
- **Technical Implementation:** `core/recovery/RecoveryLadder.kt` (pure: class + attempt history → next action); the service/resolver perform the action.
- **Dependencies:** R05-F01, R04-F03.
- **Resource Impact:** Positive (fewer futile attempts).
- **Privacy and Security:** The ladder contains no action that relaxes encryption; asserted by test.
- **Testing Requirements:** Table test over (class × attempt count × elapsed) → action; explicit assertion that no path yields a plaintext transport.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F03 — Automatic rollback of a bad rule snapshot

- **Purpose:** A truncated or corrupted list download can silently unblock thousands of domains; the app currently applies whatever parsed.
- **Functionality:** Validates a candidate snapshot (checksum, declared count, parse failures, rule count collapse) and decides: accept, accept-with-warning, keep the previous snapshot, or fall back to the bundled default list — never applying an empty or unverified snapshot.
- **User Benefit:** Protection cannot be silently weakened by a bad download.
- **Technical Implementation:** `core/rules/SnapshotHealing.kt` (pure); the sync pipeline calls it before the atomic swap; decisions and reasons are recorded.
- **Dependencies:** R04-F20, FX-02.
- **Resource Impact:** One pass over metadata (no full re-parse).
- **Privacy and Security:** Refuses unverified data by default; a fallback to bundled rules is disclosed, not silent.
- **Testing Requirements:** Tests: checksum mismatch, count mismatch, total parse failure, >50% shrink, zero rules, and the healthy case. **Implemented and tested in this round.**
- **Priority:** Critical
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R05-F04 — Startup self-test with explicit results

- **Purpose:** The app assumes its own preconditions (settings readable, lists present, snapshot valid, tunnel routes legal); when one is broken the symptom is mysterious.
- **Functionality:** A fast self-test (<200 ms) at startup and after each sync: settings snapshot valid, rule snapshot non-empty and checksummed, `TunnelPlan` legal, storage writable, notification permission state.
- **User Benefit:** Failures are named at the moment they exist rather than discovered later as "ads are back".
- **Technical Implementation:** `core/recovery/SelfTest.kt` returning a list of typed results; results feed diagnostics (R03-F48) and the recovery report (R05-F22).
- **Dependencies:** R02-F48, R05-F03.
- **Resource Impact:** A few file reads; no network.
- **Privacy and Security:** Reads metadata only; no query content.
- **Testing Requirements:** Test each check with a broken fixture, and the all-healthy case; assert the test performs no network call.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F05 — Retry budget (token bucket) across components

- **Purpose:** Retries are per call site; several components retrying at once can multiply load on a failing network and burn battery.
- **Functionality:** A shared per-minute retry budget that every recovery action draws from; exhaustion converts retries into a paused state with a notice.
- **User Benefit:** A bad network cannot make the app spin.
- **Technical Implementation:** `core/recovery/RetryBudget.kt` (pure, clock injected); recovery ladder draws from it.
- **Dependencies:** R05-F02.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect on blocking decisions.
- **Testing Requirements:** Budget exhaustion test; refill test; concurrent-draw test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F06 — Failure fingerprinting and incident correlation

- **Purpose:** The same failure repeated 200 times is one incident, but is currently 200 log lines and possibly 200 notifications.
- **Functionality:** A stable fingerprint (class + stage + component) correlates failures inside a window into one incident with a count and first/last time.
- **User Benefit:** One clear notice instead of notification spam.
- **Technical Implementation:** `core/recovery/Incidents.kt` (bounded map, deterministic window); notifications read incidents, not raw failures.
- **Dependencies:** R05-F01, R03-F21.
- **Resource Impact:** Bounded memory.
- **Privacy and Security:** Fingerprints contain component/stage only — never domains, packages or messages.
- **Testing Requirements:** Correlation test (same fingerprint within window → one incident); expiry test; bound test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F07 — Notification cadence policy for recovery events

- **Purpose:** Telling the user about every failure trains them to ignore the app; saying nothing hides a real problem.
- **Functionality:** Per-incident notification at most once per window, escalation only when protection is actually impaired, and a quiet period after the user dismisses.
- **User Benefit:** Notices stay meaningful.
- **Technical Implementation:** Rule table in `core/recovery/NotificationCadence.kt` consumed by the notifier (R03-F21).
- **Dependencies:** R05-F06.
- **Resource Impact:** Positive (fewer wakeups).
- **Privacy and Security:** Never notifies with domain content.
- **Testing Requirements:** Table test: incident severity × state → notify/silent, with the impairment rule asserted.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F08 — Post-recovery verification

- **Purpose:** A recovery action is currently assumed to have worked; nothing checks.
- **Functionality:** After a recovery step, a verification probe confirms the intended state (e.g. tunnel active and a synthetic lookup answered) within a bounded time; failure advances the ladder.
- **User Benefit:** "Recovered" means verified, not attempted.
- **Technical Implementation:** Verification hook per action; synthetic lookup uses the existing local path, not a remote probe; bounded by `DnsTimings`.
- **Dependencies:** R05-F02.
- **Resource Impact:** One extra lookup per recovery.
- **Privacy and Security:** The synthetic name is fixed and documented; it is never sent upstream when blocked locally.
- **Testing Requirements:** Test that a failed verification advances the ladder and a successful one stops it.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R05-F09 — Automatic quarantine of a failing list source

- **Purpose:** One broken source (404, malformed, rate-limited) currently fails the whole sync cycle repeatedly.
- **Functionality:** After N consecutive failures a source is skipped for a cool-down while others sync; a probe re-enables it; the UI shows the source as quarantined with a reason.
- **User Benefit:** Other lists keep updating.
- **Technical Implementation:** Per-source state in the sync pipeline; state persisted so it survives restarts; reuses breaker semantics (R04-F03) with a per-source key.
- **Dependencies:** R04-F03.
- **Resource Impact:** Positive.
- **Privacy and Security:** Quarantine does not remove rules already applied from that source.
- **Testing Requirements:** Test that a failing source does not block others; test automatic re-enable after cool-down.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F10 — Quarantine re-probe scheduling

- **Purpose:** Quarantined components need a defined way back; otherwise "temporary" quarantine becomes permanent.
- **Functionality:** A schedule that re-probes quarantined sources/upstreams with backoff, capped at a maximum interval.
- **User Benefit:** Recovery happens without user intervention, without busy retrying.
- **Technical Implementation:** Re-probe schedule derived from `RetryPolicy` (R04-F04); executed by existing workers.
- **Dependencies:** R04-F04, R05-F09.
- **Resource Impact:** Positive (bounded attempts).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Backoff progression and cap tests.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F11 — Config self-repair: disable, never delete, invalid rules

- **Purpose:** One invalid custom rule imported from a file can prevent the rule snapshot from building, leaving the user unable to edit anything.
- **Functionality:** Invalid rules are disabled with a reason, the rest of the configuration loads, and the user can fix or remove them.
- **User Benefit:** A single bad line no longer locks the rules screen.
- **Technical Implementation:** Validator returns per-rule outcomes; snapshot builder skips disabled ones and records why; UI shows a repair list.
- **Dependencies:** Existing `ConfigurationImportValidator`.
- **Resource Impact:** None.
- **Privacy and Security:** No rule is silently changed — disabling is visible and reversible.
- **Testing Requirements:** Test with one invalid rule among valid ones: snapshot builds, rule disabled, reason shown, data intact.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F12 — DataStore key-level repair

- **Purpose:** Whole-file corruption handling (R01-F18) resets everything; a single unreadable key should not discard unrelated settings.
- **Functionality:** Read per key with typed fallbacks, collect broken keys, repair them to defaults and report only those.
- **User Benefit:** One bad value costs one setting, not all of them.
- **Technical Implementation:** Typed reader with a repair list; identical semantics for the DNS settings as today.
- **Dependencies:** R01-F18.
- **Resource Impact:** None.
- **Privacy and Security:** A repaired privacy setting must revert to the shipping default, never to a more permissive one — asserted.
- **Testing Requirements:** Test with one corrupt entry among valid ones; assert only that key resets.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs a DataStore-backed test runtime).

### R05-F13 — Database integrity check and recovery

- **Purpose:** A damaged SQLite file can make statistics and rules unreadable; today the failure surfaces as a crash on open.
- **Functionality:** Run `PRAGMA quick_check` at startup; on failure, preserve the file, rebuild an empty database, and notify with an export-first suggestion.
- **User Benefit:** The app opens and keeps filtering, even with damaged statistics.
- **Technical Implementation:** Room callback + a pre-open check; rebuild path tested.
- **Dependencies:** R04-F26.
- **Resource Impact:** One quick check per start (fast for these table sizes).
- **Privacy and Security:** The damaged file is preserved app-privately, never uploaded.
- **Testing Requirements:** Test with a deliberately corrupted database file.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android runtime).

### R05-F14 — Counter drift detection and repair

- **Purpose:** Daily counters, per-app tallies and the log can disagree after a crash mid-update.
- **Functionality:** A reconciliation job detects drift beyond a tolerance, recomputes the affected day from the log, and records that it did so.
- **User Benefit:** Statistics stay trustworthy; the repair is disclosed.
- **Technical Implementation:** Pure reconciliation function in `core/recovery/CounterReconciliation.kt`; scheduled by the maintenance worker.
- **Dependencies:** R01-F21, R02-F37.
- **Resource Impact:** One pass per day over one day's rows.
- **Privacy and Security:** Uses local rows only.
- **Testing Requirements:** Fixtures with drifted counters → repaired values; no-change case → no write.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified (logic).

### R05-F15 — Orphaned work and temp-file cleanup

- **Purpose:** Work scheduled for a disabled feature and `.tmp` files from interrupted atomic writes both accumulate invisibly.
- **Functionality:** On start, cancel work whose component is disabled and delete temp artefacts older than a threshold, with counts reported.
- **User Benefit:** No hidden battery cost or storage creep.
- **Technical Implementation:** Uses `WorkRegistry` (R01-F27) and `AtomicFileStore` (R04-F05) leftovers; deletions are logged as counts.
- **Dependencies:** R01-F27, R04-F05.
- **Resource Impact:** Positive.
- **Privacy and Security:** Only app-private temp files; no user files.
- **Testing Requirements:** Test that a leftover tmp is removed and a live one is kept.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F16 — Detector-level circuit breaker

- **Purpose:** A deterministic crash in one detector currently fails every analysis run.
- **Functionality:** After N consecutive detector failures, that detector is skipped for a cool-down and the run reports which detectors were skipped.
- **User Benefit:** One broken heuristic does not disable all threat analysis.
- **Technical Implementation:** Reuse `UpstreamCircuitBreaker` semantics keyed by detector id (R04-F03), with `Degraded` results (R03-F03).
- **Dependencies:** R03-F02, R04-F03.
- **Resource Impact:** Positive.
- **Privacy and Security:** Skipped detectors are disclosed in the finding's limitations, never silently omitted.
- **Testing Requirements:** Test that skipping one detector leaves others producing findings, and that the finding states the omission.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F17 — Analysis depth reduction under repeated degradation

- **Purpose:** When analysis is persistently degraded (timeouts, memory), running it at full cost helps nobody.
- **Functionality:** After repeated degraded runs, depth is reduced (fewer detectors, shorter budgets), and the UI states the reduced mode.
- **User Benefit:** The app stays responsive and honest about analysis depth.
- **Technical Implementation:** Depth policy in `core/recovery/AnalysisMode.kt` driven by incident counts; blocking decisions unchanged.
- **Dependencies:** R03-F04, R05-F16.
- **Resource Impact:** Positive.
- **Privacy and Security:** Filtering never weakens with analysis depth — asserted.
- **Testing Requirements:** Test that the block verdict set is identical in reduced mode.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F18 — Incident timeline for the user

- **Purpose:** "Something happened last night" is the current level of explanation.
- **Functionality:** A bounded list of incidents (time, class, what the app did, current status) rendered in diagnostics.
- **User Benefit:** The app explains itself without the user reading logs.
- **Technical Implementation:** Incidents from R05-F06 rendered by the diagnostics surface; text is localised later (R14).
- **Dependencies:** R05-F06.
- **Resource Impact:** Bounded (e.g. 50 entries).
- **Privacy and Security:** No domains, packages or messages — typed fields only.
- **Testing Requirements:** Rendering test per incident type; bound test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F19 — One-tap repair action

- **Purpose:** Fixing a degraded state requires the user to know which setting matters.
- **Functionality:** A "repair" action that runs the safe subset: rebuild lists from bundled defaults, clear caches, re-run self-test, restart the tunnel — with a report of what changed.
- **User Benefit:** Recovery without expert knowledge, with visible consequences.
- **Technical Implementation:** Sequenced use case; each step idempotent; no data deletion beyond caches and derived lists.
- **Dependencies:** R05-F04, R05-F03.
- **Resource Impact:** One-off.
- **Privacy and Security:** Never deletes custom rules or exports; states exactly what it will do before running.
- **Testing Requirements:** Test each step's idempotency; test that custom rules survive.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R05-F20 — Escalating safe mode

- **Purpose:** Safe mode exists (R04-F44) but there is no policy for what happens if the app still crashes in safe mode.
- **Functionality:** Level 1: defaults with user data intact. Level 2: defaults + custom rules disabled (still stored). Level 3: filtering with bundled lists only and a repair report. Never a data wipe.
- **User Benefit:** The app always reaches a working state without losing the user's configuration.
- **Technical Implementation:** Level counter from R04-F15; each level is a flag combination, not a data operation.
- **Dependencies:** R04-F44, R04-F15.
- **Resource Impact:** None.
- **Privacy and Security:** No level weakens filtering below bundled defaults; all levels keep the DNS path intact.
- **Testing Requirements:** Test the level progression and that no level deletes user rules.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F21 — Honour `Retry-After` on rate-limited responses

- **Purpose:** Sync endpoints returning 429/503 with `Retry-After` are retried on the app's schedule, which can extend a block.
- **Functionality:** Parse `Retry-After` (seconds or HTTP-date) and schedule the next attempt accordingly, capped.
- **User Benefit:** Faster recovery from rate limits and less chance of being blocked longer.
- **Technical Implementation:** Header parsing in the sync gateway; value feeds `RetryPolicy`.
- **Dependencies:** R04-F04.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Parsing tests for both formats, missing header, and absurd values (capped).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F22 — Encrypted-only transport failover

- **Purpose:** If DoH is blocked on a network but DoT works, the user currently just fails.
- **Functionality:** When permitted by settings, fail over *within the encrypted family* (DoH ↔ DoT) after a classified failure, and never to plaintext.
- **User Benefit:** Encrypted DNS keeps working on networks that block one protocol.
- **Technical Implementation:** Ladder action (R05-F02) selecting an encrypted alternate from the configured resolver's known endpoints; plaintext remains available only if the user explicitly selected it.
- **Dependencies:** R05-F02.
- **Resource Impact:** One extra handshake per failover.
- **Privacy and Security:** **The most important constraint in this round**: failover must never downgrade to plaintext; a test asserts the action set contains no plaintext transport when the user chose encryption.
- **Testing Requirements:** Test failover selection, the no-plaintext invariant, and the user-visible disclosure that the transport changed.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R05-F23 — Correct semantics for upstream negative answers

- **Purpose:** REFUSED, SERVFAIL, NXDOMAIN and NODATA mean different things; treating them alike either retries a permanent answer or hides a real failure.
- **Functionality:** Classify upstream rcode into "authoritative negative" (cache it), "upstream failure" (recover), "policy refusal" (do not retry).
- **User Benefit:** No pointless retries for NXDOMAIN, and real failures get recovered.
- **Technical Implementation:** Pure classifier in `core/dns/UpstreamOutcome.kt`; DNS response behaviour itself is unchanged (this only decides whether to record an incident).
- **Dependencies:** R05-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** No change to what is returned to the client.
- **Testing Requirements:** Table test over rcodes; assert no response byte changes (existing codec tests still green).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F24 — Recovery of paused protection on network recovery

- **Purpose:** Protection paused due to a dead network stays paused until the user intervenes.
- **Functionality:** On validated connectivity (R04-F16), re-run self-test and resume if the preconditions hold; otherwise stay paused with a reason.
- **User Benefit:** Protection returns on its own when the network does.
- **Technical Implementation:** Resume policy in `core/recovery/ResumePolicy.kt` (pure), driven by connectivity events.
- **Dependencies:** R04-F16, R05-F04.
- **Resource Impact:** None.
- **Privacy and Security:** Never resume when the user explicitly stopped protection (R03-F36 rule reused).
- **Testing Requirements:** Test resume-after-network, no-resume-after-user-stop, and stay-paused when config invalid.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F25 — Bundled asset integrity self-check

- **Purpose:** A corrupted packaged asset (list, suffix table, profile) silently changes behaviour.
- **Functionality:** Verify bundled assets against recorded checksums at startup; on mismatch, use a safe subset and report.
- **User Benefit:** Corruption is detected instead of trusted.
- **Technical Implementation:** Checksums generated at build (R03-F22); verification cost bounded (hash of a few hundred KB).
- **Dependencies:** R03-F22.
- **Resource Impact:** A few milliseconds at startup (can be deferred off the main thread).
- **Privacy and Security:** Proves the rules applied are the ones shipped.
- **Testing Requirements:** Tampered asset test → detected and reported.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F26 — Duplicate custom-rule repair

- **Purpose:** Imports and repeated edits create duplicate custom rules that inflate the snapshot and confuse the UI.
- **Functionality:** Detect duplicates by normalised pattern+type, merge while preserving the earliest id and the enabled state, and report how many merged.
- **User Benefit:** Cleaner rule list and no duplicated matches.
- **Technical Implementation:** Pure dedupe function; user-initiated repair action (auto-dedupe on import only).
- **Dependencies:** R02-F23.
- **Resource Impact:** Smaller snapshot.
- **Privacy and Security:** Never merges rules with different types or actions.
- **Testing Requirements:** Fixture with duplicates of both kinds → merged correctly; non-duplicates untouched.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F27 — Conflict detection surfaced as repair items

- **Purpose:** Conflicting custom rules exist in the product already (`RuleConflictReport`), but nothing turns a conflict into an actionable item.
- **Functionality:** Conflicts become repair items with the two rules, the resolution that applies, and a one-tap fix.
- **User Benefit:** The user can see why a rule "does not work".
- **Technical Implementation:** Existing conflict report + repair item model (R05-F19).
- **Dependencies:** R05-F19, R02-F25.
- **Resource Impact:** None.
- **Privacy and Security:** No automatic rule changes without confirmation.
- **Testing Requirements:** Test a known allow/block conflict produces one item with the correct winner.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R05-F28 — Interrupted-restore recovery

- **Purpose:** A restore that fails midway can leave settings applied and rules not, or vice versa.
- **Functionality:** Restore is applied in a single logical transaction with a recorded plan; on failure it can be resumed or rolled back to the pre-restore snapshot.
- **User Benefit:** A failed restore never leaves a half-configured app.
- **Technical Implementation:** Pre-restore snapshot (R04-F05) + plan idempotency; `RestorePlanner` already refuses unsafe input.
- **Dependencies:** R04-F05, existing restore.
- **Resource Impact:** One extra snapshot file during restore.
- **Privacy and Security:** Pre-restore snapshot is app-private and deleted after success.
- **Testing Requirements:** Inject failure mid-restore; assert either full application or full rollback.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified (logic).

### R05-F29 — Post-migration verification

- **Purpose:** A migration that "succeeds" can still leave counts wrong or rows missing.
- **Functionality:** After migration, verify row counts per table against pre-migration counts and required invariants; on mismatch, report and offer the preserved backup.
- **User Benefit:** Silent data loss is caught at upgrade time.
- **Technical Implementation:** Count capture before/after in the migration wrapper (R01-F19).
- **Dependencies:** R01-F19.
- **Resource Impact:** Two `COUNT(*)` per table (fast).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test that a drop-row migration is detected.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android runtime).

### R05-F30 — Recovery of a stalled worker

- **Purpose:** A worker killed mid-run can leave a "running" marker that blocks future runs.
- **Functionality:** Runs are guarded by a start/end marker with a staleness timeout; a stale marker is cleared and the run retried once.
- **User Benefit:** Maintenance resumes instead of silently stopping.
- **Technical Implementation:** Marker in DataStore/snapshot with monotonic timestamp (R04-F24).
- **Dependencies:** R04-F24.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Stale marker cleared; fresh marker blocks; retried once only.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F31 — Duplicate update artefact cleanup

- **Purpose:** Failed or superseded update downloads accumulate in app storage.
- **Functionality:** Retain the current candidate plus one previous artefact; delete older ones, reporting space reclaimed.
- **User Benefit:** Storage stays bounded even with frequent update checks.
- **Technical Implementation:** Cleanup in `UpdateFileStore` on start; sizes reported with `NumFormat.bytes`.
- **Dependencies:** Existing update store.
- **Resource Impact:** Positive.
- **Privacy and Security:** Only app-private files.
- **Testing Requirements:** Test retention policy and that the current candidate is never deleted.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F32 — Recovery from notification-channel removal

- **Purpose:** A user can delete the app's notification channel, after which notifications silently fail and the service becomes invisible.
- **Functionality:** Detect missing channel on start/resume, recreate it at the original importance, and if it cannot be restored, show an in-app banner explaining the consequence.
- **User Benefit:** Never an invisible foreground service.
- **Technical Implementation:** Channel check in the notifier (R02-F47); typed `NotificationUnavailable` state.
- **Dependencies:** R02-F47.
- **Resource Impact:** None.
- **Privacy and Security:** No workaround that hides the service.
- **Testing Requirements:** Device test deleting the channel.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R05-F33 — Recovery guidance for revoked VPN consent

- **Purpose:** If VPN consent is revoked (always-on VPN turned off, permission withdrawn), the app retries and fails without explaining.
- **Functionality:** Detect the specific failure, stop retrying, and show a single guided notice naming the exact system screen.
- **User Benefit:** The user can restore protection in one step.
- **Technical Implementation:** `VpnStartFailure` category + guidance text; no auto-retry for this class (R05-F02).
- **Dependencies:** R05-F02, R04-F28.
- **Resource Impact:** Positive (no retry loop).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Device test revoking consent.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R05-F34 — Recovery from another VPN holding the tunnel

- **Purpose:** Coexistence failure is common on devices with a work VPN; the app retries endlessly.
- **Functionality:** Classify as `UPSTREAM_DOWN`-equivalent permanent-until-change, pause, and resume on connectivity/VPN state change.
- **User Benefit:** Clear explanation and automatic recovery when the other VPN disconnects.
- **Technical Implementation:** Typed failure + resume policy (R05-F24).
- **Dependencies:** R05-F24.
- **Resource Impact:** Positive.
- **Privacy and Security:** Android prohibits two VPNs; the app must not attempt workarounds.
- **Testing Requirements:** Device test with a second VPN active.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R05-F35 — Clock-skew detection for TLS failures

- **Purpose:** A wrong device clock breaks certificate validation, and the failure looks like "TLS error" forever.
- **Functionality:** When TLS handshake failures cluster with certificate-time errors, advise checking the device date/time.
- **User Benefit:** The actual cause is named.
- **Technical Implementation:** `DnsFailureDiagnostics` already classifies TLS; add a check of certificate validity window when a `CertificateExpiredException`/`NotYetValid` appears, plus a start-time sanity check.
- **Dependencies:** Existing diagnostics.
- **Resource Impact:** None.
- **Privacy and Security:** No trust bypass is ever offered — advice only.
- **Testing Requirements:** Unit test with a mocked clock-skew error; assert advice text and that no insecure fallback appears.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F36 — Incident replay from sanitised logs

- **Purpose:** Diagnosing a recovery failure needs the sequence, not a single line.
- **Functionality:** A debug-only export of the last incident's typed events (class, stage, action, outcome) with no user data.
- **User Benefit:** Precise bug reports.
- **Technical Implementation:** Incident buffer fed by recovery actions; export through the existing export mechanism.
- **Dependencies:** R05-F06, R01-F24.
- **Resource Impact:** Bounded buffer.
- **Privacy and Security:** Typed events only; no domains/packages; explicit export.
- **Testing Requirements:** Test the buffer content contains no user string.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F37 — Global recovery cap per hour

- **Purpose:** Individual components are capped, but several recovering at once can still create a storm.
- **Functionality:** A global cap on recovery actions per hour; beyond it, all components enter paused-with-notice until the window resets.
- **User Benefit:** A pathological device state cannot produce endless work.
- **Technical Implementation:** Global limiter in `core/recovery/RecoveryGovernor.kt` (pure).
- **Dependencies:** R05-F05.
- **Resource Impact:** Positive.
- **Privacy and Security:** Pausing recovery never disables filtering.
- **Testing Requirements:** Test the cap and the reset; test that filtering continues while recovery is paused.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F38 — Silent-bypass disclosure

- **Purpose:** Apps that use their own DoH/QUIC bypass the tunnel; claiming "all ads blocked" is false for them.
- **Functionality:** Detect likely bypass (no DNS queries from an installed app that has network traffic — where observable) and disclose the limitation in plain text rather than claiming coverage.
- **User Benefit:** Honest expectations, which the product already commits to.
- **Technical Implementation:** Extend `BypassVisibility` (existing) using local counters only; no packet inspection.
- **Dependencies:** Existing `core/dns/BypassVisibility.kt`.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Cannot see other apps' payloads; disclosure is based on absence of DNS.
- **Testing Requirements:** Test that the condition is only asserted with sufficient evidence (no false accusation).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F39 — Failure-mode catalogue with test mapping

- **Purpose:** Recovery behaviour is only as good as its coverage, and coverage is undocumented.
- **Functionality:** A catalogue: failure mode → class → ladder action → test that proves it.
- **User Benefit:** Gaps are visible before users find them.
- **Technical Implementation:** `docs/quality/FAILURE_MODES.md`; a check that every entry references an existing test.
- **Dependencies:** R05-F01, R05-F02.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Script asserts referenced tests exist.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F40 — Recovery effectiveness metrics

- **Purpose:** "Self-healing" is a claim; it needs a number.
- **Functionality:** Track incidents opened, actions attempted, actions verified successful, and the median time to recovery — with an insufficient-sample gate.
- **User Benefit:** Recovery quality can be judged, not assumed.
- **Technical Implementation:** Counters feeding `docs/quality/METRICS.md` (R02-F50) and diagnostics.
- **Dependencies:** R05-F08, R04-F27.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Counts only.
- **Testing Requirements:** Test that low-sample results report "insufficient data".
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F41 — Bounded recovery work queue

- **Purpose:** Recovery actions queued during an outage can pile up and then all run at once.
- **Functionality:** A bounded, de-duplicated recovery queue (one pending action per component) with coalescing.
- **User Benefit:** No burst of redundant work when the network returns.
- **Technical Implementation:** Map keyed by component with a single pending action; bounded by component count.
- **Dependencies:** R05-F37.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Queue coalescing test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F42 — Recovery idempotency contract

- **Purpose:** A retried recovery action must be safe to repeat, or it becomes a source of damage.
- **Functionality:** Every recovery action declares idempotency; the ladder refuses non-idempotent actions on retry.
- **User Benefit:** No duplicated side effects (e.g. double file deletion, double notification).
- **Technical Implementation:** Action metadata + ladder check; tests per action.
- **Dependencies:** R05-F02.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Applying each action twice yields the same state.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F43 — Recovery of interrupted statistics batch

- **Purpose:** A force-stop between batch write and flush loses the buffered rows (accepted) but can also lose the counter increments.
- **Functionality:** Counters are persisted independently of the row buffer, so totals survive even when rows are lost; the loss is accounted.
- **User Benefit:** Totals remain accurate to the query, not to the batch.
- **Technical Implementation:** Separate counter path (existing daily stats) written on a shorter interval; buffer loss counted.
- **Dependencies:** R02-F33, R04-F40.
- **Resource Impact:** Slightly more frequent small writes.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Simulated crash between buffer and flush: totals intact, loss counter set.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android runtime).

### R05-F44 — Post-update crash-loop guidance

- **Purpose:** A new version that crashes on start leaves the user with no path back.
- **Functionality:** If an unclean-start counter rises immediately after a version change, surface guidance: safe mode, export data, reinstall the previous signed APK (the app already links to releases).
- **User Benefit:** A recoverable upgrade instead of a bricked app.
- **Technical Implementation:** Version recorded in the start marker (R04-F15); guidance text in the existing update screen context.
- **Dependencies:** R04-F15.
- **Resource Impact:** None.
- **Privacy and Security:** Points to the project's own signed releases only.
- **Testing Requirements:** Test the version-change detection and guidance state.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F45 — Recovery scenario suite in CI

- **Purpose:** Recovery logic is the kind of code that is written once and never exercised.
- **Functionality:** A CI job running the recovery scenarios (fault injection → expected ladder actions → verified outcome) on every change to `core/recovery`.
- **User Benefit:** Recovery keeps working as the code evolves.
- **Technical Implementation:** JUnit tests tagged `recovery`; included in the standalone harness.
- **Dependencies:** R04-F12, R05-F02.
- **Resource Impact:** CI time only.
- **Privacy and Security:** Asserts the no-plaintext-failover invariant on every run.
- **Testing Requirements:** The suite itself is the requirement; must fail when the ladder is deliberately broken.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F46 — Recovery documentation for operators

- **Purpose:** The behaviour after a failure must be explainable to a user who asks "why did it stop?".
- **Functionality:** A user-facing explanation table (what happened, what the app did, what to do) kept in sync with the code's classes.
- **User Benefit:** Support answers without engineering involvement.
- **Technical Implementation:** Generated from the same enums as the code (R05-F01) to prevent drift.
- **Dependencies:** R05-F01.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Generator test: every class has an explanation.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F47 — Recovery observability in the notification

- **Purpose:** During a recovery the notification is the only surface the user sees.
- **Functionality:** Notification states for "recovering", "degraded", "paused" distinct from "active" and "off", with a single action.
- **User Benefit:** The user knows what is happening without opening the app.
- **Technical Implementation:** Extends `NotificationText.forState` (R03-F21) with recovery states from the state machine.
- **Dependencies:** R03-F21, R04-F43.
- **Resource Impact:** None.
- **Privacy and Security:** Truthful status; no overstatement.
- **Testing Requirements:** Text test per state, including the transition ordering.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F48 — Recovery of the intelligence audit trail

- **Purpose:** Agent/detector health is in memory; a restart erases the history that explains isolation.
- **Functionality:** Persist the last N health transitions (bounded) so post-restart diagnostics show which component was isolated and why.
- **User Benefit:** Recoverable context after a restart.
- **Technical Implementation:** Bounded persistent ring (JSON file via `AtomicFileStore`), typed records only.
- **Dependencies:** R04-F05, R03-F26.
- **Resource Impact:** A few KB.
- **Privacy and Security:** Component ids and counters only.
- **Testing Requirements:** Round-trip test; bound test.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F49 — Fail-safe defaults audit

- **Purpose:** Recovery decisions fall back to defaults; a default that is more permissive than the user's choice would be a silent downgrade.
- **Functionality:** An audit that every fallback default (settings, mode, lists) is at least as protective as the shipping default, with a test per fallback.
- **User Benefit:** Recovery can never weaken protection silently.
- **Technical Implementation:** Table of fallbacks in `docs/quality/FAIL_SAFE_DEFAULTS.md`; tests assert each.
- **Dependencies:** R05-F12, R05-F20.
- **Resource Impact:** None.
- **Privacy and Security:** Direct.
- **Testing Requirements:** One test per fallback; a new fallback without a test fails review.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R05-F50 — Recovery readiness review per release

- **Purpose:** Without a release check, recovery paths rot exactly like tests do.
- **Functionality:** A per-release checklist: recovery suite green, failure-mode catalogue current, fallback audit current, chaos checklist (R04-F49) executed.
- **User Benefit:** Ships with recovery that is known to work.
- **Technical Implementation:** Release checklist in the PR template (R01-F49) plus recorded results.
- **Dependencies:** R05-F45, R04-F49.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Checklist recorded; no release claim without it.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

---

## Round 05 gate self-check

| Gate | Result |
|---|---|
| Exactly 50 unique records | ✅ R05-F01 … R05-F50 |
| Duplicate check vs R01–R04 | ✅ R04 detects and survives failures; R05 decides and verifies recovery. Scoped overlaps: R05-F10 schedules re-probes that R04-F03's breaker only gates; R05-F20 adds escalation levels above R04-F44's safe mode; R05-F16 applies R04-F03's mechanism to detectors |
| Claims about today | ✅ built on measured facts: `DnsFailureDiagnostics` categories exist, `RuleConflictReport` exists, `BypassVisibility` exists, no recovery policy exists |
| Encryption invariant | ✅ F02, F22, F45 each assert that no path can select plaintext when the user chose encryption |
| Dependencies | ✅ none new |
| Privacy review | ✅ F06, F18, F36, F47 restricted to typed fields; F38 refuses to overstate coverage |
| Resource impact | ✅ 12 items net-positive; five are debug-only or CI-only |
| Testing criteria | ✅ the recovery items are JVM-testable by design; six need a device |
| Implementation status honest | ✅ 1 Implemented (F03), 49 Proposed |
