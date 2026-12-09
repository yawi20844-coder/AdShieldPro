# Round 13 — Settings integrity: effective configuration, conflicts and migration

**Round purpose:** settings are the contract between the user and the product, and today they are
resolved by a chain of `getOrDefault` calls. A corrupted or unknown value silently becomes a default,
an out-of-range number is clamped at write time with no trace, and combinations that contradict each
other (auto-update off with an interval, boot-start with nothing to restore) are never mentioned.

**Measured starting point (2026-12-09):**

- `UserPreferencesRepository.settingsFlow` resolves enums with
  `runCatching { Enum.valueOf(...) }.getOrDefault(default)`. A stored value the user never chose —
  because of corruption, a downgrade, or a hand-edited backup — becomes indistinguishable from a
  deliberate choice (`ProtectionMode.STANDARD`, `DnsProtocol.DOH`, `DarkThemePreference.DARK`).
- Writes clamp silently: `setLogRetentionDays` uses `coerceIn(1, 90)`,
  `setAutoUpdateFilters` clamps the interval to `6..168`, `setGameTempWarning` clamps `36..50`. The
  caller is never told its request was modified.
- There is **no settings schema version** anywhere in the repository (grep for
  `settingsVersion`/`SCHEMA_VERSION` in `data/local/preferences` returns nothing), so a future
  migration has no anchor and a downgrade has no detection.
- Cross-setting coherence is unmodelled: auto-update can be off while an interval is stored,
  boot-start can be on while the VPN has never been started (so `RestoreDecision` would skip it), and
  detailed logging can be on with a 90-day window — the storage cost of which round 09 exists to bound.

**Already owned elsewhere:** portable settings validation for backups
(`ConfigurationSettingsValidator`), restore decision semantics (FX-04), retention planning (FX-09),
power policy (FX-08). This round adds **resolution, disclosure and versioning**.

---

### R13-F01 — One resolver that produces the effective configuration

- **Purpose:** Every consumer currently re-implements fallbacks, so two screens can disagree about the same stored value.
- **Functionality:** Given raw stored values (absent, valid, or nonsense) and a policy, produce one typed effective configuration plus an itemised list of every adjustment made and every cross-setting conflict found.
- **User Benefit:** The app behaves as one app, and any deviation from what the user chose is visible.
- **Technical Implementation:** `core/settings/SettingsResolver.kt` (pure, deterministic); unknown enums fall back to the documented default **with an adjustment record**, ranges clamp **with a record**, and conflicts are reported rather than resolved away.
- **Dependencies:** None.
- **Resource Impact:** One pass per settings read; arithmetic and parsing only.
- **Privacy and Security:** Values are configuration; no user content is read.
- **Testing Requirements:** Unknown enum, clamped range, absent value, conflicts, determinism, idempotence. **Implemented and tested in this round.**
- **Priority:** Critical
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R13-F02 — Unknown values are never presented as choices

- **Purpose:** A default that appears because the stored value was unreadable looks exactly like a choice the user made.
- **Functionality:** Any fallback due to an unreadable stored value produces an adjustment naming the field, the raw value and the effective value.
- **User Benefit:** The app can say "your saved value could not be read" instead of quietly changing behaviour.
- **Technical Implementation:** Adjustment list from F01 consumed by the settings screen.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Raw garbage yields one adjustment with the raw text; valid value yields none.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F03 — Clamping is disclosed

- **Purpose:** A number silently changed on write is a small lie that compounds.
- **Functionality:** Out-of-range stored or requested values produce an adjustment stating the stored value, the accepted range and the effective value.
- **User Benefit:** No mystery about why 500 days became 90.
- **Technical Implementation:** Repository writes route their clamp through the same range constants the resolver uses, so they cannot diverge.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Lower and upper boundaries; boundary values themselves produce no adjustment; both write path and read path agree.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F04 — Cross-setting conflicts are reported

- **Purpose:** Some combinations are contradictory but individually legal, and nothing says so.
- **Functionality:** Reports: an interval stored while auto-update is off (orphaned), detailed logging with a long retention window (storage), and boot-start enabled while the VPN has no active preference (nothing to restore).
- **User Benefit:** A user can see why a setting does not do what they expect.
- **Technical Implementation:** Pure rules over the effective configuration with stable ids.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Each rule fires exactly when its condition holds; no conflict on defaults; ids stable.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F05 — A settings schema version

- **Purpose:** Without a version, migration cannot be written and downgrade cannot be detected.
- **Functionality:** Stored settings carry an integer version; the resolver reports the version it read and the version it expects.
- **User Benefit:** Future upgrades do not have to guess.
- **Technical Implementation:** One preference key, written with every settings mutation.
- **Dependencies:** R13-F01.
- **Resource Impact:** One integer.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Absent version treated as first run; present version round-trips.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F06 — Tolerating a future version

- **Purpose:** Installing an older build over a newer one must not wipe settings quietly.
- **Functionality:** A stored version above the expected one is reported as an adjustment, values are preserved, and nothing is auto-reset.
- **User Benefit:** Downgrades are survivable.
- **Technical Implementation:** Version comparison before any migration step.
- **Dependencies:** R13-F05.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Future version yields the adjustment and no value changes; equal and older versions behave normally.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F07 — A migration runner with recorded steps

- **Purpose:** Ad-hoc migrations scattered through the repository are unauditable and untestable.
- **Functionality:** Ordered migration steps `(from → to)` with a description, applied only when the stored version is older, each producing a record.
- **User Benefit:** Every upgrade is explainable.
- **Technical Implementation:** `core/settings/SettingsMigrations.kt`; steps are pure functions over the raw map.
- **Dependencies:** R13-F05.
- **Resource Impact:** One pass on upgrade only.
- **Privacy and Security:** Migrations never add network calls or identifiers.
- **Testing Requirements:** Steps applied in order; idempotent re-run; a failing step aborts with the original data intact.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F08 — Orphaned settings are kept, not reset

- **Purpose:** Deleting an inert value discards a user's intent if they turn the parent setting back on.
- **Functionality:** The interval stored while auto-update is off is preserved and remains effective for when it is re-enabled; only a conflict is reported.
- **User Benefit:** Turning updates back on restores the chosen interval.
- **Technical Implementation:** The resolver never rewrites storage; it describes.
- **Dependencies:** R13-F04.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Value survives resolution; conflict reported; re-enabling uses the stored value.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F09 — Default provenance in the UI

- **Purpose:** "Why is this 24 hours?" has no answer today.
- **Functionality:** Each setting can show whether its current value came from the user, a migration, or the documented default.
- **User Benefit:** The user can tell their choice from the app's.
- **Technical Implementation:** Effective configuration carries provenance per field.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Provenance for each source; never guesses "user" when the value was defaulted.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F10 — Reset one setting to its documented default

- **Purpose:** Un-setting a value is impossible today except by guessing what the default was.
- **Functionality:** A per-setting reset that removes the stored key and lets the default apply.
- **User Benefit:** Reversible experimentation.
- **Technical Implementation:** Delete key + re-resolve.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Reset restores the documented default; other keys untouched.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F11 — Reset everything, with a preview

- **Purpose:** A global reset that silently drops custom resolvers and exceptions is destructive.
- **Functionality:** Shows every field that will change, requires confirmation, and offers export first.
- **User Benefit:** No accidental loss.
- **Technical Implementation:** Diff computed by the resolver against defaults.
- **Dependencies:** R13-F10.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Preview equals applied diff; cancel changes nothing.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F12 — Restore shows a settings diff

- **Purpose:** Restoring a backup silently replaces current settings, including a custom resolver the user tuned.
- **Functionality:** Before applying, list changed fields old → new, with the fields the backup does not contain marked as preserved.
- **User Benefit:** Informed restore.
- **Technical Implementation:** Resolver comparison of current and candidate raw maps.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Values are shown only to the user restoring their own backup.
- **Testing Requirements:** Diff accuracy; unknown fields preserved; null resolver preserves current (existing behaviour).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F13 — Backup schema versioning

- **Purpose:** A backup written by a newer build must fail loudly, not restore partially.
- **Functionality:** Backup carries a schema version; a newer one is rejected with an explanation, an older one is migrated by F07.
- **User Benefit:** No half-restored configurations.
- **Technical Implementation:** Existing backup path gains a version field.
- **Dependencies:** R13-F07.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Newer rejected, older migrated, malformed rejected as one batch (existing behaviour retained).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F14 — Validation errors name their field

- **Purpose:** "Invalid configuration" does not tell a user what to fix.
- **Functionality:** Each validation failure carries the field path and a one-line reason, and the screen highlights the field.
- **User Benefit:** Self-service repair.
- **Technical Implementation:** Extend `ConfigurationSettingsValidator` results with field ids.
- **Dependencies:** Existing validator.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every rejection reason maps to a field; no message without a field.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F15 — No partial apply on invalid restore

- **Purpose:** A restore that writes the valid half is worse than one that writes nothing.
- **Functionality:** The whole candidate is validated and resolved before any write; invalidity aborts with the database untouched.
- **User Benefit:** Predictable outcomes.
- **Technical Implementation:** Existing one-batch validation extended to the settings half.
- **Dependencies:** R13-F14.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Invalid candidate leaves every key unchanged; valid candidate applies all.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F16 — Atomic settings writes

- **Purpose:** A crash mid-write can leave a mixed configuration (new mode, old resolver).
- **Functionality:** Multi-key writes happen in one `DataStore.edit` transaction.
- **User Benefit:** No torn state after a crash.
- **Technical Implementation:** Single edit block for related keys.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Crash injection between keys is impossible by construction; grouped writes asserted by test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F17 — Serialised settings mutations

- **Purpose:** Two concurrent writers can interleave a read-modify-write on the same key.
- **Functionality:** All mutations go through a single mutex, and the resolver reads a consistent snapshot.
- **User Benefit:** No lost updates.
- **Technical Implementation:** Existing `editSettings` plus a repository-level mutex.
- **Dependencies:** R13-F16.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Concurrent increments reach the exact total; no lost update.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F18 — One snapshot per screen composition

- **Purpose:** Independent reads during a change can make one screen show two states.
- **Functionality:** Consumers read the settings flow once per composition and pass the value down.
- **User Benefit:** Consistent UI.
- **Technical Implementation:** State held at the screen root.
- **Dependencies:** R13-F01.
- **Resource Impact:** Fewer reads.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No consumer collects the flow twice in one screen (review + lint rule).
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F19 — Corrupt settings file handling

- **Purpose:** A corrupted DataStore file currently behaves however the exception path lands.
- **Functionality:** Corruption is caught, settings revert to documented defaults, and an adjustment tells the user what happened.
- **User Benefit:** The app starts instead of crashing, and does not lie about why.
- **Technical Implementation:** Corrupted-file handler with an explicit, logged adjustment.
- **Dependencies:** R13-F01.
- **Resource Impact:** One-time reset.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Corrupt input path returns defaults plus one adjustment; no crash.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs DataStore integration)

### R13-F20 — Failed writes are surfaced

- **Purpose:** A settings write that silently fails looks like a toggle that does not stick.
- **Functionality:** Write failures produce a typed result the UI renders, and the displayed value reverts.
- **User Benefit:** No phantom toggles.
- **Technical Implementation:** `Result`-returning setters; UI reverts optimistic state on failure.
- **Dependencies:** R13-F17.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Failure path reverts; success path persists; no silent catch.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F21 — Sensitive values and backups

- **Purpose:** The portable configuration deliberately includes the resolver, exceptions and excluded apps; a backup is therefore sensitive.
- **Functionality:** Backup export warns that it contains configuration and is not encrypted; nothing secret is included because none is stored.
- **User Benefit:** No false sense that the file is harmless.
- **Technical Implementation:** Wording plus a documented inventory of portable keys.
- **Dependencies:** R13-F12.
- **Resource Impact:** None.
- **Privacy and Security:** Honest disclosure rather than invented encryption.
- **Testing Requirements:** Warning present; inventory matches the code's key list.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F22 — Free-text normalisation rules

- **Purpose:** Custom resolver fields accept near-identical strings with different whitespace and case.
- **Functionality:** Trim, lowercase where the format allows, reject embedded whitespace — one documented rule per field.
- **User Benefit:** Predictable validation.
- **Technical Implementation:** Existing validator behaviour, documented and tested once.
- **Dependencies:** `ConfigurationSettingsValidator`.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Table of accepted/rejected inputs per field.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F23 — List canonicalisation

- **Purpose:** Excluded-app and browser-exception sets can accumulate duplicates and case variants.
- **Functionality:** Canonical form (lowercase package, lowercased host) and a hard size bound, reported when the bound is hit.
- **User Benefit:** Lists behave consistently and cannot grow unbounded.
- **Technical Implementation:** Canonicalisation at write, bound check before insert.
- **Dependencies:** R13-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Case variants collapse; bound rejection message names the limit.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F24 — Excluded-app list bound

- **Purpose:** An unbounded exclusion list is a silent protection hole.
- **Functionality:** A documented maximum with a clear message, and a count shown next to the setting.
- **User Benefit:** Visible scope of the hole the user has opened.
- **Technical Implementation:** Constant plus UI count.
- **Dependencies:** R13-F23.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Makes reduced coverage explicit — the same honesty rule as elsewhere.
- **Testing Requirements:** Bound enforced; count accurate; zero state honest.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F25 — Browser exception list bound

- **Purpose:** Same argument as F24, different list.
- **Functionality:** Bounded list with count and a warning that exceptions reduce protection.
- **User Benefit:** Transparency.
- **Technical Implementation:** Shared bound constant.
- **Dependencies:** R13-F24.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Bound, count, warning text present.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F26 — Custom selector validation

- **Purpose:** Arbitrary cosmetic selector text is injected into a WebView path and can be malformed or abusive.
- **Functionality:** Length and character bounds, count bound, and rejection with a reason.
- **User Benefit:** No self-inflicted breakage.
- **Technical Implementation:** Pure validator used at write time.
- **Dependencies:** R13-F23.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Reduces injection surface.
- **Testing Requirements:** Overlong, control characters, over-count; valid selector accepted.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F27 — Gaming profile fallback is disclosed

- **Purpose:** `GamingProfile` is parsed the same silent way as other enums.
- **Functionality:** An unreadable profile falls back to `BALANCED` with an adjustment.
- **User Benefit:** No phantom "Balanced" the user never chose.
- **Technical Implementation:** Through the single resolver (F01).
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Garbage → BALANCED + adjustment; valid values pass through.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F28 — Battery mode fallback is disclosed

- **Purpose:** Same class of bug as F27 for the optimizer's battery mode.
- **Functionality:** Unreadable value → documented default + adjustment.
- **User Benefit:** Honest state.
- **Technical Implementation:** Through the resolver.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Garbage → default + adjustment; valid values pass through.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F29 — Theme preference fallback

- **Purpose:** The theme enum has a documented default, and a bad value should not silently pick one.
- **Functionality:** Fallback reported; system-theme option respected where present.
- **User Benefit:** Predictable appearance.
- **Technical Implementation:** Through the resolver.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Garbage → documented default + adjustment.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F30 — Numeric inputs are bounded at the source

- **Purpose:** A text field that accepts 999999 and then clamps is a bad interaction.
- **Functionality:** The input enforces the same range constants and shows the accepted range.
- **User Benefit:** No surprise correction.
- **Technical Implementation:** Shared constants (R13-F03).
- **Dependencies:** R13-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Same constants used by UI and resolver (single source assertion).
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F31 — Settings search does not log

- **Purpose:** Searching for an excluded app or a resolver name is a signal that must not be recorded.
- **Functionality:** Search state is memory-only and emits no event.
- **User Benefit:** No incidental record.
- **Technical Implementation:** No diagnostics event from the field; asserted by grep.
- **Dependencies:** R10-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Removes a logging path.
- **Testing Requirements:** Grep test; state cleared with the screen.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F32 — Settings changes are auditable locally

- **Purpose:** "It changed by itself" needs an answer.
- **Functionality:** Setting changes emit typed events (key, old→new bucket) to the local diagnostics ring; free-text values record only "changed".
- **User Benefit:** Explainable behaviour.
- **Technical Implementation:** R10-F19 realised through the resolver.
- **Dependencies:** R10-F19.
- **Resource Impact:** Bounded.
- **Privacy and Security:** No free-text values recorded.
- **Testing Requirements:** Key names recorded; values never recorded; bounded.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F33 — Conflicts are shown as a banner, not a toast

- **Purpose:** A transient toast for a persistent condition is a bug.
- **Functionality:** Conflicts render inline next to the affected setting and in a summary area, and disappear when resolved.
- **User Benefit:** The state is discoverable later.
- **Technical Implementation:** Conflict list from F04.
- **Dependencies:** R13-F04.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Banner persists across recomposition; disappears when the condition clears.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F34 — "Advanced" means advanced

- **Purpose:** Labelling every switch "advanced" hides which ones can break protection.
- **Functionality:** Only settings that change filtering or resolution behaviour carry the label, and each carries a one-line consequence.
- **User Benefit:** Informed risk.
- **Technical Implementation:** Explicit list of advanced keys with consequences, asserted.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every advanced key has a consequence string; non-behavioural settings are not labelled.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F35 — Cloud settings sync

- **Purpose:** Considered as a convenience, and rejected: syncing configuration requires an account, an identifier and a server, none of which this product has or should gain.
- **Functionality:** Would synchronise settings across devices.
- **User Benefit:** Convenience, paid for with identity.
- **Technical Implementation:** Not implemented.
- **Dependencies:** Would need identity and a backend.
- **Resource Impact:** None.
- **Privacy and Security:** An account tied to a VPN configuration is exactly the correlation the product avoids. Rejected.
- **Testing Requirements:** CI check that no sync client exists.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R13-F36 — No settings are fetched from the network

- **Purpose:** Remote defaults or "recommended" settings would make behaviour depend on a server the user cannot see.
- **Functionality:** Every default is compiled in and documented; the settings package has no network dependency.
- **User Benefit:** Configuration cannot be changed behind the user's back.
- **Technical Implementation:** Package architecture check.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Removes a remote-control channel.
- **Testing Requirements:** Architecture test asserting no HTTP client in the settings package.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F37 — Settings integrity check in diagnostics

- **Purpose:** Support needs to know whether a settings problem is corruption or a choice.
- **Functionality:** Reports count of adjustments and conflicts, the schema version and whether a migration ran — no values.
- **User Benefit:** Faster triage.
- **Technical Implementation:** R10-F01 section with `INTERNAL` sensitivity.
- **Dependencies:** R13-F01, R10-F01.
- **Resource Impact:** Small.
- **Privacy and Security:** Counts and versions only.
- **Testing Requirements:** Bundle section contains no setting values; counts match the resolution.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F38 — Redacted settings export for support

- **Purpose:** Reproducing a configuration problem sometimes needs the shape of the configuration.
- **Functionality:** An export listing keys and value *categories* (default/custom/bounded), never free text, never lists.
- **User Benefit:** Help without disclosure.
- **Technical Implementation:** Reuses F21's inventory.
- **Dependencies:** R13-F21.
- **Resource Impact:** Small.
- **Privacy and Security:** Categories only; list lengths only.
- **Testing Requirements:** No custom resolver string, no package name, no exception host appears.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F39 — One table of documented defaults

- **Purpose:** Defaults currently live in three places (DataStore reads, `AppSettingsState`, UI).
- **Functionality:** A single table describes every default, its range and its consequence.
- **User Benefit:** Consistent behaviour and documentation.
- **Technical Implementation:** Markdown table plus the resolver's constants.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Table entries equal resolver constants (test parses the table).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F40 — Defaults are asserted, not assumed

- **Purpose:** A default changed by accident alters behaviour for every user who never touched it.
- **Functionality:** A test pins every default value; changing one requires changing the test.
- **User Benefit:** Stable behaviour across releases.
- **Technical Implementation:** Table-driven test over the defaults.
- **Dependencies:** R13-F39.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every field pinned.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F41 — No hidden mutation on upgrade

- **Purpose:** An upgrade that flips a default changes behaviour without consent.
- **Functionality:** Migration never changes a value the user explicitly set; only absent values are defaulted by the new version.
- **User Benefit:** Upgrades do not rewrite choices.
- **Technical Implementation:** Migration rules distinguish present from absent.
- **Dependencies:** R13-F07.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Present user value survives migration; absent value takes the new default with a record.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F42 — Feature flags stay off by default

- **Purpose:** The program's integration flags (FX-01…FX-12) will be default-off when wired; a settings round must not change that.
- **Functionality:** Every flag resolves to off unless explicitly enabled, and the resolver reports the flag set.
- **User Benefit:** No surprise behaviour from a half-wired feature.
- **Technical Implementation:** Flags resolved through the same table.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Defaults all false; enabling one does not enable another.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F43 — A state machine for settings transitions

- **Purpose:** Some settings imply sequences (changing protocol invalidates resolver validation, changing mode reprocesses rules).
- **Functionality:** A small documented state machine states which re-derivations a change triggers.
- **User Benefit:** No stale derived state after a change.
- **Technical Implementation:** Pure transition table plus consumer invalidation.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every change kind triggers its documented re-derivation; no transition is unhandled.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F44 — Resolution is idempotent

- **Purpose:** Resolving an already-resolved configuration must not drift.
- **Functionality:** `resolve(effectiveAsRaw) == effective` for every field.
- **User Benefit:** No slow mutation over repeated reads.
- **Technical Implementation:** Property asserted in tests.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Idempotence over a fixture set and a generated set.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F45 — Resolution never throws on arbitrary input

- **Purpose:** A settings read is on the startup path; an exception there is a crash loop.
- **Functionality:** Any string, any integer, any absence resolves to a value plus an adjustment.
- **User Benefit:** The app always starts.
- **Technical Implementation:** Total functions; no `require` on stored data.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Random-string sweep across every enum field; no exception.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F46 — Settings size bound

- **Purpose:** Lists and free text are the only unbounded parts of the configuration.
- **Functionality:** Total serialised size is bounded and reported when exceeded.
- **User Benefit:** No storage surprises.
- **Technical Implementation:** Bound check at write.
- **Dependencies:** R13-F23.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Over-bound write rejected with a reason; exact boundary accepted.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F47 — Locale-independent parsing

- **Purpose:** Number parsing that follows the device locale turns "1,5" into 15 on some devices.
- **Functionality:** All persisted numbers parse with a fixed locale; UI input parses with the user's locale and converts once.
- **User Benefit:** Values mean the same everywhere.
- **Technical Implementation:** Explicit locale at both boundaries.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Comma-decimal locale input; persisted values parse identically across locales.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F48 — One enforcement point

- **Purpose:** Two resolvers are worse than none: they diverge.
- **Functionality:** Every consumer reads the effective configuration from the resolver; no screen re-implements a fallback.
- **User Benefit:** The app cannot disagree with itself.
- **Technical Implementation:** `settingsFlow` delegates to the resolver.
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Grep for `getOrDefault` in preference consumers; zero remaining.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F49 — Invalid values are never displayed as chosen

- **Purpose:** The UI is where the lie becomes visible to the user.
- **Functionality:** A field with an adjustment shows a small marker and an explanation, and offers the reset from F10.
- **User Benefit:** The screen tells the truth about where the value came from.
- **Technical Implementation:** Adjustment list joined to fields.
- **Dependencies:** R13-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Marker present for each adjustment kind; absent when clean.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R13-F50 — Settings governance policy

- **Purpose:** Everything above depends on defaults and migrations being treated as product decisions, not incidental code.
- **Functionality:** A written policy: defaults are documented, changes require a test change, migrations never overwrite explicit choices, and no setting is fetched remotely.
- **User Benefit:** Predictable behaviour release after release.
- **Technical Implementation:** `docs/quality/SETTINGS_GOVERNANCE.md`.
- **Dependencies:** R13-F39, R13-F41, R13-F36.
- **Resource Impact:** None.
- **Privacy and Security:** Also prevents settings from becoming a remote-control channel.
- **Testing Requirements:** Review checklist; F39/F40/F41/F48 tests enforce the mechanical parts.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 13 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | **F01** `SettingsResolver` (pure resolver, 20 tests) |
| Rejected by policy | **F35** (cloud settings sync) |
| Proposed | 49 |
| Wired into the app | **0** — `settingsFlow` still resolves with `runCatching { … }.getOrDefault(…)` |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=619 failed=0` before this round's tests |
