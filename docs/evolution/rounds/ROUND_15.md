# Round 15 — Per-app protection scope

**Round purpose:** the tunnel can exclude apps today, but there is no way to protect *only* chosen
apps, no check that an excluded package still exists, and no statement of how much of the device the
protection actually covers. A scope the user cannot see is a scope they cannot trust.

**Measured starting point (2026-12-09):**

- `TunnelPlan.Request` carries `ownPackage` and `userExcludedPackages`, and the plan's
  `excludedPackages` puts the app's own package first (correct: its upstream traffic must not re-enter
  the tunnel). There is **no** allow-list path — `addAllowedApplication` is never called (grep).
- The exclusion list is validated for syntax and a size bound
  (`ConfigurationSettingsValidator.MAX_EXCLUDED_PACKAGES`, `normalizePackageName`), but membership is
  never checked against installed packages, so uninstalled packages accumulate forever.
- Nothing distinguishes a system package from a user app, and nothing prevents a user from excluding a
  package whose DNS the system needs.
- No screen states the resulting coverage ("12 of 87 installed apps are filtered"), so the size of an
  exclusion hole is invisible.

**Already owned elsewhere:** tunnel address/route planning (FX-03), set canonicalisation and bounds
(R13-F23/F24), backup of the exclusion list (R13). This round adds **scope modes, validity and
disclosure**.

---

### R15-F01 — A scope plan that both modes can be built from

- **Purpose:** Exclusions are the only tool today, and an invalid or stale exclusion is silent.
- **Functionality:** Given a mode, the user's packages, the installed packages and the app's own package, produce exactly one builder directive set (disallow list **or** allow list), with every dropped entry and its reason, plus coverage counts.
- **User Benefit:** The user can protect only what they want, and can see what actually happened.
- **Technical Implementation:** `core/scope/AppScopePlan.kt` (pure, deterministic); the own package is always included in the allow list and the disallow list, because the app's own resolution must never enter its own tunnel.
- **Dependencies:** FX-03.
- **Resource Impact:** One pass per tunnel build over the configured set.
- **Privacy and Security:** Reports counts, not the user's app inventory; dropped packages are named only in the local settings screen.
- **Testing Requirements:** Both modes, dropped reasons, coverage arithmetic, empty-selection refusal, determinism. **Implemented and tested in this round.**
- **Priority:** High
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R15-F02 — Allow-list mode

- **Purpose:** Some users want filtering for two browsers only, not the whole device.
- **Functionality:** `INCLUDE_ONLY` builds an allow list from the selected installed packages plus the own package.
- **User Benefit:** Minimal scope with maximum predictability.
- **Technical Implementation:** The plan returns `allowed` and an empty `excluded`; the service chooses the matching builder call.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Smaller scope is a legitimate privacy choice and is honoured exactly.
- **Testing Requirements:** Allow list content; own package present; no disallow calls in this mode.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F03 — Own package is never left out

- **Purpose:** If the app's own traffic is inside its tunnel, its DoH requests loop and resolution dies.
- **Functionality:** The own package is always present in whichever directive set is produced, and its presence is asserted.
- **User Benefit:** The tunnel cannot lock itself out.
- **Technical Implementation:** Inserted before validation, deduplicated, sorted first for stable output.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Present in both modes; present even if the user tried to select it; present in the refusal path.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F04 — Uninstalled packages are dropped with a reason

- **Purpose:** A list that keeps packages from three phones ago is a list nobody can audit.
- **Functionality:** Configured packages not in the installed set are reported as `NOT_INSTALLED` and omitted from the directive set; the configuration itself is left alone.
- **User Benefit:** The effective scope matches the device.
- **Technical Implementation:** Set difference against the installed set.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Dropped and reported; config unchanged; reinstall makes it effective again without user action.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F05 — System packages are not excluded by accident

- **Purpose:** Excluding a core system package can break DNS or connectivity in ways the user blames on the app.
- **Functionality:** A documented set of protected system packages is never accepted into an exclusion list; the attempt is reported.
- **User Benefit:** The device keeps working.
- **Technical Implementation:** Protected list in the plan's policy, matched before anything else.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Protected package rejected with `SYSTEM_PROTECTED`; user package with a similar name accepted.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F06 — Duplicate and case variants collapse

- **Purpose:** `Com.Example.App` and `com.example.app` are the same app and two list entries.
- **Functionality:** Packages are lowercased and deduplicated before use; the collapsed entries produce one directive.
- **User Benefit:** Predictable counts.
- **Technical Implementation:** Canonicalisation at the plan boundary, reusing R13-F23.
- **Dependencies:** R13-F23.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Case variants collapse; count matches directives.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F07 — Over-limit selection is truncated honestly

- **Purpose:** A silent truncation of an allow list changes which apps are protected.
- **Functionality:** Beyond the documented bound, entries are dropped in a stable order and reported with the limit named.
- **User Benefit:** No invisible change of scope.
- **Technical Implementation:** Sorted truncation with a `OVER_LIMIT` reason.
- **Dependencies:** R15-F01.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Exactly-at-bound passes; one over drops the deterministic last entry and says so.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F08 — An empty allow list is refused, not built

- **Purpose:** An allow list with nothing in it installs a VPN that carries no traffic — protection that appears on and does nothing.
- **Functionality:** In `INCLUDE_ONLY` mode with no valid installed selection, the plan returns a refusal with a reason instead of an empty allow list.
- **User Benefit:** The app cannot enter a state where it claims protection and filters nothing.
- **Technical Implementation:** `Result.Refused` in the plan's sealed output.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Honesty about coverage.
- **Testing Requirements:** Empty selection refused; only-own-package selection also refused (it would protect nothing the user asked for).
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F09 — Coverage is stated, not implied

- **Purpose:** "Protection is on" says nothing about scope.
- **Functionality:** The plan reports filtered app count and installed app count, and the UI states both.
- **User Benefit:** The hole is visible.
- **Technical Implementation:** Counts from the plan; no package names in the summary.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Counts only in any exported or shared context.
- **Testing Requirements:** Counts computed for both modes; exclude-all case reports zero filtered.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F10 — The wording matches the mode

- **Purpose:** "Excluded apps" and "protected apps" are opposites, and one label for both is a trap.
- **Functionality:** Every screen, summary and diagnostic phrase is selected by mode.
- **User Benefit:** No misreading of what the list does.
- **Technical Implementation:** Mode-derived string keys; a test asserts the two vocabularies never mix.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Wording test for both modes; no shared ambiguous label.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F11 — Install and uninstall are noticed

- **Purpose:** Installing a browser after choosing "protect these apps" should be an explicit decision, not a silent gap.
- **Functionality:** The scope screen shows newly installed packages as unselected, and removed ones as dropped (F04).
- **User Benefit:** The list stays current.
- **Technical Implementation:** Installed-set refresh on screen open, no background watcher.
- **Dependencies:** R15-F01.
- **Resource Impact:** One package-manager query per screen open.
- **Privacy and Security:** The app reads its own package list locally and never transmits it.
- **Testing Requirements:** New package appears unselected; removed package reported dropped.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F12 — No package inventory leaves the device

- **Purpose:** An installed-app list is one of the most identifying datasets on a phone.
- **Functionality:** The inventory is read locally, used for the plan, and never written to logs, diagnostics or any export.
- **User Benefit:** The list stays a local fact.
- **Technical Implementation:** No field in the R10 bundle can carry a package name; test asserts it.
- **Dependencies:** R10-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Removes the highest-value leak in this feature.
- **Testing Requirements:** Bundle plan contains no package-name candidate; grep for package lists in exports returns nothing.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F13 — Work profiles and secondary users

- **Purpose:** A managed profile's apps are a separate universe and cannot be toggled from the primary user.
- **Functionality:** The app states that only the current profile's apps can be selected, rather than pretending the list is complete.
- **User Benefit:** No false expectation.
- **Technical Implementation:** Documentation plus wording; no new permission.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Avoids requesting cross-profile access.
- **Testing Requirements:** Wording present; no cross-profile API referenced.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F14 — Tethering and hotspot traffic

- **Purpose:** Tethered clients' DNS goes through the phone's resolver and can be filtered — or not, depending on routing.
- **Functionality:** The app states whether tethered traffic is in scope instead of leaving it undefined.
- **User Benefit:** No surprise either way.
- **Technical Implementation:** Documentation of the measured behaviour; no new code path.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documentation reviewed against a device test when available; marked conditional until then.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs device)

### R15-F15 — Per-app scope and lockdown mode

- **Purpose:** With "block connections without VPN", an excluded app loses connectivity entirely; users read that as a bug.
- **Functionality:** When lockdown is active, excluding an app produces an explicit warning that the app will have no network.
- **User Benefit:** No mysterious offline apps.
- **Technical Implementation:** Warning derived from the scope plan plus the lockdown state (R12-F20).
- **Dependencies:** R12-F20.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Warning present for each exclusion under lockdown; absent otherwise.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F16 — A scope change restarts the tunnel explicitly

- **Purpose:** Adding or removing an app changes the builder configuration, which requires a rebuild.
- **Functionality:** A scope change marks the tunnel for rebuild and the service rebuilds once, not per keystroke.
- **User Benefit:** Changes take effect predictably.
- **Technical Implementation:** Debounced rebuild signal with a single scheduled rebuild.
- **Dependencies:** R15-F01.
- **Resource Impact:** One rebuild per change batch.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** N rapid changes produce one rebuild; final state matches the last change.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F17 — Scope is restored with the backup

- **Purpose:** A restore that drops the scope silently changes what is protected.
- **Functionality:** The mode and package list travel in the backup, and the restore diff (R13-F12) shows them.
- **User Benefit:** Portable scope.
- **Technical Implementation:** Extends the existing backup model with a mode field and keeps old backups valid by defaulting to exclude mode.
- **Dependencies:** R13-F12.
- **Resource Impact:** Small.
- **Privacy and Security:** The backup is explicitly described as sensitive (R13-F21).
- **Testing Requirements:** Round-trip; old backup defaults; diff shows mode change.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F18 — Validation lives in one place

- **Purpose:** The settings validator and the scope planner can disagree about what a valid package is.
- **Functionality:** Both use the same syntax check and bound.
- **User Benefit:** Consistent acceptance.
- **Technical Implementation:** Shared `PackageName` object.
- **Dependencies:** `ConfigurationSettingsValidator`.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Differential test over a corpus of valid and invalid names.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F19 — Rejected names say why

- **Purpose:** "Invalid package" with no reason is unhelpful when the user pasted a label, not a package.
- **Functionality:** Rejections carry a specific reason (empty, whitespace, single segment, illegal character, too long).
- **User Benefit:** Fixable input.
- **Technical Implementation:** Reason enum in the shared validator.
- **Dependencies:** R15-F18.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** One test per reason; no reason without a message.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F20 — No "select all" without a warning

- **Purpose:** Selecting every installed app in allow-list mode is the same as filtering everything, but reads as a convenience.
- **Functionality:** The action exists and states that it is equivalent to whole-device filtering.
- **User Benefit:** The shortcut is honest.
- **Technical Implementation:** Wording plus the coverage count from F09.
- **Dependencies:** R15-F09.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Warning text present; count equals installed count.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F21 — Excluded-app DNS is genuinely unfiltered

- **Purpose:** An exclusion that still passes through filtering is a broken promise in reverse.
- **Functionality:** The plan's directive set is the only input to the builder's per-app calls, so an excluded app's traffic does not enter the tunnel.
- **User Benefit:** Exclusions mean what they say.
- **Technical Implementation:** Builder uses plan output exclusively; asserted by a test over the mapping function.
- **Dependencies:** FX-03.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Mapping test: plan → calls, no extra calls.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F22 — Per-app statistics stay aggregate

- **Purpose:** The app tracks per-app tallies today; a per-app log would be an activity profile.
- **Functionality:** Scope screens show counts only; no per-app query history is introduced by this round.
- **User Benefit:** Scope without surveillance.
- **Technical Implementation:** No new table; documented boundary.
- **Dependencies:** R09-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Keeps the existing boundary intact.
- **Testing Requirements:** No per-app log table exists (schema test).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F23 — The scope screen performs no writes

- **Purpose:** Opening a settings screen should not change configuration.
- **Functionality:** The plan is computed read-only; writes happen only on an explicit toggle.
- **User Benefit:** No accidental mutations.
- **Technical Implementation:** Read-only view model; write path separate.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Opening the screen leaves DataStore untouched (test on the repository boundary).
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F24 — Scope changes are audited locally

- **Purpose:** "It stopped filtering my browser" needs a cause.
- **Functionality:** Mode changes and package additions/removals emit typed local events (R10-F19), never package names in exported contexts.
- **User Benefit:** Explainable behaviour.
- **Technical Implementation:** Diagnostic event codes; counts only.
- **Dependencies:** R10-F19.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Counts in exports; names never.
- **Testing Requirements:** Event emitted per change; export contains no package.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F25 — Rapid scope edits do not thrash the tunnel

- **Purpose:** A user ticking ten apps would otherwise trigger ten rebuilds.
- **Functionality:** Changes are batched and one rebuild follows.
- **User Benefit:** No flicker or repeated DNS dropouts.
- **Technical Implementation:** Debounce (R15-F16).
- **Dependencies:** R15-F16.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Ten changes → one rebuild.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F26 — Refusal is a visible state, not a crash

- **Purpose:** A refused scope must be shown to the user, not thrown.
- **Functionality:** The service keeps the previous scope active and the screen explains why the new one was refused.
- **User Benefit:** No silent fallback and no crash.
- **Technical Implementation:** Refusal result surfaced by the view model.
- **Dependencies:** R15-F08.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Refusal keeps the previous plan; message names the reason.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F27 — Scope applies to the DNS-only tunnel

- **Purpose:** This product's tunnel carries DNS, not all traffic; the scope description must say so.
- **Functionality:** Coverage wording refers to DNS filtering, not "all traffic".
- **User Benefit:** No overclaim about what the VPN carries.
- **Technical Implementation:** Wording tied to `TunnelPlan.isDnsOnly`.
- **Dependencies:** FX-03.
- **Resource Impact:** None.
- **Privacy and Security:** Honest capability statement.
- **Testing Requirements:** Wording test; no "all traffic" phrase in the scope area.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F28 — The builder mapping is tested without Android

- **Purpose:** The per-app decision is the part that can be wrong silently.
- **Functionality:** A pure mapping function from plan to directive lists is tested directly.
- **User Benefit:** Verified behaviour before shipping.
- **Technical Implementation:** Mapping in the planner, builder consumes it.
- **Dependencies:** R15-F01.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Both modes, refusal, empty installed set.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F29 — Empty installed set is handled

- **Purpose:** A stripped-down or unusual device may report no third-party apps.
- **Functionality:** The plan refuses allow-list mode and reports coverage 0/0 without dividing by zero.
- **User Benefit:** No crash.
- **Technical Implementation:** Explicit empty-set branch.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Empty set in both modes; percentages reported as unknown, not 0%.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F30 — Exclude-everything is named

- **Purpose:** If every installed app is excluded, protection exists and covers nothing.
- **Functionality:** The plan reports `coversNothing` and the UI states it plainly.
- **User Benefit:** No illusion of protection.
- **Technical Implementation:** Derived from coverage counts.
- **Dependencies:** R15-F09.
- **Resource Impact:** None.
- **Privacy and Security:** Honesty.
- **Testing Requirements:** Flag set exactly when filtered count is zero; message present.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F31 — The app's own traffic is tested explicitly

- **Purpose:** The own-package rule is the one that causes a total outage when wrong.
- **Functionality:** A dedicated test asserts the own package in both modes and in every path that produces directives.
- **User Benefit:** No self-lockout.
- **Technical Implementation:** Test over all plan outputs.
- **Dependencies:** R15-F03.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every non-refused output contains the own package.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F32 — No hidden defaults select apps

- **Purpose:** A default allow list containing the app's browser would be a surprise.
- **Functionality:** Defaults are empty in both modes; nothing is preselected.
- **User Benefit:** Neutral starting point.
- **Technical Implementation:** Empty default in the settings model.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Default configuration resolves to an empty selection.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F33 — Mode switching is explicit and reversible

- **Purpose:** Switching from exclude to allow inverts the meaning of the same list.
- **Functionality:** Switching modes requires confirmation, shows the new coverage, and offers undo (R11-F31).
- **User Benefit:** No accidental inversion.
- **Technical Implementation:** Confirmation with the computed coverage preview.
- **Dependencies:** R15-F09.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Switching without confirmation is impossible; preview matches the applied result.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F34 — Package names are never shown in the shade

- **Purpose:** A notification naming an app is a notification about the user's life.
- **Functionality:** Scope-related notifications are counts only.
- **User Benefit:** Lock-screen privacy.
- **Technical Implementation:** Reuses R14-F10's rule.
- **Dependencies:** R14-F10.
- **Resource Impact:** None.
- **Privacy and Security:** Consistent boundary.
- **Testing Requirements:** Notification text contains no package.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F35 — Reading the package list requires no new permission

- **Purpose:** Some scope features invite `QUERY_ALL_PACKAGES`, which is a broad and identifying permission.
- **Functionality:** The app uses the visibility it already declares and never adds a broad package-visibility permission for this feature.
- **User Benefit:** No permission creep.
- **Technical Implementation:** Manifest unchanged; documented limitation where visibility is narrow.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Rejects a permission that would expose the whole inventory.
- **Testing Requirements:** Manifest check forbidding `QUERY_ALL_PACKAGES`.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F36 — Rejected: adding a broad package-visibility permission for richer scope UI

- **Purpose:** Considered so the scope screen could show every app, and rejected: the permission exposes the entire installed inventory to the app.
- **Functionality:** Would list all packages including invisible ones.
- **User Benefit:** Nicer list, larger exposure.
- **Technical Implementation:** Not implemented.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Rejected by policy; the narrower visibility is the feature.
- **Testing Requirements:** Covered by F35's manifest check.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R15-F37 — Scope and browser exceptions are different things

- **Purpose:** Users confuse "exclude this app" with "allow this site", and the consequences differ.
- **Functionality:** The UI explains both in one place, with one sentence each.
- **User Benefit:** Correct tool for the problem.
- **Technical Implementation:** Wording only.
- **Dependencies:** R13-F25.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Wording test; two distinct explanations present.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F38 — A scope plan is printable for support

- **Purpose:** Support needs to know whether a device is in allow or exclude mode without receiving an app list.
- **Functionality:** The bundle reports the mode and the counts only.
- **User Benefit:** Diagnosable without disclosure.
- **Technical Implementation:** R10 bundle section, `INTERNAL`.
- **Dependencies:** R10-F01.
- **Resource Impact:** Small.
- **Privacy and Security:** Counts and mode only.
- **Testing Requirements:** Section contains mode and integers, no strings resembling packages.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F39 — Deterministic directive order

- **Purpose:** Reordering builder calls changes nothing functionally, but makes diffs and tests noisy.
- **Functionality:** Directives are sorted with the own package first.
- **User Benefit:** Stable behaviour.
- **Technical Implementation:** Explicit sort.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Shuffled input yields identical output.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F40 — Bound is shared with the settings validator

- **Purpose:** Two bounds would let the settings accept what the planner refuses.
- **Functionality:** One constant used by validation and planning.
- **User Benefit:** No contradictory rejection.
- **Technical Implementation:** Constant in the shared package-name object.
- **Dependencies:** R15-F18.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** At-bound accepted by both; over-bound rejected by both.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F41 — Coverage percentages avoid false precision

- **Purpose:** "87.3% of apps protected" implies a measurement that does not exist.
- **Functionality:** Only integer counts are shown; no percentage.
- **User Benefit:** No invented precision.
- **Technical Implementation:** Wording rule.
- **Dependencies:** R15-F09.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Grep for percentage formatting in the scope area.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F42 — An excluded app is still protected at the network layer by the system's own resolver

- **Purpose:** Users may believe exclusion removes all protection; it does not, and the app should not imply either way.
- **Functionality:** Documentation states that excluded apps use the network's own resolver, unfiltered by this app.
- **User Benefit:** Accurate mental model.
- **Technical Implementation:** Documentation.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documentation review.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F43 — No automatic app selection from usage

- **Purpose:** Auto-selecting apps by usage would infer behaviour the user never agreed to share.
- **Functionality:** The list changes only by explicit action.
- **User Benefit:** No inferred surveillance.
- **Technical Implementation:** No usage-stats API; documented.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Avoids `PACKAGE_USAGE_STATS`.
- **Testing Requirements:** Grep for usage-stats APIs returns nothing.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F44 — Scope errors are recoverable

- **Purpose:** A refused or broken scope must not leave the tunnel in an unknown configuration.
- **Functionality:** The last valid plan is retained and reused; the failure is surfaced.
- **User Benefit:** No unpredictable state.
- **Technical Implementation:** Previous-plan retention in the service.
- **Dependencies:** R15-F26.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Failure retains the previous plan exactly.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F45 — Scope tests use synthetic inventories

- **Purpose:** Tests that need a real device are tests that never run here.
- **Functionality:** The planner takes the installed set as input, so every case is testable on the JVM.
- **User Benefit:** Verified logic.
- **Technical Implementation:** Pure input, no `PackageManager`.
- **Dependencies:** R15-F01.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No Android type in the planner signature.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F46 — The tunnel rebuild preserves the scope

- **Purpose:** A rebuild for an unrelated reason can drop the per-app calls if they are not derived from the plan each time.
- **Functionality:** Every rebuild derives directives from the plan, never from cached call state.
- **User Benefit:** Scope survives reconnects.
- **Technical Implementation:** Plan is the single source.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Rebuild path calls the planner; no stored directive list.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F47 — A refusal does not silently fall back to whole-device filtering

- **Purpose:** Falling back from allow-list to everything would protect more than asked, which is also wrong.
- **Functionality:** Refusal keeps the previous scope; it never substitutes a different mode.
- **User Benefit:** Scope changes are always the user's.
- **Technical Implementation:** No fallback branch exists in the service mapping.
- **Dependencies:** R15-F08.
- **Resource Impact:** None.
- **Privacy and Security:** Respects intent in both directions.
- **Testing Requirements:** Refusal path has no alternate-mode call (inspection + test).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F48 — Scope screen explains the DNS-only model

- **Purpose:** A user expecting all traffic to be filtered will misread the scope list.
- **Functionality:** One sentence states that the tunnel filters DNS, not traffic.
- **User Benefit:** Correct expectations.
- **Technical Implementation:** Wording tied to F27.
- **Dependencies:** R15-F27.
- **Resource Impact:** None.
- **Privacy and Security:** Honest capability statement.
- **Testing Requirements:** Sentence present on the scope screen.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F49 — The default is the whole device

- **Purpose:** Changing the default to allow-list for new installs would silently reduce protection.
- **Functionality:** New installs default to exclude mode with an empty exclusion list, i.e. every app filtered.
- **User Benefit:** Protection by default.
- **Technical Implementation:** Default in the settings model, pinned by test.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Default resolves to exclude mode with zero exclusions; coverage equals installed count.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R15-F50 — Scope policy documented

- **Purpose:** The interaction of mode, own package, protected system packages and coverage is a matrix.
- **Functionality:** `docs/quality/APP_SCOPE_POLICY.md` states every rule, and the tests cite them.
- **User Benefit:** Reviewable behaviour.
- **Technical Implementation:** Documentation plus the pure planner as the executable form.
- **Dependencies:** R15-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Also records the permissions this feature deliberately does not take.
- **Testing Requirements:** Every documented rule has a test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 15 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | **F01** `AppScopePlan` (pure planner, 20 tests) |
| Rejected by policy | **F36** (broad package-visibility permission) |
| Proposed | 49 |
| Wired into the app | **0** — the service still builds `addDisallowedApplication` from the raw preference list; no allow-list path exists |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=660 failed=0` before this round's tests |
