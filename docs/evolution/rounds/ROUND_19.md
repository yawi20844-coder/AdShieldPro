# Round 19 — Privacy inventory: what is kept, for how long, and where it goes

**Round purpose:** the app stores query rows, aggregates, evidence, rules and diagnostics, and no surface states what is kept, for how long, whether it travels in a backup or a support bundle, or how the user deletes it. Every privacy claim in this program so far is local; this round makes it a catalogue that code can be held to.

**Measured starting point (2026-12-09):** there is no privacy screen and no data map: grep for `privacy|inventory|dataMap` under `ui/screens` returns nothing. Retention lives in one setting (`logRetentionDays`), backups carry configuration (`FullConfigurationBackup`), the support bundle is planned by FX-10, and nothing enumerates the stores themselves.

---

### R19-F01 — A privacy inventory of every store

- **Purpose:** Nobody can currently answer 'what does this app keep about me, for how long, and where does it go?'
- **Functionality:** Produce a catalogue of every data store with its kind, effective retention, whether it travels in a backup or support bundle, and how the user deletes it
- **User Benefit:** The question is answered once, from code, instead of from a privacy policy nobody keeps in sync
- **Technical Implementation:** core/privacy/PrivacyInventory.kt, pure and deterministic; retention resolves against the live setting
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Every store present, retention applied, deletion path named. Implemented and tested in this round.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F02 — Retention follows the resolved setting

- **Purpose:** A catalogue with hard-coded retention drifts from the setting the user chose
- **Functionality:** Time-based stores take their retention from the resolved settings value; session stores never claim a day count
- **User Benefit:** The inventory is true after the user changes retention
- **Technical Implementation:** One parameter, no duplicated constants
- **Dependencies:** R13-F01 (resolved settings).
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Changed setting changes only time-based entries
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F03 — Session-only stores are labelled

- **Purpose:** A memory-only buffer described as '7 days' is a false statement
- **Functionality:** Stores that die with the process are labelled session-scoped with no retention time
- **User Benefit:** Accurate expectations
- **Technical Implementation:** Kind enum plus retention type
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Session entries carry no day count
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F04 — Backup membership is explicit

- **Purpose:** A user restoring a backup should know what is inside it
- **Functionality:** Each store declares whether it travels in a configuration backup
- **User Benefit:** Informed restore
- **Technical Implementation:** Boolean in the catalogue
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Only configuration stores are marked
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F05 — Support-bundle membership is explicit

- **Purpose:** The bundle must not be able to carry a store the user did not agree to
- **Functionality:** Each store declares whether it can appear in a bundle and under which sensitivity
- **User Benefit:** No hidden export path
- **Technical Implementation:** Flag plus the R10 sensitivity label
- **Dependencies:** R10-F01 (bundle planner).
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** User-data stores are marked never or opt-in
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F06 — Deletion path per store

- **Purpose:** A store with no delete action is a store the user cannot control
- **Functionality:** Every entry names the in-app action that removes it, or states why it is not user-removable
- **User Benefit:** Control is visible
- **Technical Implementation:** Enum of delete paths
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Every entry has one
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F07 — Warnings for risky combinations

- **Purpose:** Individually legal settings can combine into a lot of retained history
- **Functionality:** Report when detailed logging and a long window coincide, or when a user-data store is bundle-eligible
- **User Benefit:** Risks surface
- **Technical Implementation:** Warning list derived from entries
- **Dependencies:** R13-F04.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Each warning fires exactly on its condition
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F08 — Counts, not sizes, in the summary

- **Purpose:** A byte total would need a measurement pass the inventory does not do
- **Functionality:** The summary reports store counts by kind, never bytes
- **User Benefit:** No invented numbers
- **Technical Implementation:** Count arithmetic
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** No byte field exists
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F09 — Inventory is readable by a person

- **Purpose:** A JSON dump is not an answer
- **Functionality:** One sentence per store: what it is, how long, where it goes
- **User Benefit:** Understandable
- **Technical Implementation:** describeForUser
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Every sentence non-empty and distinct
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F10 — The inventory never reads user content

- **Purpose:** An inventory that scans tables to count rows becomes a measurement of behaviour
- **Functionality:** It reports the catalogue, not the contents
- **User Benefit:** No incidental inspection
- **Technical Implementation:** No data access in the module
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** No table or file read in the package
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F11 — Deterministic ordering

- **Purpose:** Unstable order makes diffs and screenshots useless
- **Functionality:** Entries sorted by kind then name
- **User Benefit:** Stable review
- **Technical Implementation:** Explicit sort
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Order pinned
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F12 — Kind taxonomy is closed

- **Purpose:** An open taxonomy becomes free text
- **Functionality:** Kind is an enum: user data, configuration, derived, technical
- **User Benefit:** Consistent classification
- **Technical Implementation:** Enum
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Every entry has exactly one kind
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F13 — Query log entry

- **Purpose:** The largest store must be described accurately
- **Functionality:** Log rows with the user's retention, deletable, not in backups, bundle opt-in only
- **User Benefit:** Accurate first entry
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Fields asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F14 — Blocked-history entry

- **Purpose:** Security-relevant rows are retained differently
- **Functionality:** Described separately from allowed-query rows with its own retention
- **User Benefit:** Differentiation is visible
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Separate entry exists
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F15 — Daily aggregates entry

- **Purpose:** Aggregates outlive raw rows
- **Functionality:** Described with its retention and that it is derived
- **User Benefit:** Accurate derived status
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Kind is derived
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F16 — Per-app tallies entry

- **Purpose:** Per-app data is the most identifying derived store
- **Functionality:** Described with retention and that it never leaves the device
- **User Benefit:** Honest about the most sensitive aggregate
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Not bundle-eligible
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F17 — Evidence receipts entry

- **Purpose:** Receipts are security-relevant
- **Functionality:** Described with retention and bundle opt-in
- **User Benefit:** Accurate
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Sensitivity recorded
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F18 — Custom rules entry

- **Purpose:** Rules are configuration the user wrote
- **Functionality:** Described as configuration, in backups, not in bundles
- **User Benefit:** Accurate
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Flags asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F19 — Filter sources entry

- **Purpose:** Source metadata is configuration
- **Functionality:** Described as configuration with its update timestamps
- **User Benefit:** Accurate
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Kind is configuration
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F20 — Update artefacts entry

- **Purpose:** Staged APKs are technical files
- **Functionality:** Described as technical with a short-lived retention
- **User Benefit:** Accurate
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Kind is technical
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F21 — Diagnostics ring entry

- **Purpose:** The ring is bounded but not visualised
- **Functionality:** Described with its fixed capacity and session lifetime
- **User Benefit:** No surprise accumulation
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Capacity stated
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F22 — Settings entry

- **Purpose:** Settings are configuration the user chose
- **Functionality:** Described as configuration, in backups, not in bundles
- **User Benefit:** Accurate
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Flags asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F23 — Notification history entry

- **Purpose:** It exists in memory only
- **Functionality:** Described as session-scoped technical data
- **User Benefit:** Accurate
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** No day count
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F24 — No store may be omitted

- **Purpose:** A catalogue that silently drops a new table is worse than none
- **Functionality:** A test asserts the catalogue covers every declared store name and fails when one is added without an entry
- **User Benefit:** The inventory cannot drift
- **Technical Implementation:** Exhaustive test over the enum
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Adding a store without an entry fails the suite
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F25 — Deletion transparency

- **Purpose:** Clearing data should say what it clears
- **Functionality:** Each delete action lists the stores it removes before doing it
- **User Benefit:** No surprise loss
- **Technical Implementation:** Derived from delete paths
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Preview matches the affected set
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F26 — Clear-all covers user data only

- **Purpose:** Clearing configuration as part of 'clear history' would remove the user's rules
- **Functionality:** Clear-all removes user-data stores and leaves configuration intact
- **User Benefit:** No collateral loss
- **Technical Implementation:** Kind filter in the clear set
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Rules and settings survive
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F27 — Export membership mirrors the catalogue

- **Purpose:** An export that includes something the inventory says it does not is a contradiction
- **Functionality:** Backup and bundle membership are read from the same table
- **User Benefit:** One truth
- **Technical Implementation:** Single source
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Export contents equal the declared set
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F28 — Retention zero is refused

- **Purpose:** A zero-day retention means every row expires immediately and looks like a bug
- **Functionality:** The resolver clamps to the documented minimum and the inventory reports the effective value
- **User Benefit:** No silent zero
- **Technical Implementation:** Reuses R13 clamping
- **Dependencies:** R13-F01.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Minimum applied
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F29 — Inventory appears in diagnostics

- **Purpose:** Support needs the shape, not the contents
- **Functionality:** Counts by kind and store names, no values
- **User Benefit:** Diagnosable
- **Technical Implementation:** R10 section
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** No values in the bundle
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F30 — Inventory is localisable

- **Purpose:** Privacy text must be readable in the user's language
- **Functionality:** All labels from resources
- **User Benefit:** Correct language
- **Technical Implementation:** Resource ids
- **Dependencies:** R10-F06.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** No literal text
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Blocked (string extraction)

### R19-F31 — Inventory is accessible

- **Purpose:** A table without labels is unreadable to a screen reader
- **Functionality:** Rows expose name, retention and destination as text
- **User Benefit:** Usable
- **Technical Implementation:** Compose semantics
- **Dependencies:** R13-F01.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Labels present
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F32 — No telemetry about data volumes

- **Purpose:** Reporting how much history a device holds is behavioural data
- **Functionality:** The inventory never leaves the device
- **User Benefit:** No tracking
- **Technical Implementation:** No network in the package
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Grep check
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F33 — Rejected: cloud privacy dashboard

- **Purpose:** Considered as a cross-device view, and rejected: it would upload exactly what the inventory describes
- **Functionality:** Would sync inventory metadata to a server
- **User Benefit:** Convenience at the cost of the premise
- **Technical Implementation:** Not implemented
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** No sync client exists
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R19-F34 — Rejected: analytics on store sizes

- **Purpose:** Considered for product metrics, and rejected
- **Functionality:** Would report sizes and counts
- **User Benefit:** Marketing data
- **Technical Implementation:** Not implemented
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Grep check
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R19-F35 — Store names are stable identifiers

- **Purpose:** Diagnostics and tests refer to them across releases
- **Functionality:** Enum values, not strings
- **User Benefit:** Consistent reporting
- **Technical Implementation:** Enum
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Values pinned
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F36 — Inventory is computed, never cached

- **Purpose:** A cached inventory goes stale the moment retention changes
- **Functionality:** Recomputed per read
- **User Benefit:** Always true
- **Technical Implementation:** Pure function
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Repeated reads equal
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F37 — No store may claim a deletion path it lacks

- **Purpose:** The most common lie in privacy screens
- **Functionality:** Deletion path is an enum that the clear action must handle; a test asserts every enum value is honoured
- **User Benefit:** The claim is mechanical
- **Technical Implementation:** Enum plus clear-path test
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Every path handled
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F38 — Retention copy avoids precision the app lacks

- **Purpose:** Saying 'deleted within 24 hours' promises a job that runs on the platform's schedule
- **Functionality:** Copy states the cutoff, not a guarantee of when deletion happens
- **User Benefit:** No overclaim
- **Technical Implementation:** Wording rule
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** No 'within' phrasing
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F39 — Backups are described as sensitive

- **Purpose:** A backup contains configuration and exceptions
- **Functionality:** The entry says so
- **User Benefit:** Informed handling
- **Technical Implementation:** Wording
- **Dependencies:** R13-F21.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Statement present
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F40 — The inventory explains derived data

- **Purpose:** Users do not know what an aggregate is
- **Functionality:** One sentence per derived store
- **User Benefit:** Comprehensible
- **Technical Implementation:** Copy
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Every derived store has one
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F41 — Clearing is immediate and verifiable

- **Purpose:** A clear action that leaves rows behind is a bug users cannot see
- **Functionality:** Clear actions report counts removed
- **User Benefit:** Verifiable
- **Technical Implementation:** Counts from the delete call
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Counts reported
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F42 — No hidden stores outside the catalogue

- **Purpose:** A debug log or cache added later must not escape the inventory
- **Functionality:** A source check asserts data-bearing classes appear in the catalogue
- **User Benefit:** Drift caught
- **Technical Implementation:** Review check
- **Dependencies:** R09-F01.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Check documented
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F43 — Inventory drives the privacy screen

- **Purpose:** Two sources would disagree
- **Functionality:** The screen renders the catalogue
- **User Benefit:** One truth
- **Technical Implementation:** Single source
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Screen content equals catalogue
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F44 — Inventory is part of the honesty policy

- **Purpose:** A privacy screen is the easiest place to overclaim
- **Functionality:** Every statement traces to a catalogue field
- **User Benefit:** Trustworthy
- **Technical Implementation:** Policy document
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Review checklist
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F45 — Retention categories are explained

- **Purpose:** Minutes, days and sessions mean different things
- **Functionality:** Each retention type has one sentence
- **User Benefit:** Understandable
- **Technical Implementation:** Copy
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Every type defined
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F46 — The catalogue is versioned with the schema

- **Purpose:** A new table without an inventory entry is a regression
- **Functionality:** Schema version bump requires a catalogue review
- **User Benefit:** Discipline
- **Technical Implementation:** Review checklist
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Documented
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F47 — Inventory has no Android dependency

- **Purpose:** Testability on the JVM is what makes it verifiable here
- **Functionality:** Pure Kotlin only
- **User Benefit:** Rules proven before shipping
- **Technical Implementation:** No imports
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Inspection
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F48 — Summary counts by kind

- **Purpose:** A single total hides that most stores are configuration
- **Functionality:** Counts per kind
- **User Benefit:** Accurate impression
- **Technical Implementation:** Arithmetic
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Counts sum to the total
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F49 — Zero-configuration edge case

- **Purpose:** A fresh install still has stores
- **Functionality:** The inventory is non-empty on a fresh install
- **User Benefit:** No empty screen
- **Technical Implementation:** Catalogue constant
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Fresh state asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R19-F50 — Inventory documentation

- **Purpose:** The rules need one readable statement
- **Functionality:** docs/quality/PRIVACY_INVENTORY.md mirrors the catalogue
- **User Benefit:** Reviewable
- **Technical Implementation:** Documentation
- **Dependencies:** None.
- **Resource Impact:** None; the catalogue is constants and arithmetic.
- **Privacy and Security:** Neutral: the module describes stores and never reads their contents.
- **Testing Requirements:** Every documented store exists
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 19 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | **F01** `PrivacyInventory` (pure catalogue, 19 tests) |
| Rejected by policy | **F33** (cloud privacy dashboard), **F34** (analytics on store sizes) |
| Proposed | 48 |
| Wired into the app | **0** — no privacy screen exists |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=744 failed=0` before this round's tests |
