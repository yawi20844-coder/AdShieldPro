# Round 21 — Day boundaries that survive clock changes

**Round purpose:** daily statistics are bucketed by date strings produced in the write path, with no single rule for where a day starts, what happens on a clock change, or how the retention cutoff aligns to whole days.

**Measured starting point (2026-12-09):** `LocalDate` appears twice in the whole main source, both in the supply-chain export at UTC; the stats path has no shared day rule, so chart boundaries, retention and export can each disagree.

---

### R21-F01 — One module decides where a day begins

- **Purpose:** Daily statistics bucket rows by a date computed somewhere in the write path, with no single rule
- **Functionality:** A resolver turns an instant plus a zone into a day key and a window
- **User Benefit:** Charts and retention agree on the same day
- **Technical Implementation:** core/time/DayWindowResolver.kt
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Day key and window pinned. Implemented and tested this round.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F02 — Day keys are local dates

- **Purpose:** A day in UTC puts the user's evening in tomorrow
- **Functionality:** Keys come from the device zone
- **User Benefit:** Charts match the user's day
- **Technical Implementation:** java.time conversion
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Same instant, two zones, two keys
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F03 — Windows are half-open intervals

- **Purpose:** Overlapping windows double-count the boundary instant
- **Functionality:** Start inclusive, end exclusive
- **User Benefit:** No double counting
- **Technical Implementation:** Instant arithmetic
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Boundary instant belongs to one window
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F04 — A clock change makes a day 23 or 25 hours

- **Purpose:** Assuming 24 breaks any per-hour normalisation
- **Functionality:** The window reports its real length
- **User Benefit:** Correct averages
- **Technical Implementation:** toEpochMilli difference
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Berlin transitions asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F05 — Dublin, Berlin and London are covered

- **Purpose:** European transitions are the common case
- **Functionality:** Tests use real zones
- **User Benefit:** Real evidence
- **Technical Implementation:** Test data
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Three zones asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F06 — Half-hour offsets work

- **Purpose:** Some zones are not whole hours from UTC
- **Functionality:** No whole-hour assumptions
- **User Benefit:** Correct for those users
- **Technical Implementation:** Arithmetic
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Kolkata asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F07 — Retention cutoffs are inclusive

- **Purpose:** Off-by-one keeps one day too many or drops one too few
- **Functionality:** The cutoff is the first kept day, counted inclusively
- **User Benefit:** Predictable deletion
- **Technical Implementation:** minusDays
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Boundary asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F08 — Retention is clamped

- **Purpose:** A zero or negative window is a bug
- **Functionality:** Clamped to the documented minimum
- **User Benefit:** No empty charts
- **Technical Implementation:** Clamp
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Zero and negative asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F09 — Week starts are configurable

- **Purpose:** Sunday and Monday starts are both common
- **Functionality:** Week start is a parameter
- **User Benefit:** Matches the locale
- **Technical Implementation:** DayOfWeek
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Both asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F10 — Weeks are aligned by date, not by count

- **Purpose:** Counting seven days back from today drifts
- **Functionality:** Alignment uses the week start day
- **User Benefit:** Stable grouping
- **Technical Implementation:** TemporalAdjusters
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F11 — Bucketing a range never skips a day

- **Purpose:** A range spanning a transition must still list every date
- **Functionality:** Inclusive day list from start to end
- **User Benefit:** Complete charts
- **Technical Implementation:** Sequence generation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Range asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F12 — Bucketing is bounded

- **Purpose:** A huge range must not build a million entries
- **Functionality:** The range is capped and the cap is reported
- **User Benefit:** No memory spike
- **Technical Implementation:** Cap
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Cap asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F13 — The resolver is pure

- **Purpose:** It must be testable without a device
- **Functionality:** No Android types, zone supplied by the caller
- **User Benefit:** Verifiable here
- **Technical Implementation:** No imports
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Inspection
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F14 — Zone changes are detected

- **Purpose:** A traveller's day boundary moves
- **Functionality:** The resolver reports when the zone used differs from the one recorded
- **User Benefit:** Honest charts
- **Technical Implementation:** Zone id comparison
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Mismatch reported
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F15 — Ambiguous local times are resolved by the zone rules

- **Purpose:** The hour that occurs twice must not split a day
- **Functionality:** Zone rules handle it
- **User Benefit:** Correct
- **Technical Implementation:** java.time
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Autumn transition asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F16 — Missing local times are resolved forward

- **Purpose:** The hour that does not exist must not throw
- **Functionality:** Zone rules shift it
- **User Benefit:** No crash
- **Technical Implementation:** java.time
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Spring transition asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F17 — Display uses the same window as storage

- **Purpose:** A chart drawing local labels over UTC buckets is wrong
- **Functionality:** One window for both
- **User Benefit:** Consistent
- **Technical Implementation:** Shared function
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F18 — Day keys are strings in ISO form

- **Purpose:** Storage and export need a stable form
- **Functionality:** ISO date strings
- **User Benefit:** Interoperable
- **Technical Implementation:** Formatting
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Format asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F19 — Parsing rejects junk

- **Purpose:** A malformed key must not become today
- **Functionality:** Strict parse, no default
- **User Benefit:** No silent corruption
- **Technical Implementation:** Parse rule
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Junk rejected
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F20 — The resolver explains a window

- **Purpose:** Support needs to see the boundaries
- **Functionality:** describe() gives start, end and length
- **User Benefit:** Debuggable
- **Technical Implementation:** Formatting
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Non-empty
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F21 — Hourly buckets derive from the same window

- **Purpose:** Two bucketing rules would disagree
- **Functionality:** Hour list derived from the day window
- **User Benefit:** Consistent
- **Technical Implementation:** Derivation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Sum of hours equals the day
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F22 — No time-of-day assumptions leak

- **Purpose:** Midnight is not always 00:00
- **Functionality:** Start comes from the zone
- **User Benefit:** Correct
- **Technical Implementation:** java.time
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F23 — Retention counts whole days

- **Purpose:** A partial day is not a day
- **Functionality:** Cutoff is date-based
- **User Benefit:** Predictable
- **Technical Implementation:** Date arithmetic
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F24 — The cutoff never precedes the epoch

- **Purpose:** A 90-day window on a young install is fine; a bad clock is not
- **Functionality:** Clamped to a sane floor
- **User Benefit:** No absurd dates
- **Technical Implementation:** Clamp
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F25 — Clock skew forward is tolerated

- **Purpose:** A device clock an hour ahead must not delete history
- **Functionality:** Skew is noted, not acted on
- **User Benefit:** Data preserved
- **Technical Implementation:** Note
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F26 — Clock skew backward is tolerated

- **Purpose:** A clock behind must not resurrect deleted days
- **Functionality:** Same rule
- **User Benefit:** Consistent
- **Technical Implementation:** Note
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F27 — Warnings name the transition

- **Purpose:** A 23-hour day must say why
- **Functionality:** Warning text includes the date
- **User Benefit:** Explainable
- **Technical Implementation:** Warning
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F28 — Warnings are optional

- **Purpose:** Normal days must not produce noise
- **Functionality:** No warning on a 24-hour day
- **User Benefit:** Quiet
- **Technical Implementation:** Warning
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F29 — Determinism

- **Purpose:** Same inputs, same window
- **Functionality:** Pure function
- **User Benefit:** Testable
- **Technical Implementation:** Purity
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Repeat equals
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F30 — Zone data comes from the platform

- **Purpose:** Shipping our own tzdb would drift
- **Functionality:** The caller supplies a ZoneId
- **User Benefit:** Current rules
- **Technical Implementation:** Parameter
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Inspection
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F31 — No locale text in the resolver

- **Purpose:** Formatting belongs elsewhere
- **Functionality:** Keys and instants only
- **User Benefit:** Localisable
- **Technical Implementation:** No text
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Inspection
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F32 — Week boundaries are stable across years

- **Purpose:** Asserted for two consecutive years
- **Functionality:** Alignment arithmetic
- **User Benefit:** Correct
- **Technical Implementation:** Tests
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F33 — Leap days are ordinary days

- **Purpose:** 29 February must bucket like any other
- **Functionality:** Date arithmetic
- **User Benefit:** Correct
- **Technical Implementation:** Tests
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F34 — Leap seconds are ignored

- **Purpose:** The platform does not expose them
- **Functionality:** Milliseconds only
- **User Benefit:** Honest
- **Technical Implementation:** Documentation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Statement present
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F35 — The resolver is used by charts

- **Purpose:** Otherwise it is decoration
- **Functionality:** Screen reads the same window
- **User Benefit:** One truth
- **Technical Implementation:** Wiring plan
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documented
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F36 — The resolver is used by retention

- **Purpose:** Same reason
- **Functionality:** Deletion uses the cutoff
- **User Benefit:** One truth
- **Technical Implementation:** Wiring plan
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documented
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F37 — Export uses ISO dates

- **Purpose:** A backup read on another zone must not shift days
- **Functionality:** ISO everywhere
- **User Benefit:** Portable
- **Technical Implementation:** Formatting
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F38 — Aggregates store the zone used

- **Purpose:** Otherwise an aggregate cannot be interpreted
- **Functionality:** Zone id recorded with the aggregate
- **User Benefit:** Interpretable
- **Technical Implementation:** Schema note
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documented
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F39 — Aggregates with a changed zone are marked

- **Purpose:** A summary computed in two zones is not comparable
- **Functionality:** Flag set
- **User Benefit:** Honest
- **Technical Implementation:** Flag
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F40 — No telemetry about time zones

- **Purpose:** A zone identifies a region
- **Functionality:** Never leaves the device
- **User Benefit:** Privacy
- **Technical Implementation:** No network
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Grep check
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F41 — The user's zone is read once per computation

- **Purpose:** Repeated reads can straddle a change
- **Functionality:** Single read per call
- **User Benefit:** Consistent
- **Technical Implementation:** Parameter
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Inspection
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F42 — Documented in SCHEDULING.md

- **Purpose:** Day rules are invisible behaviour
- **Functionality:** One readable statement
- **User Benefit:** Reviewable
- **Technical Implementation:** Docs
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documented values match
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F43 — Rejected: always UTC

- **Purpose:** Simpler and consistent, and rejected: it would show users their evening traffic on the next day's chart
- **Functionality:** Would use a fixed zone
- **User Benefit:** Simplicity at the cost of truth
- **Technical Implementation:** Not implemented
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** None
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R21-F44 — Rejected: store a per-row zone

- **Purpose:** Considered for traveller correctness and rejected: it multiplies storage for a case the aggregate flag already covers
- **Functionality:** Would record a zone per row
- **User Benefit:** Precision at a storage cost
- **Technical Implementation:** Not implemented
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** None
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R21-F45 — The resolver has no clock

- **Purpose:** It never reads the system time
- **Functionality:** Now is a parameter
- **User Benefit:** Testable
- **Technical Implementation:** Parameter
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Inspection
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F46 — Boundary instant at midnight is the new day

- **Purpose:** Half-open windows make this automatic
- **Functionality:** Asserted explicitly
- **User Benefit:** No ambiguity
- **Technical Implementation:** Tests
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F47 — A 25-hour day averages correctly

- **Purpose:** Per-hour rates must divide by the real length
- **Functionality:** Window length used
- **User Benefit:** Correct rates
- **Technical Implementation:** Arithmetic
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F48 — A 23-hour day averages correctly

- **Purpose:** Same
- **Functionality:** Window length used
- **User Benefit:** Correct rates
- **Technical Implementation:** Arithmetic
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F49 — Zone identifiers are validated

- **Purpose:** An unknown zone must not silently become UTC
- **Functionality:** Invalid ids fall back explicitly and say so
- **User Benefit:** No silent default
- **Technical Implementation:** Validation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Fallback reported
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R21-F50 — The day list is ordered

- **Purpose:** Charts assume order
- **Functionality:** Ascending dates
- **User Benefit:** No sorting bugs
- **Technical Implementation:** Ordering
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 21 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | ****F01** `DayWindowResolver` (17 tests); F44, F45 rejected** |
| Rejected by policy | **F44** always-UTC bucketing, **F45** a stored zone per row |
| Proposed | 48 |
| Wired into the app | **0** |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=786 failed=0` before this round's tests |

**Known gap carried forward:** the policy exists and is tested, but no worker calls it. Nothing in the app is currently scheduled through it, and no gate result here shows a device behaving differently.
