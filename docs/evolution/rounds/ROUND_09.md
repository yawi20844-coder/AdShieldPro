# Round 09 — Storage management and data efficiency

**Round purpose:** keep five tables, two caches and a set of files from becoming the reason a user
uninstalls the app — and make deletion a policy that protects what matters instead of a blunt age
cutoff.

**Measured starting point (2026-12-09):**
`AdShieldRepository.enforceLogRetentionPolicy()` deletes by **age only** (`logRetentionDays`, 1–90),
and it is the only retention control in the app. There is no size cap, no storage accounting, no
projection of growth, no pre-flight free-space check, no `VACUUM`/`ANALYZE` policy, and no statement
of what is stored where or for how long. `AppBlockTally` and the daily tables are pruned with the same
age cutoff as the query log, so a security-relevant blocked query expires exactly as fast as a
routine allowed one.

**Already owned elsewhere:** atomic writes (R04-F05), orphan/temp cleanup (R05-F15), crash-journal
bounds (R04-F14), memory budgets (R06), DB page-size tuning (R06-F12), export streaming (R06-F21),
update-artifact retention (R05-F31). This round adds **size, quota, integrity and disclosure** on top.

---

### R09-F01 — Storage accounting per component

- **Purpose:** No one can say how many bytes each component occupies, so growth cannot be attributed.
- **Functionality:** Per-component byte tally: query log, daily stats, per-app tallies, evidence, custom rules, filter sources, update artifacts, temp files.
- **User Benefit:** Storage growth becomes attributable and controllable.
- **Technical Implementation:** `core/storage/StorageUsage.kt` (pure model) fed by table size queries and a directory walk; rendered in diagnostics.
- **Dependencies:** None.
- **Resource Impact:** One measurement pass, on demand only.
- **Privacy and Security:** Sizes only — no names.
- **Testing Requirements:** Sum matches an independent measurement in a fixture; measurement path performs no writes.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified (model); Conditional (Android measurement).

### R09-F02 — Retention quota planner (age + size, with protected classes)

- **Purpose:** Age alone cannot bound storage, and it deletes the most valuable rows (blocked and security-relevant) exactly as fast as the least valuable ones.
- **Functionality:** Given per-class usage and policy (total byte cap, per-class caps, protected floors, age cutoffs), produce an explicit deletion plan: what to delete, how much, which classes are protected, and whether the cap was actually met.
- **User Benefit:** Storage stays bounded without losing the history that explains protection.
- **Technical Implementation:** `core/storage/RetentionPlanner.kt` (pure, deterministic); the repository executes the plan; the planner never proposes deleting below a protected floor and reports a shortfall when the cap cannot be met honestly.
- **Dependencies:** FX-02 (log write policy), existing retention.
- **Resource Impact:** Positive (bounds storage).
- **Privacy and Security:** Protection of security-relevant rows is a policy decision expressed in code and tested, not a side effect.
- **Testing Requirements:** Age pass, size pass, protected-floor test, shortfall test, idempotency test. **Implemented and tested in this round.**
- **Priority:** Critical
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R09-F03 — Dual-control retention setting

- **Purpose:** The current setting is days-only (1–90); users have no way to bound storage or to express "keep blocked events longer".
- **Functionality:** Two settings: retention days (as today) and a storage cap; blocked/security rows keep a separate, longer minimum.
- **User Benefit:** Control over both time and space, without weakening transparency.
- **Technical Implementation:** Extend the existing settings model; defaults preserve today's behaviour exactly.
- **Dependencies:** R09-F02.
- **Resource Impact:** None.
- **Privacy and Security:** A user asking for less retention must get it immediately — asserted.
- **Testing Requirements:** Setting→plan test; "keep nothing" honoured immediately.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F04 — Retention transparency ("what was deleted")

- **Purpose:** Silent deletion of history makes statistics unexplainable.
- **Functionality:** A bounded, counters-only record of the last pruning: rows deleted per class, bytes reclaimed, reason (age/size/cap).
- **User Benefit:** The app can explain why history is shorter than expected.
- **Technical Implementation:** Counters written by the planner executor; shown in diagnostics.
- **Dependencies:** R09-F02.
- **Resource Impact:** Negligible (bounded).
- **Privacy and Security:** Counts only.
- **Testing Requirements:** Counter accuracy test per reason.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F05 — Growth projection with warning

- **Purpose:** Users discover a storage problem only when the device complains.
- **Functionality:** Project days-until-cap from recent daily growth and show a notice when the projection crosses the cap within a stated horizon.
- **User Benefit:** Early, actionable warning instead of a surprise.
- **Technical Implementation:** Pure projection in `core/storage/GrowthProjection.kt` with an insufficient-data state (same discipline as `DetectionMetrics`).
- **Dependencies:** R09-F01.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Projection with synthetic series; refusal to project below minimum history.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F06 — Space reclamation after large deletions

- **Purpose:** Deleting rows does not return space to the filesystem; the database keeps the pages.
- **Functionality:** After a prune that frees more than a threshold, run `VACUUM` (or incremental vacuum) at a safe moment and record the reclaimed bytes.
- **User Benefit:** Storage actually shrinks after pruning.
- **Technical Implementation:** Maintenance task, charging-gated (R08-F04); `auto_vacuum=INCREMENTAL` evaluated against measurement.
- **Dependencies:** R09-F02, R08-F04.
- **Resource Impact:** One-time I/O cost, gated to charging.
- **Privacy and Security:** No effect.
- **Testing Requirements:** File size before/after on a synthetic DB; no vacuum during active logging (asserted).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android runtime).

### R09-F07 — Checkpoint after bulk deletes

- **Purpose:** Large deletes leave a large WAL that is later flushed at an uncontrolled moment.
- **Functionality:** Trigger a WAL checkpoint after a bulk deletion, bounded, then verify WAL size dropped.
- **User Benefit:** Predictable I/O instead of a surprise stall.
- **Technical Implementation:** `PRAGMA wal_checkpoint(TRUNCATE)` in the maintenance task.
- **Dependencies:** R09-F06.
- **Resource Impact:** Bounded I/O.
- **Privacy and Security:** No effect.
- **Testing Requirements:** WAL size assertion in a fixture.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android runtime).

### R09-F08 — Evidence compaction by subject

- **Purpose:** The same subject accumulates many similar evidence records across analyses.
- **Functionality:** Compact repeated evidence for the same subject into one record with an occurrence count and first/last timestamps, preserving weight semantics.
- **User Benefit:** Findings stay explainable at a fraction of the storage.
- **Technical Implementation:** Pure compaction in `core/evidence/EvidenceCompaction.kt`; applied on write beyond a threshold.
- **Dependencies:** Existing evidence model.
- **Resource Impact:** Positive.
- **Privacy and Security:** Compaction must not lose the distinction between OBSERVED and HYPOTHESIS — asserted.
- **Testing Requirements:** Compaction preserves kind/polarity and confidence math; differential test on confidence before/after.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F09 — Staging directory layout and cleanup on failure

- **Purpose:** Interrupted downloads and exports leave artefacts with no owner.
- **Functionality:** Fixed staging layout (`staging/<component>/<id>.part`), swept on start and on failure, with counts reported.
- **User Benefit:** No accumulating junk.
- **Technical Implementation:** Extends `AtomicFileStore` conventions (R04-F05).
- **Dependencies:** R04-F05.
- **Resource Impact:** Positive.
- **Privacy and Security:** Staged files are app-private and never world-readable.
- **Testing Requirements:** Sweep test keeps live files and removes stale ones.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F10 — Store each domain once across list sources

- **Purpose:** Multiple lists overlap heavily; storing per-source duplicates inflates both memory and disk.
- **Functionality:** One domain row with a set of source ids (or a bitset), so overlapping domains cost one entry.
- **User Benefit:** Smaller database and faster updates for the same coverage.
- **Technical Implementation:** Snapshot storage already deduplicates in memory; persist the same way (R06-F05 representation).
- **Dependencies:** R06-F05.
- **Resource Impact:** Positive.
- **Privacy and Security:** Per-domain source attribution must remain answerable (which list blocked it) — asserted.
- **Testing Requirements:** Migration test with overlapping sources; attribution preserved.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F11 — Asset size budget and compression audit

- **Purpose:** Bundled assets (suffix table, default lists, profiles) are part of every install.
- **Functionality:** Record per-asset size, set a budget, and audit compression (e.g. gzip for text assets) with measured effect.
- **User Benefit:** Smaller install and faster updates.
- **Technical Implementation:** Build-time size report; asset reader supports compressed assets.
- **Dependencies:** R02-F06.
- **Resource Impact:** Positive (install size).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Size report in CI; decompression correctness test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F12 — Export retention and share cleanup

- **Purpose:** Exported configuration files can accumulate in app storage when shared by file.
- **Functionality:** Keep only the latest N exports in app-private storage; delete after a successful share/SAF write with a stated window.
- **User Benefit:** No storage creep from exports.
- **Technical Implementation:** Export use case cleanup; `FileProvider` files tracked.
- **Dependencies:** Existing export.
- **Resource Impact:** Positive.
- **Privacy and Security:** Export files contain configuration; lifetime is minimized and disclosed.
- **Testing Requirements:** Retention test; cleanup-after-share test.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F13 — Database size cap with automatic pruning

- **Purpose:** Even with retention, an unusual traffic pattern can grow the DB beyond a device's comfort.
- **Functionality:** A hard size cap that triggers the planner (R09-F02) with size as the reason, before the age cutoff would act.
- **User Benefit:** Storage never runs away.
- **Technical Implementation:** Cap input to the planner from settings; enforcement in the maintenance path.
- **Dependencies:** R09-F02.
- **Resource Impact:** Positive.
- **Privacy and Security:** Pruning may shorten history; the reason is recorded (R09-F04).
- **Testing Requirements:** Cap-triggered plan test; reason recorded.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F14 — Pre-flight free-space check before large writes

- **Purpose:** Exporting, restoring or downloading a large list onto a nearly full device fails halfway.
- **Functionality:** Estimate required bytes and refuse with a specific message before starting, or proceed with a warning when the estimate is uncertain.
- **User Benefit:** Clear failure before damage instead of a partial operation.
- **Technical Implementation:** `core/storage/FreeSpaceCheck.kt` (pure: required vs available vs reserve).
- **Dependencies:** R09-F15.
- **Resource Impact:** None.
- **Privacy and Security:** Refusal text must not reveal file paths.
- **Testing Requirements:** Table test across available/required/reserve combinations.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F15 — Free-space reserve policy

- **Purpose:** An app that fills the last megabyte breaks unrelated device functions.
- **Functionality:** Never consume below a stated reserve; enforce in the planner and the write paths for logs/evidence/artifacts.
- **User Benefit:** The device stays usable.
- **Technical Implementation:** Reserve constant (e.g. 100 MB or 2% of free) in `FreeSpaceCheck`.
- **Dependencies:** R09-F14.
- **Resource Impact:** Bounds usage.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test that logging stops at the reserve and filtering continues.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F16 — Coarse history kept beyond row retention

- **Purpose:** Users lose all trend information when rows expire, even though aggregates are tiny.
- **Functionality:** Keep daily aggregates longer than individual rows (e.g. 400 days), clearly labelled as aggregates.
- **User Benefit:** Long-term trends without long-term browsing history.
- **Technical Implementation:** Existing `daily_stats` table retained on a separate schedule; per-app tallies still expire with rows.
- **Dependencies:** R09-F02.
- **Resource Impact:** Tiny (one row per day).
- **Privacy and Security:** Aggregates contain no domains; per-app data still expires — asserted.
- **Testing Requirements:** Test that aggregates survive while rows are pruned; per-app data still pruned.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F17 — Log row size reduction

- **Purpose:** Each log row stores several strings that are repeated across rows.
- **Functionality:** Normalise `sourceList`, `category`, `protocolUsed` into small enumerated ids, keeping a lookup for display.
- **User Benefit:** Less storage for the same information.
- **Technical Implementation:** Column type change with a migration and a display mapping.
- **Dependencies:** R01-F19.
- **Resource Impact:** Positive (fewer bytes/row).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Migration test; display parity test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F18 — Domain storage strategy for statistics

- **Purpose:** Full hostnames are stored per row; most queries share a registrable domain.
- **Functionality:** Store the full host where it is the blocking key, plus a compact registrable-domain reference, so repeated subdomains cost less.
- **User Benefit:** Smaller history for the same explanatory value.
- **Technical Implementation:** Uses the suffix logic (R02-F06); display reconstructs what is stored (never invents the full host).
- **Dependencies:** R02-F06.
- **Resource Impact:** Positive.
- **Privacy and Security:** Coarsening reduces data precision — a privacy gain that must be disclosed, and the activity screen must not claim to show the exact host when only the parent is kept.
- **Testing Requirements:** Round-trip display test; disclosure test; storage measurement.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F19 — Id monotonicity and reuse safety

- **Purpose:** Auto-generated ids and deletes can lead to id reuse assumptions in caches or exports.
- **Functionality:** Verify ids are never reused in a way that could attach old evidence to a new row; document the guarantee.
- **User Benefit:** No cross-record confusion in history or evidence links.
- **Technical Implementation:** Use `AUTOINCREMENT` semantics where reuse would be harmful; test.
- **Dependencies:** R01-F19.
- **Resource Impact:** None.
- **Privacy and Security:** Prevents evidence pointing at the wrong subject.
- **Testing Requirements:** Delete-then-insert test asserting no reuse.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F20 — Referential integrity audit

- **Purpose:** Evidence references findings, tallies reference days; dangling references produce unexplainable UI states.
- **Functionality:** A periodic check for orphan references and a repair that removes orphans with a count.
- **User Benefit:** No broken links in the UI.
- **Technical Implementation:** Query-based audit in the maintenance task.
- **Dependencies:** R09-F02.
- **Resource Impact:** Bounded query cost.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Fixture with orphans → repaired and counted.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android runtime).

### R09-F21 — `ANALYZE` after bulk deletes

- **Purpose:** Query plans degrade after large deletions because statistics are stale.
- **Functionality:** Run `ANALYZE` after a bulk prune and record the effect on query plans.
- **User Benefit:** Screens stay fast after pruning.
- **Technical Implementation:** Maintenance step, charging-gated.
- **Dependencies:** R09-F06.
- **Resource Impact:** Bounded I/O.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Query-plan comparison before/after.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android runtime).

### R09-F22 — Data directory inventory

- **Purpose:** "What does this app store?" is currently unanswerable without reverse-engineering.
- **Functionality:** A published inventory: table/file, purpose, retention, sensitivity, and whether it leaves the device (never, by default).
- **User Benefit:** Verifiable privacy posture.
- **Technical Implementation:** `docs/security/DATA_INVENTORY.md`, checked against the schema in a test that fails when a new table lacks an entry.
- **Dependencies:** R06-F48.
- **Resource Impact:** None.
- **Privacy and Security:** Direct.
- **Testing Requirements:** Schema-vs-document completeness test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F23 — User-visible storage breakdown

- **Purpose:** Users see one number ("app data") and cannot tell what is large.
- **Functionality:** A read-only breakdown by component with a "clear" action per scope where safe.
- **User Benefit:** Informed cleanup.
- **Technical Implementation:** Diagnostics screen section reading R09-F01.
- **Dependencies:** R09-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Clearing scopes are explicit and never clear custom rules by accident.
- **Testing Requirements:** Rendering test; scope-clear test preserves rules.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F24 — Granular history clearing

- **Purpose:** The only clear action wipes all statistics and logs together.
- **Functionality:** Separate scopes: allowed-query rows, blocked-query rows, per-app tallies, daily aggregates; each independent.
- **User Benefit:** Users can remove browsing traces while keeping protection evidence.
- **Technical Implementation:** DAO methods per scope + a confirmation model; no change to filtering.
- **Dependencies:** R09-F02.
- **Resource Impact:** Positive (user-driven).
- **Privacy and Security:** A privacy action must be immediate and complete for its scope — asserted.
- **Testing Requirements:** Per-scope deletion test; nothing outside the scope changes.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F25 — Backup size estimate before export

- **Purpose:** The user cannot tell whether an export will be small or large.
- **Functionality:** Estimate the export size from the configuration and show it before writing.
- **User Benefit:** Predictable export behaviour, and it feeds the free-space check.
- **Technical Implementation:** Estimate function in the export use case using the same encoder.
- **Dependencies:** R09-F14.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Estimate within a tolerance of the real size for fixtures.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F26 — Restore space pre-flight

- **Purpose:** A restore can need more space than is available after staging.
- **Functionality:** Check before staging and report a specific reason on failure.
- **User Benefit:** No half-restore caused by a full disk.
- **Technical Implementation:** R09-F14 applied to the restore path (which already plans before applying).
- **Dependencies:** R09-F14, R05-F28.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Insufficient-space test produces the refusal, not a partial apply.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F27 — Snapshot reuse instead of rebuilding when unchanged

- **Purpose:** Unchanged lists are re-parsed and re-stored on each sync cycle, costing I/O and battery.
- **Functionality:** Compare the fetched content hash with the stored one; skip parsing and storage entirely when identical.
- **User Benefit:** Faster, cheaper syncs.
- **Technical Implementation:** Content hash from the conditional-GET path (R07-F18).
- **Dependencies:** R07-F18.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Unchanged-content test asserts zero writes.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F28 — Copy-on-write snapshot persistence

- **Purpose:** Persisting a new snapshot writes a full copy even when most rules are unchanged.
- **Functionality:** Store rule blocks and reference unchanged blocks from the previous snapshot.
- **User Benefit:** Much less write amplification on list updates.
- **Technical Implementation:** Block-based storage with reference counting; measured before adoption.
- **Dependencies:** R06-F05.
- **Resource Impact:** Positive if measurement supports it.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Reconstruction equality test; space measurement; no change without evidence.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Experimental

### R09-F29 — Tombstone compaction for deleted custom rules

- **Purpose:** Deleted rules may leave tombstones or stale references in exports and conflict reports.
- **Functionality:** Compact tombstones after a window, preserving id non-reuse guarantees.
- **User Benefit:** Clean exports and no phantom conflicts.
- **Technical Implementation:** Maintenance step with a documented window.
- **Dependencies:** R09-F19.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Compaction test; export contains no tombstones.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F30 — Evidence receipt chain storage efficiency

- **Purpose:** Hash-chained receipts are security evidence and must stay, but their storage should be bounded and efficient.
- **Functionality:** Fixed-width binary encoding with a documented cap; verify chain integrity after any compaction.
- **User Benefit:** Tamper evidence without unbounded growth.
- **Technical Implementation:** Encoding change with verification-on-read; cap enforced by R09-F02 as a protected class.
- **Dependencies:** R09-F02.
- **Resource Impact:** Positive.
- **Privacy and Security:** Compaction must never break chain verification — asserted.
- **Testing Requirements:** Chain verification after compaction; cap test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F31 — Sparse storage for per-app tallies

- **Purpose:** Apps that queried once still create a row per day.
- **Functionality:** Skip rows below a minimum (e.g. ≥2 queries) and fold the remainder into the aggregate, keeping totals exact.
- **User Benefit:** Smaller tables with unchanged totals.
- **Technical Implementation:** Write policy in the tally path; totals remain in `daily_stats`.
- **Dependencies:** R09-F02.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect on totals; the app list shows "minor activity" rather than rows that were never written.
- **Testing Requirements:** Totals unchanged test; row-count reduction measured.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F32 — Write-amplification budget

- **Purpose:** Each logical write may touch indexes, WAL and the file system; the total is unmeasured.
- **Functionality:** Measure bytes written per 1,000 logged queries and set a budget.
- **User Benefit:** Directly bounds flash wear and battery.
- **Technical Implementation:** Measurement in the soak harness plus device measurement for the real path.
- **Dependencies:** R08-F01.
- **Resource Impact:** Informs configuration.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded numbers; budget breach fails the gate.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional.

### R09-F33 — Storage regression test in CI

- **Purpose:** Storage growth is invisible until a device complains.
- **Functionality:** Synthetic 1M-row workload; assert final DB size and growth per 100k rows stay within budget.
- **User Benefit:** Regressions are caught before release.
- **Technical Implementation:** Extend the soak harness (R04-F13) with size assertions.
- **Dependencies:** R04-F13.
- **Resource Impact:** CI only.
- **Privacy and Security:** Synthetic data only.
- **Testing Requirements:** Budget breach fails.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs a SQLite runtime in CI; the pure planner is already covered).

### R09-F34 — Storage budget review per release

- **Purpose:** Budgets drift without review.
- **Functionality:** Per-release check of the storage report against budgets, with changes justified.
- **User Benefit:** Storage stays under control.
- **Technical Implementation:** Release checklist entry with numbers.
- **Dependencies:** R09-F33.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded review.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F35 — "Keep nothing" mode

- **Purpose:** Some users want filtering with no stored history at all.
- **Functionality:** A mode that disables all logging and per-app tallies while keeping session counters in memory and filtering intact.
- **User Benefit:** Maximum privacy with no functional loss in blocking.
- **Technical Implementation:** Existing `detailedDnsLoggingEnabled` extended to cover tallies; the planner respects the mode.
- **Dependencies:** Existing settings.
- **Resource Impact:** Positive.
- **Privacy and Security:** The mode must be exact: no rows written, verified by test.
- **Testing Requirements:** Test that zero rows are inserted while counters still update in memory.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F36 — Secure deletion expectations documented honestly

- **Purpose:** Deleting a SQLite row does not wipe bytes from flash; claiming otherwise would be false.
- **Functionality:** Document the limits, offer an optional `secure_delete` trade-off (with its cost) rather than implying a guarantee.
- **User Benefit:** Users are not misled about deletion.
- **Technical Implementation:** `docs/security/RETENTION.md` + optional pragma behind an advanced setting.
- **Dependencies:** R09-F22.
- **Resource Impact:** `secure_delete` costs write throughput; off by default.
- **Privacy and Security:** Honesty about a limitation is the requirement.
- **Testing Requirements:** Document states the limitation; pragma behaviour tested.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F37 — Rejected: store full DNS response payloads for debugging

- **Purpose:** It is tempting to keep raw answers to diagnose issues.
- **Functionality:** **Not implemented.** The proposal would store full DNS payloads, which disclose browsing content, grow quickly, and provide value only to developers.
- **User Benefit:** Avoiding a serious privacy regression; the alternative (typed counters and validator verdicts) explains most defects without content.
- **Technical Implementation:** Recorded as rejected with the reasoning above; diagnostics store verdict categories and counts instead.
- **Dependencies:** —
- **Resource Impact:** Would have been negative.
- **Privacy and Security:** Rejected precisely because it would collect private browsing content.
- **Testing Requirements:** A test asserts no table stores raw query/response bytes.
- **Priority:** Low
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R09-F38 — Cache storage policy: memory only

- **Purpose:** Someone will eventually propose persisting the DNS cache to disk for "faster cold start".
- **Functionality:** An explicit decision that DNS answers are **never** persisted, with the reasoning (privacy, staleness, cache-poisoning persistence) recorded as an ADR and enforced by an auditor rule.
- **User Benefit:** Protects privacy and DNS integrity from a plausible-sounding optimisation.
- **Technical Implementation:** ADR + `CodeAuditor` rule forbidding cache serialisation.
- **Dependencies:** R01-F39.
- **Resource Impact:** None.
- **Privacy and Security:** Direct.
- **Testing Requirements:** Auditor rule; ADR present.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F39 — App label/icon cache bounds

- **Purpose:** Per-app display names and icons can be cached for statistics; unbounded caches grow with install churn.
- **Functionality:** Bound the label cache and avoid icons entirely (typography-based UI).
- **User Benefit:** No storage creep from app churn.
- **Technical Implementation:** Cap in the attribution cache (R06-F31); no icon caching.
- **Dependencies:** R06-F31.
- **Resource Impact:** Positive.
- **Privacy and Security:** Labels are local metadata; no transmission.
- **Testing Requirements:** Bound test.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F40 — Single source of truth for retention constants

- **Purpose:** Retention values are scattered (7-day default, 1–90 clamp, 7-day app-stats retention in `AppPrivacySummary`).
- **Functionality:** One constants object used by every path, with tests asserting no other literal exists.
- **User Benefit:** No path silently retaining longer than the user asked.
- **Technical Implementation:** `core/storage/RetentionConstants.kt`; grep gate for stray literals.
- **Dependencies:** R09-F02.
- **Resource Impact:** None.
- **Privacy and Security:** A retention mismatch is a privacy defect; one source prevents it.
- **Testing Requirements:** Grep gate; default-value equality test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F41 — Storage behaviour in degraded modes

- **Purpose:** Full disk, read-only storage and corrupt DB each need a defined storage behaviour.
- **Functionality:** Add storage rows to the degraded-mode contract: what is stored, what is dropped, what is told to the user.
- **User Benefit:** Predictable behaviour when storage fails.
- **Technical Implementation:** Extends `docs/architecture/DEGRADED_MODES.md` (R03-F27) with tested states.
- **Dependencies:** R03-F27.
- **Resource Impact:** None.
- **Privacy and Security:** Filtering continues in every storage failure mode — asserted.
- **Testing Requirements:** One test per mode.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F42 — Bulk import storage planning

- **Purpose:** A large rule import can temporarily double rule storage while the snapshot rebuilds.
- **Functionality:** Pre-flight space estimate and an all-or-nothing write with the staging pattern.
- **User Benefit:** Import never leaves a half-applied rule set or a full device.
- **Technical Implementation:** R09-F14 + existing import validator.
- **Dependencies:** R09-F14.
- **Resource Impact:** Bounded.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Insufficient-space and success paths.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F43 — Storage metrics in diagnostics

- **Purpose:** Storage health should be visible where support can read it.
- **Functionality:** Diagnostics shows per-component bytes, DB size, WAL size, free space, reserve state and last pruning summary.
- **User Benefit:** Self-service diagnosis.
- **Technical Implementation:** Reads R09-F01 and R09-F04; no writes.
- **Dependencies:** R09-F01, R09-F04.
- **Resource Impact:** None.
- **Privacy and Security:** Aggregates only.
- **Testing Requirements:** Rendering test with fixtures.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F44 — Retention behaviour tests at the boundaries

- **Purpose:** Off-by-one retention defects either keep data longer than promised or delete a day early.
- **Functionality:** Tests at exactly the cutoff, one millisecond either side, and across day/DST boundaries.
- **User Benefit:** Retention matches the setting exactly.
- **Technical Implementation:** Boundary tests over the planner and the DAO cutoff.
- **Dependencies:** R09-F02, R01-F20.
- **Resource Impact:** Test only.
- **Privacy and Security:** Retention accuracy is a privacy guarantee.
- **Testing Requirements:** The boundary cases themselves; a deliberate off-by-one must fail.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified (planner); Conditional (DAO).

### R09-F45 — Storage documentation for users

- **Purpose:** Users should know what the app keeps and how to change it.
- **Functionality:** A short in-app explanation (existing settings surface) of what is stored, for how long, and how to keep nothing.
- **User Benefit:** Informed consent.
- **Technical Implementation:** Text in the existing settings section; no new screen.
- **Dependencies:** R09-F35, R09-F22.
- **Resource Impact:** None.
- **Privacy and Security:** Must match the data inventory exactly — a test compares the two lists.
- **Testing Requirements:** Text/inventory consistency test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F46 — Storage cost of analysis artefacts

- **Purpose:** Findings and evidence can grow with analysis frequency, independent of query volume.
- **Functionality:** Measure growth per 1,000 analyses and cap the store (interacting with R09-F02's protected classes).
- **User Benefit:** Analysis does not silently fill storage.
- **Technical Implementation:** Measurement + cap; open findings protected, closed ones expire.
- **Dependencies:** R09-F02, R04-F29.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Protected classes keep their floors.
- **Testing Requirements:** Cap test with open and closed findings.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F47 — Storage of exported evidence (on demand only)

- **Purpose:** Evidence export is valuable but should never be automatic.
- **Functionality:** Evidence is exported only when the user asks; no background writes of evidence files.
- **User Benefit:** No hidden files containing analysis of browsing.
- **Technical Implementation:** Export entry point requires an explicit action; audit rule against background evidence writes.
- **Dependencies:** R06-F33.
- **Resource Impact:** None.
- **Privacy and Security:** Direct.
- **Testing Requirements:** Test that no code path writes evidence without a user action.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R09-F48 — Storage health check in the self-test

- **Purpose:** The startup self-test covers configuration, not storage.
- **Functionality:** Self-test verifies: database openable, free space above reserve, no stale locks, planner can run.
- **User Benefit:** Storage problems are named early.
- **Technical Implementation:** Extend `core/recovery/SelfTest` (R05-F04).
- **Dependencies:** R05-F04.
- **Resource Impact:** One bounded check.
- **Privacy and Security:** No effect.
- **Testing Requirements:** One test per failing condition.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F49 — Storage efficiency of logs when logging is off

- **Purpose:** The log table exists even when logging is disabled; its indexes and file still cost space.
- **Functionality:** Keep the schema (no migration risk) but ensure zero rows and document the residual fixed cost; consider reclaiming space after disabling.
- **User Benefit:** Predictable footprint regardless of the setting.
- **Technical Implementation:** Documentation + prune-on-disable.
- **Dependencies:** R09-F35.
- **Resource Impact:** Positive on disable.
- **Privacy and Security:** Turning logging off must remove existing rows only with explicit confirmation.
- **Testing Requirements:** Disable-with-confirmation test.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R09-F50 — Storage scorecard

- **Purpose:** One view of storage health across releases.
- **Functionality:** Generated table: DB size per 100k rows, bytes per row, WAL size, asset sizes, APK size, free-space reserve state, last pruning summary.
- **User Benefit:** Storage regressions are visible at a glance.
- **Technical Implementation:** `tools/storage-report.sh` + metrics doc; deterministic.
- **Dependencies:** R09-F33, R02-F50.
- **Resource Impact:** CI only.
- **Privacy and Security:** Aggregates only.
- **Testing Requirements:** Deterministic output; every number sourced.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 09 gate self-check

| Gate | Result |
|---|---|
| Exactly 50 unique records | ✅ R09-F01 … R09-F50 |
| Duplicate check vs R01–R08 | ✅ R04-F05 supplies atomic writes, R09 adds quota/space/compaction; R05-F15 sweeps orphans, R09-F09 defines the layout; R06-F12 tunes pages, R09-F06/F07 act on deletions. Two records are deliberately **negative** (F37 Rejected, F38 a decision *not* to persist the DNS cache) |
| Claims about today | ✅ the age-only retention call, the shared 7-day constant and the absence of size controls were read from source |
| Privacy protection | ✅ F02 protects security-relevant rows, F24/F35 give precise user control, F22/F36/F45 disclose honestly, F37 rejects content capture outright |
| Dependencies | ✅ none new |
| Resource impact | ✅ 17 items net-positive; four are measurement/CI |
| Testing criteria | ✅ planner, projection and free-space logic are JVM-testable; DAO-level items state the runtime requirement |
| Implementation status honest | ✅ 1 Implemented (F02), 1 Rejected (F37), 48 Proposed |
