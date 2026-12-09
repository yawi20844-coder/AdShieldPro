# Round 11 — Rule governance: effectiveness, provenance and false positives

**Round purpose:** a blocker is only as good as its rules, and today the app cannot say whether any
single rule has ever done anything. Rules accumulate, duplicate, shadow each other, and occasionally
break the sites the user needs — and the only tool available is a conflict report nobody can act on
safely.

**Measured starting point (2026-12-09):**

- **Precedence is explicit and tested** (`FilterRuleEngine.evaluate`): user custom allow (exact →
  subdomain → wildcard) beats user custom block, which beats the built-in safety allowlist, which
  beats filter lists. Custom allow wins *regardless of declared priority* — there is a regression test
  for exactly that (`FilterRuleEnginePrecedenceTest.customAllowWildcardWinsEvenWhenImportedBlockHasAnomalousPriority`).
- **Conflict detection exists but stops at description.** `analyzeCustomRuleConflicts()` →
  `RuleConflictReport` reports four types (`EXACT_DUPLICATE`, `ALLOW_OVERRIDES_BLOCK`,
  `SUBDOMAIN_SHADOWED_BY_PARENT`, `WILDCARD_OVERLAP`) with an explanation and a winning action. It
  does **not** say what is safe to delete, and it does not cover filter-list rules.
- **There is no effectiveness data at all.** grep for `hitCount` / `lastHit` in `app/src/main/java`
  returns nothing. A rule that has never matched is indistinguishable from the only rule keeping an
  ad network out.
- **There is no false-positive path.** A user who sees a broken login can disable the entire filter
  source or hunt through rules; there is no "this block was wrong" action and no way to turn one into
  a precise allow rule.
- `DetectionMetrics` computes false-positive rates, but only for an offline evaluation corpus — it is
  not connected to anything the user experiences.

**Already owned elsewhere:** atomic snapshot swaps and rollback (R05), duplicate detection inside the
engine's list parser (`duplicateCount` per source), precedence tests (R02), storage of rules (R06
budgets). This round adds **effectiveness, provenance, safe pruning and a feedback loop**.

---

### R11-F01 — Rule hygiene audit with provable removal verdicts

- **Purpose:** Conflicts are described today but never resolved, so a user facing a duplicate or a dead rule has to guess whether deleting it is safe.
- **Functionality:** Audits a rule set and reports duplicates, rules shadowed by an allow rule, single-label wildcards, block wildcards that collide with the built-in safety allowlist, and rules that have never fired — marking a removal "safe" **only** when the rule provably cannot change any decision.
- **User Benefit:** Rule sets can be cleaned up without breaking protection.
- **Technical Implementation:** `core/rules/RuleHygiene.kt` (pure, deterministic); "safe" is limited to (a) exact duplicates below the retained copy and (b) block rules fully covered by an allow rule, because custom allow always wins in the engine.
- **Dependencies:** Existing `RuleConflictReport` semantics, `FilterRuleEngine` precedence.
- **Resource Impact:** One pass over the custom rule set on user request; capped at 5,000 rules with honest truncation reporting.
- **Privacy and Security:** Operates on rule patterns (configuration), not on browsing history; never invents a removal recommendation from absence of hits.
- **Testing Requirements:** Duplicate retention rule, allow-shadow proof, wildcard conservatism, never-fired is **not** safe to remove, determinism, cap/truncation. **Implemented and tested in this round.**
- **Priority:** High
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R11-F02 — Per-rule hit counters, bounded and local

- **Purpose:** Without hit data every statement about rule quality is an opinion.
- **Functionality:** Each rule counts matches in a fixed-size table keyed by rule id; counts saturate instead of overflowing and never leave the device.
- **User Benefit:** "This rule does nothing" becomes checkable.
- **Technical Implementation:** Sparse `LongArray` with id→index map, capacity-bounded, persisted alongside rule metadata; reset on rule deletion.
- **Dependencies:** R11-F01.
- **Resource Impact:** 8 bytes per tracked rule plus map overhead; capped at 5,000 tracked ids.
- **Privacy and Security:** Counts only — a hit counter is not a browsing log because it stores no domain and no timestamp per event.
- **Testing Requirements:** Increment, saturation, eviction of least-recently-hit id, persistence round-trip, memory bound.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F03 — Recency of last hit, bucketed

- **Purpose:** A rule that fired a year ago is a candidate for review; a rule that fired a minute ago is not.
- **Functionality:** Stores a coarse bucket (`<1h`, `<1d`, `<7d`, `<30d`, `older`) rather than an exact timestamp.
- **User Benefit:** Review advice that does not require storing event times.
- **Technical Implementation:** Last-hit bucket column updated on match; bucket boundaries in one constant.
- **Dependencies:** R11-F02.
- **Resource Impact:** One byte per rule.
- **Privacy and Security:** Coarse by construction, so a match cannot be reconstructed into a timeline.
- **Testing Requirements:** Bucket boundary table; monotonic bucket advancement; no exact timestamp persisted.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F04 — One-tap "this block was wrong"

- **Purpose:** Correcting a false positive currently means finding the rule, guessing which one fired, and disabling a whole list.
- **Functionality:** From a blocked-query row, the user can mark the block as wrong; the app records the decision locally and offers the precise fix.
- **User Benefit:** A broken site is fixed in one tap instead of a support thread.
- **Technical Implementation:** The log row already carries the matched rule and source (`FilterEvaluationResult`); the action writes a local feedback record keyed by rule id.
- **Dependencies:** Existing evaluation result, R11-F05.
- **Resource Impact:** Negligible.
- **Privacy and Security:** The domain stays on the device; feedback is a rule id and a counter, not a browsing record sent anywhere.
- **Testing Requirements:** Feedback maps to the correct rule id; no network call exists on this path (grep); duplicate feedback coalesces.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F05 — False positive becomes a precise allow rule

- **Purpose:** The fix a user wants is "allow this site", not "disable the list".
- **Functionality:** Offers an exact-match allow rule for the affected domain, shows which block rule it overrides, and requires confirmation before writing.
- **User Benefit:** Protection elsewhere is preserved while the broken site works.
- **Technical Implementation:** Reuse `ConfigurationImportValidator` normalisation so the generated rule is identical to a hand-typed one; never generate a wildcard.
- **Dependencies:** R11-F04.
- **Resource Impact:** One rule.
- **Privacy and Security:** The generated rule is visible and editable, unlike a hidden exception list.
- **Testing Requirements:** Generated rule round-trips through the validator; precedence over the reported block is asserted; wildcard never generated.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F06 — Rule provenance on every rule

- **Purpose:** "Where did this rule come from?" determines whether the user may delete it.
- **Functionality:** Every rule carries origin (bundled, filter source id, user), import date and, for list rules, the source's licence name.
- **User Benefit:** Deletion decisions become informed.
- **Technical Implementation:** Provenance fields on the rule entity; migrations keep existing rows labelled `unknown` rather than guessed.
- **Dependencies:** Existing `FilterListSource`.
- **Resource Impact:** A few bytes per rule.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Migration labels old rows unknown; provenance survives export/import; unknown is displayed, not hidden.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F07 — Explanations that match the engine exactly

- **Purpose:** An explanation that disagrees with the code is worse than none, and precedence is subtle (custom allow beats priority).
- **Functionality:** Conflict and shadow explanations are derived from the same precedence order the engine implements, and the precedence is asserted in a golden test.
- **User Benefit:** The app's "why" is true.
- **Technical Implementation:** A shared `Precedence` enum consumed by both the engine documentation test and the hygiene explanations.
- **Dependencies:** R11-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Golden precedence test; every generated explanation cites the layer that wins.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F08 — Prune preview before deletion

- **Purpose:** Bulk cleanup without a preview is how users lose custom rules they wanted.
- **Functionality:** Shows every rule proposed for removal with its reason and hit count, requires confirmation, and reports the resulting rule count before and after.
- **User Benefit:** No surprises.
- **Technical Implementation:** The audit's removable set is rendered directly; the delete executes exactly that set.
- **Dependencies:** R11-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Preview set equals deleted set; cancel deletes nothing; counts accurate.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F09 — Cross-source duplicate merge

- **Purpose:** Two enabled lists often contain the same domain, doubling memory and evaluation work with no benefit.
- **Functionality:** Detects exact duplicates across sources, keeps the higher-priority source, and reports per-source duplicate counts.
- **User Benefit:** Less memory, faster matching, no behaviour change.
- **Technical Implementation:** Existing per-source `duplicateCount` extended to a cross-source pass in the snapshot builder.
- **Dependencies:** R11-F06.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Behaviour identical before/after merge on a fixture domain set; kept source is deterministic.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F10 — Dead-rule proof, not dead-rule guess

- **Purpose:** Heuristics that call a rule dead will eventually delete a working exception.
- **Functionality:** A rule is only labelled dead when another enabled rule with higher precedence matches every input the first rule could match; anything weaker is labelled "review", never "dead".
- **User Benefit:** Correctness of the cleanup tool.
- **Technical Implementation:** Coverage check limited to the cases that can be proven (exact under exact, exact/subdomain under subdomain, anything under an allow layer); wildcard coverage is reported as unknown.
- **Dependencies:** R11-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Proven cases flagged; one uncovered input prevents the label; wildcard allowed as unknown.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F11 — Overbroad wildcard warnings

- **Purpose:** `*.tk`-shaped rules block an entire top-level domain and are almost always a mistake.
- **Functionality:** Flags a block wildcard with a single label (and a bare `*`) as critical, with an explanation of the blast radius.
- **User Benefit:** Prevents a self-inflicted outage.
- **Technical Implementation:** Label-count check in the audit; the rule is never auto-removed.
- **Dependencies:** R11-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** `*.com` flagged; `*.example.com` not flagged; `*` flagged; not marked safe to remove.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F12 — Safety-allowlist collision detection

- **Purpose:** A user wildcard such as `*.google.com` can break sign-in because custom block beats the built-in safety allowlist.
- **Functionality:** Flags block rules that would cover a domain present in the built-in safety allowlist.
- **User Benefit:** Fewer broken logins, with a specific rule named.
- **Technical Implementation:** The audit accepts the safety allowlist as input; membership is exact, no suffix guessing.
- **Dependencies:** R11-F01.
- **Resource Impact:** One set lookup per audited rule.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Overlap flagged; non-overlapping rule not flagged; wildcard coverage evaluated with the engine's own matcher.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F13 — Counters carry no domains

- **Purpose:** A per-rule effectiveness table is one careless column away from becoming a browsing log.
- **Functionality:** Counter records are `(ruleId, count, bucket)` only; there is no field that can hold a hostname.
- **User Benefit:** Effectiveness data cannot be repurposed into surveillance.
- **Technical Implementation:** Entity with three columns, enforced by the schema; a test asserts the field set.
- **Dependencies:** R11-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Structural, not policy-based.
- **Testing Requirements:** Schema field-set test; export excludes counters (R11-F37).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F14 — Rule age versus hits, reported not judged

- **Purpose:** "Old and unused" looks like a cleanup candidate but may be a rarely-needed exception.
- **Functionality:** Shows age and hit bucket side by side and states explicitly that unused does not mean unnecessary.
- **User Benefit:** The user decides with honest context.
- **Technical Implementation:** Read-only projection of two fields.
- **Dependencies:** R11-F02, R11-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Wording test asserting the disclaimer is present whenever hits are zero.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F15 — Per-source block effectiveness

- **Purpose:** Users enable several lists and have no idea which one is doing the work.
- **Functionality:** Reports blocks attributed per source over a window, with the share of total blocks.
- **User Benefit:** Grounds the decision to keep or drop a list.
- **Technical Implementation:** Source name is already on `FilterEvaluationResult`; aggregate in the counter registry (R10-F08).
- **Dependencies:** R10-F08.
- **Resource Impact:** Fixed-size counters.
- **Privacy and Security:** Counts only.
- **Testing Requirements:** Shares sum to 100% within rounding; unknown when no blocks recorded.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F16 — Source quality gate from the evaluation corpus

- **Purpose:** A list with a high false-positive rate on the bundled corpus is a liability.
- **Functionality:** Before enabling a new list, run the corpus evaluation and require its FPR to be under a published threshold; the result is shown with the corpus size.
- **User Benefit:** A bad list is caught before it breaks anything.
- **Technical Implementation:** Reuse `DetectionMetrics`; the gate is a policy function over its output.
- **Dependencies:** `DetectionMetrics`.
- **Resource Impact:** One offline evaluation per candidate list.
- **Privacy and Security:** Corpus domains ship with the app; no user data involved.
- **Testing Requirements:** Threshold boundary; insufficient-corpus result is `unknown`, not `pass`.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F17 — Import dry-run

- **Purpose:** Importing a rule file can silently create hundreds of conflicts.
- **Functionality:** Parses and audits before writing: counts new rules, duplicates, conflicts and rejected lines, then requires confirmation.
- **User Benefit:** No accidental rule soup.
- **Technical Implementation:** `ConfigurationImportValidator` already parses as one batch; add the audit pass before insert.
- **Dependencies:** R11-F01.
- **Resource Impact:** One extra pass over the parsed batch.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Dry-run writes nothing; report counts match a subsequent real import; cancel leaves the database unchanged.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F18 — Rule lint on creation

- **Purpose:** The app should not accept a rule it knows is dangerous.
- **Functionality:** Rejects blank patterns, bare `*`, single-label wildcards and malformed hosts at entry, with a specific reason.
- **User Benefit:** Bad rules never exist to begin with.
- **Technical Implementation:** Shared validator used by the entry form and the importer so both reject identically.
- **Dependencies:** `ConfigurationImportValidator`.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Each rejection reason; identical verdict from form and importer for the same input.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F19 — Wildcard cost ceiling

- **Purpose:** Wildcards are evaluated in a scan; a thousand of them make every query slower.
- **Functionality:** Counts active wildcards against the existing per-list cap and reports headroom; refuses imports that would exceed it.
- **User Benefit:** Performance stays predictable.
- **Technical Implementation:** `MAX_WILDCARD_RULES_PER_LIST` becomes a shared constant read by both engine and importer.
- **Dependencies:** Existing engine constant.
- **Resource Impact:** Positive (prevents a cliff).
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Cap enforcement; headroom arithmetic; import rejection message names the limit.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F20 — Deterministic rule ordering

- **Purpose:** Non-deterministic iteration makes golden tests flaky and behaviour version-dependent.
- **Functionality:** Wildcard evaluation order is fixed by (priority desc, source id, pattern), and the order is asserted.
- **User Benefit:** Same inputs, same outcome, every version.
- **Technical Implementation:** Sort at snapshot build, not at evaluation.
- **Dependencies:** R11-F01.
- **Resource Impact:** One sort per snapshot rebuild.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Shuffled insertion order yields identical evaluation results and identical ordering.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F21 — Provenance in text export

- **Purpose:** An exported rule file that loses its origin cannot be reviewed.
- **Functionality:** Export writes provenance comments (`# source: …`, `# added: …`) that the importer ignores.
- **User Benefit:** Portable rule sets stay auditable.
- **Technical Implementation:** Comment lines already skipped by the importer.
- **Dependencies:** R11-F06.
- **Resource Impact:** None.
- **Privacy and Security:** Provenance is configuration, not browsing data.
- **Testing Requirements:** Export→import round-trip preserves rules and ignores comments.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F22 — Stable rule identity across re-import

- **Purpose:** Re-importing the same file should update rules, not duplicate them.
- **Functionality:** Identity is `(normalised pattern, action, match type)`; re-import updates metadata and keeps the id.
- **User Benefit:** No duplicate buildup from syncs.
- **Technical Implementation:** Upsert keyed on the identity tuple; existing auto-generated ids allowed by the validator.
- **Dependencies:** Existing validator behaviour.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Idempotent import; id stable; changed metadata still updates.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F23 — Tombstones so deleted rules stay deleted

- **Purpose:** A list sync or restore can resurrect a rule the user deliberately removed.
- **Functionality:** Records a tombstone for user deletions for a bounded window; sync skips tombstoned patterns.
- **User Benefit:** User intent survives automation.
- **Technical Implementation:** Small table with expiry; no domain values, only rule identity.
- **Dependencies:** R11-F06.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Resurrection prevented; tombstone expiry restores normal behaviour; restore honours tombstones.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F24 — "Why was this blocked?" from the evaluation result

- **Purpose:** The evaluation result already carries the matched rule, source and match type, but no screen shows them.
- **Functionality:** Displays matched pattern, source, match type and the precedence layer that decided, for any blocked row.
- **User Benefit:** The information exists; make it reachable.
- **Technical Implementation:** Read the existing fields; no new evaluation path.
- **Dependencies:** Existing `FilterEvaluationResult`.
- **Resource Impact:** None.
- **Privacy and Security:** Shows the rule, not other users' data.
- **Testing Requirements:** Every match type renders; explanation names the layer; no raw stack or internal ids shown.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F25 — No "unknown" rendered as "no rule matched"

- **Purpose:** A missing attribution is not evidence that nothing matched.
- **Functionality:** Attribution is `Known(rule)` or `Unknown(reason)`, and the UI says which.
- **User Benefit:** Prevents a wrong conclusion during debugging.
- **Technical Implementation:** Reuse the `DiagnosticValue` type from R10-F46.
- **Dependencies:** R10-F46.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Unknown path asserted; wording test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F26 — Allowlist gap detection

- **Purpose:** Repeated false positives on the same registrable domain mean the rule set is wrong, not the user.
- **Functionality:** When the same domain is marked wrong more than once, offer a single allow rule for the registrable domain and name the rule that caused it.
- **User Benefit:** One fix instead of many.
- **Technical Implementation:** Local feedback aggregation keyed by registrable domain, bounded.
- **Dependencies:** R11-F04.
- **Resource Impact:** Bounded map.
- **Privacy and Security:** Stays local; aggregation keys expire.
- **Testing Requirements:** Threshold behaviour; single offer, not repeated; expiry clears the suggestion.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F27 — Feedback without nagging

- **Purpose:** A prompt after every blocked query would be unusable.
- **Functionality:** The false-positive action is available but never modal, and suggestions are offered at most once per domain per session.
- **User Benefit:** Control without interruption.
- **Technical Implementation:** Session-scoped suppression set.
- **Dependencies:** R11-F26.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** One suggestion per session; dismissal respected; nothing appears on a fresh install until a block occurs.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F28 — Local rule change trail

- **Purpose:** "My rule disappeared" is unanswerable without a change record.
- **Functionality:** Records add/edit/delete with rule identity and timestamp, bounded, local only.
- **User Benefit:** Recoverable mistakes and explainable state.
- **Technical Implementation:** Append to the diagnostics ring (R10-F09) with a dedicated event code.
- **Dependencies:** R10-F09.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Patterns only; no queries.
- **Testing Requirements:** Each operation emits the right code; bounded growth; no query domain present.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F29 — Bounded rule review queue

- **Purpose:** An audit that returns 4,000 findings is not actionable.
- **Functionality:** Shows at most 20 findings ordered by severity, with a total count and a "show all" path that is itself paginated.
- **User Benefit:** Something can actually be done with the audit.
- **Technical Implementation:** Stable sort by (severity, rule id) then take.
- **Dependencies:** R11-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Ordering; cap; total count unaffected by display cap.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F30 — Bulk disable with an explicit list

- **Purpose:** Disabling a source silently hides what it contributed.
- **Functionality:** Shows the rule count affected and the domains of the safety allowlist that were previously protected by other layers, before applying.
- **User Benefit:** No accidental loss of protection.
- **Technical Implementation:** Preview computed from the snapshot, then a single atomic swap.
- **Dependencies:** R11-F08.
- **Resource Impact:** One snapshot rebuild.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Preview count matches the applied change; atomic swap leaves no partial state.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F31 — Undo for destructive rule operations

- **Purpose:** A mistaken prune should be reversible for a short window.
- **Functionality:** The last destructive operation can be undone within one session using an in-memory snapshot of the affected rules.
- **User Benefit:** Safety net without permanent history.
- **Technical Implementation:** Hold the removed rules in memory until the process dies.
- **Dependencies:** R11-F08.
- **Resource Impact:** Proportional to removed rules, bounded by the audit cap.
- **Privacy and Security:** No persistence, so the snapshot cannot outlive the session.
- **Testing Requirements:** Undo restores exact patterns and ids; undo after a second destructive op is refused with a reason.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F32 — Rule count honesty

- **Purpose:** "12,400 rules" that includes disabled and shadowed entries overstates protection.
- **Functionality:** Reports loaded, enabled, effective (enabled and not provably dead) counts separately.
- **User Benefit:** Numbers that mean what they say.
- **Technical Implementation:** Effective count derived from the audit's proven-dead set.
- **Dependencies:** R11-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Three counts independently computed on a fixture; effective ≤ enabled ≤ loaded.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F33 — Per-category rule visibility

- **Purpose:** Protection mode filters by category, but the user cannot see what a category actually contains.
- **Functionality:** Per-category counts of loaded and effective rules, plus examples the user may inspect.
- **User Benefit:** Protection mode stops being a blind switch.
- **Technical Implementation:** Group-by over the snapshot, read-only.
- **Dependencies:** R11-F32.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Counts sum to the total; category with zero rules reports zero (known), not unknown.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F34 — Search that does not log the search

- **Purpose:** A rule search over domains is a browsing signal if it is recorded.
- **Functionality:** Search queries are never written to the log, diagnostics or analytics (there are none), and the field is not persisted across restarts.
- **User Benefit:** Searching for a domain does not create a record of it.
- **Technical Implementation:** Local state only; no event emission from the search field.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Removes a subtle logging path.
- **Testing Requirements:** Grep that search field emits no event; state cleared on process death.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F35 — Community false-positive sharing

- **Purpose:** Considered because aggregated reports would improve lists, and rejected because it converts a private correction into an upload.
- **Functionality:** Would upload which domains users marked as wrongly blocked.
- **User Benefit:** Better lists, at the cost of the product's premise.
- **Technical Implementation:** Not implemented.
- **Dependencies:** Would require a backend and consent model.
- **Resource Impact:** None.
- **Privacy and Security:** A list of domains users wanted unblocked is a browsing history keyed by device. Rejected.
- **Testing Requirements:** Instead, a CI check asserts no network path exists from the feedback action.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R11-F36 — Automatic rule deletion

- **Purpose:** Considered as "cleanup" and rejected: the audit exists to inform a person, not to act for them.
- **Functionality:** Would delete rules the audit marks removable without asking.
- **User Benefit:** Less work, more risk.
- **Technical Implementation:** Not implemented; deletion is always user-confirmed.
- **Dependencies:** R11-F01.
- **Resource Impact:** None.
- **Privacy and Security:** A wrong heuristic would remove protection silently, which is the worst failure mode this product has. Decision recorded: never.
- **Testing Requirements:** Test asserting the audit has no delete capability — it returns data only.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R11-F37 — Hit counters excluded from backup and bundle

- **Purpose:** Restoring a backup on a new device should not import another device's effectiveness history.
- **Functionality:** Backup/restore and the support bundle exclude counters and last-hit buckets.
- **User Benefit:** Cross-device leakage avoided.
- **Technical Implementation:** Explicit exclusion list in both serialisers; tested.
- **Dependencies:** R11-F02, R10-F01.
- **Resource Impact:** Smaller backup.
- **Privacy and Security:** Prevents metadata leakage the user did not intend.
- **Testing Requirements:** Backup JSON contains no counter field; bundle plan has no counter item beyond aggregates.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F38 — Clear effectiveness data on demand

- **Purpose:** A user who wants the counters gone should not have to reset the app.
- **Functionality:** One action clears counters and buckets, keeping rules untouched.
- **User Benefit:** Control over derived data.
- **Technical Implementation:** Truncate the counter table and reset the in-memory array.
- **Dependencies:** R11-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Deletion is immediate and verifiable.
- **Testing Requirements:** Rules unchanged; counters zero; audit then reports never-fired for everything (and says why).
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F39 — Counter writes must not disturb the hot path

- **Purpose:** An effectiveness table updated under a lock in the DNS loop would cost latency for a reporting feature.
- **Functionality:** Increment is a relaxed atomic on a preallocated array; a full table drops counts instead of blocking.
- **User Benefit:** Reporting never slows filtering.
- **Technical Implementation:** `AtomicLongArray` with a documented saturation policy.
- **Dependencies:** R11-F02.
- **Resource Impact:** Constant, allocation-free.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Concurrent increment test reaches the exact total; saturation caps; no lock in the increment path (inspection).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F40 — Rule governance in the support bundle

- **Purpose:** "Half my rules are missing" is unanswerable without audit counts.
- **Functionality:** Bundle includes counts by finding type and the three rule totals — never patterns, never domains.
- **User Benefit:** Support gets the shape of the problem.
- **Technical Implementation:** New section in the R10 planner with `INTERNAL` sensitivity and `AGGREGATE_ONLY`.
- **Dependencies:** R11-F01, R10-F01.
- **Resource Impact:** Small.
- **Privacy and Security:** Aggregates only; rule patterns are user configuration and stay out.
- **Testing Requirements:** Bundle contains counts and no pattern strings; section sensitivity is INTERNAL.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F41 — Golden corpus for matcher determinism

- **Purpose:** Wildcard and suffix matching are subtle enough that refactors change behaviour silently.
- **Functionality:** A committed corpus of (pattern, domain, expected) triples runs on every change.
- **User Benefit:** Behaviour stability across releases.
- **Technical Implementation:** Test resource file plus a table-driven test.
- **Dependencies:** Existing matcher.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Corpus uses documentation domains.
- **Testing Requirements:** Corpus size asserted (no accidental truncation); every engine change must keep it green.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F42 — Precedence as an executable specification

- **Purpose:** Precedence comments rot; the tests are the only real spec.
- **Functionality:** A single test enumerating the four layers and their order, which fails if the engine order changes.
- **User Benefit:** The documented order cannot drift from behaviour.
- **Technical Implementation:** One table, every layer pair.
- **Dependencies:** `FilterRuleEngine`.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** All four layers; the anomalous-priority case retained.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F43 — One validator for every rule entry point

- **Purpose:** Text import, backup restore and the form currently each normalise and validate separately.
- **Functionality:** All three call the same validator; a divergence is a test failure.
- **User Benefit:** The same input behaves the same way everywhere.
- **Technical Implementation:** Extract the shared entry; keep the existing per-entry-point error messages.
- **Dependencies:** `ConfigurationImportValidator`.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Differential test across the three entry points with the same corpus.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F44 — Import limit honesty

- **Purpose:** A truncated import that reports success is a lie users plan around.
- **Functionality:** Import reports parsed, accepted, rejected and limit-truncated counts separately, and names the limit.
- **User Benefit:** No silent partial imports.
- **Technical Implementation:** Counters returned from the batch parser; UI shows each.
- **Dependencies:** Existing batch import.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** At-limit and over-limit cases; counts sum to input lines minus comments.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F45 — Licence visible with the source

- **Purpose:** Bundled and imported lists carry obligations, and the app stores `licenseName` but never shows it.
- **Functionality:** Shows licence name and a link-free attribution line next to each source.
- **User Benefit:** Compliance without leaving the app.
- **Technical Implementation:** Read existing field; empty licence renders as "unknown", never hidden.
- **Dependencies:** `FilterListSource`.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Known and unknown rendering; no outbound link.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F46 — Removing a source removes its rules

- **Purpose:** Disabling a source leaves its rules in memory in some paths, which makes the toggle look broken.
- **Functionality:** Disable and removal both rebuild the snapshot without the source's rules, atomically.
- **User Benefit:** Toggles do what they appear to do.
- **Technical Implementation:** Existing rebuild path; assert the rule count drops by exactly the source's contribution.
- **Dependencies:** Existing snapshot builder.
- **Resource Impact:** Neutral.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Exact count delta; no residue after repeated toggles; atomic swap.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F47 — Orphaned allow rules are informational only

- **Purpose:** An allow rule that overrides nothing is harmless but clutters review.
- **Functionality:** Lists allow rules whose removal would change no decision, as information — never as a removal recommendation.
- **User Benefit:** Cleanup insight without pressure.
- **Technical Implementation:** Coverage check in the reverse direction; `safeToRemove` stays false because the rule may be precautionary.
- **Dependencies:** R11-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Orphan flagged; never marked safe; an allow rule covering an active block is not orphaned.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F48 — Rule-quality trend in the ledger

- **Purpose:** Cleanup quality should be measurable across rounds rather than asserted.
- **Functionality:** Each round records duplicate count, dead count and overbroad count for the bundled asset.
- **User Benefit:** Regressions become visible.
- **Technical Implementation:** A small table in the evolution ledger filled from the audit run on bundled assets.
- **Dependencies:** R11-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Uses bundled, non-user data only.
- **Testing Requirements:** Audit run on `default_blocklist.txt`, `ai_reels_ads.txt`, `social_video_ads.txt`, `video_playback_guard.txt` recorded with the command used.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F49 — Plain-language findings

- **Purpose:** "Subdomain shadowed by parent rule" is precise and unreadable.
- **Functionality:** Each finding carries a short sentence and a suggested next action, with the technical detail available behind it.
- **User Benefit:** The audit is usable by people who are not filter-list authors.
- **Technical Implementation:** Message keys in the finding model; detail retained as a secondary field.
- **Dependencies:** R11-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every finding type has a sentence; no sentence is empty or identical across types.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R11-F50 — Honesty policy for rule claims

- **Purpose:** Even a clean audit invites overclaiming ("100% effective, 0 false positives").
- **Functionality:** The app never claims complete ad removal or zero false positives; effectiveness numbers are labelled as local counts with their window, and "never fired" is always explained as absence of evidence.
- **User Benefit:** Trustworthy reporting, which is the precondition for the user trusting the protection itself.
- **Technical Implementation:** Wording rules in `docs/quality/RULE_CLAIMS.md`, enforced by the wording tests in F14 and F49.
- **Dependencies:** R11-F14, R11-F49.
- **Resource Impact:** None.
- **Privacy and Security:** Also prevents privacy claims from being made loosely.
- **Testing Requirements:** Review checklist; grep for banned phrases in UI strings.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 11 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | **F01** `RuleHygiene` (pure audit, 16 tests) |
| Rejected by policy | **F35** (community false-positive sharing), **F36** (automatic rule deletion) |
| Proposed | 48 |
| Wired into the app | **0** — the audit has no screen; `analyzeCustomRuleConflicts()` still returns the old report type |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=577 failed=0` before this round's tests |
