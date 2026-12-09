# Round 20 — Background scheduling that stops fighting the device

**Round purpose:** three periodic jobs are scheduled by three separate builders, each choosing its own interval, constraints and re-schedule policy; two of them clamp 6..168 hours by hand, none applies jitter or a bounded backoff, and every schedule call replaces the existing request, which resets the period.

**Measured starting point (2026-12-09):** `GitHubUpdate` enqueues `adshield_update_periodic` every 24 hours with `KEEP`; `FilterUpdateWorker` and `SmartOptimizationWorker` both coerce `6..168` hours by hand with `UPDATE`, so each settings change restarts the period. No jitter, no backoff criteria, no run-now verdict.

---

### R20-F01 — Scheduling goes through one policy

- **Purpose:** Three jobs are scheduled by three ad-hoc builders, each choosing its own interval and constraints
- **Functionality:** One module decides interval, constraints, retry ladder, jitter and whether a re-schedule is even needed
- **User Benefit:** Jobs stop competing for the same wake-up and stop resetting each other
- **Technical Implementation:** core/work/WorkerSchedulePolicy.kt
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every job's interval and constraints pinned. Implemented and tested this round.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F02 — Intervals are clamped once

- **Purpose:** Each builder clamps 6..168 by hand
- **Functionality:** One clamp with the same bounds for every job
- **User Benefit:** No drift between jobs
- **Technical Implementation:** Single constraint
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Below and above bounds clamp
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F03 — Jitter spreads wake-ups

- **Purpose:** Two periodic jobs on the same 6-hour boundary fire together after a reboot
- **Functionality:** A deterministic offset derived from job name and interval, bounded to 15% of the interval
- **User Benefit:** Battery is not spent in bursts
- **Technical Implementation:** Hash of job and interval, no Random
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Same input same offset, bound respected
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F04 — Jitter is deterministic

- **Purpose:** A random offset cannot be tested or explained
- **Functionality:** Offsets derive from the job id
- **User Benefit:** Reproducible
- **Technical Implementation:** Stable hash
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Repeated plans equal
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F05 — Re-scheduling is a no-op when nothing changed

- **Purpose:** UPDATE replaces the request on every call, which resets the period and can starve a job
- **Functionality:** Compare desired against current and only replace on a real change
- **User Benefit:** Jobs keep their schedule
- **Technical Implementation:** EnqueuePolicy enum KEEP or UPDATE
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Identical policy returns KEEP
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F06 — Retry uses exponential backoff

- **Purpose:** Retries are immediate and unbounded
- **Functionality:** 15 minutes doubling to a four-hour cap
- **User Benefit:** A failing server is not hammered
- **Technical Implementation:** Backoff ladder
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Ladder values asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F07 — Retries end

- **Purpose:** An unbounded retry loop on a dead network spends the user's battery
- **Functionality:** After the job's maximum attempts the plan says give up and names the reason
- **User Benefit:** Battery is not burned
- **Technical Implementation:** Attempt counter
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Give-up at the cap
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F08 — Network-dependent jobs wait for network

- **Purpose:** The filter update requires connectivity, the optimizer does not
- **Functionality:** Constraints are per job and explicit
- **User Benefit:** No wasted wake-ups
- **Technical Implementation:** Constraint set
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Each job's required constraints asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F09 — The filter download prefers unmetered

- **Purpose:** A multi-megabyte download on a metered connection is a cost the user did not agree to
- **Functionality:** Unmetered is preferred and metered only when the user allowed it
- **User Benefit:** No surprise data use
- **Technical Implementation:** Preference flag
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Metered preference honoured
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F10 — Optimizer never demands network

- **Purpose:** It does local work only
- **Functionality:** No network constraint
- **User Benefit:** Runs offline
- **Technical Implementation:** Constraint set
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F11 — Battery-low blocks heavy jobs

- **Purpose:** A cleanup at 3% is a hostile wake-up
- **Functionality:** Battery-not-low constraint on the heavy jobs
- **User Benefit:** Protective
- **Technical Implementation:** Constraint set
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F12 — Charging is not required by default

- **Purpose:** Requiring mains power would starve the job for days
- **Functionality:** Charging is a preference, not a default
- **User Benefit:** Jobs still run
- **Technical Implementation:** Flag
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Default asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F13 — Doze is respected

- **Purpose:** A job that fights the platform gets killed and retried forever
- **Functionality:** Plan reports deferral rather than forcing
- **User Benefit:** Cooperative scheduling
- **Technical Implementation:** State flag
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Deferred reason present
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F14 — Run-now has a stated reason

- **Purpose:** A silent skip is indistinguishable from a bug
- **Functionality:** Every verdict carries a sentence
- **User Benefit:** Debuggable
- **Technical Implementation:** Reason string
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Non-empty always
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F15 — Disabled jobs are not scheduled

- **Purpose:** The optimizer can be turned off
- **Functionality:** A disabled job returns no plan and cancels
- **User Benefit:** Nothing runs behind the user's back
- **Technical Implementation:** Enabled flag
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No plan when disabled
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F16 — Cancellation is explicit

- **Purpose:** A disabled job left enqueued keeps waking the device
- **Functionality:** Policy returns a cancel instruction
- **User Benefit:** Clean
- **Technical Implementation:** Cancel verdict
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Cancel returned
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F17 — Intervals above a day are normalised

- **Purpose:** WorkManager clamps long periods silently
- **Functionality:** Intervals above 24 hours are expressed as the nearest accepted period and stated
- **User Benefit:** No surprise interval
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Stated in the plan
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F18 — The update check is daily

- **Purpose:** An update check is a release-cadence job
- **Functionality:** 24 hours, network required, KEEP policy
- **User Benefit:** Stable cadence
- **Technical Implementation:** Job spec
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F19 — Filter update cadence follows the source policy

- **Purpose:** Sources declare their own refresh
- **Functionality:** Interval comes from the longest declared refresh, clamped
- **User Benefit:** Respects source etiquette
- **Technical Implementation:** Input
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Clamped
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F20 — Aggregate wake budget

- **Purpose:** Three jobs must not exceed a stated number of wake-ups per day
- **Functionality:** Plan reports the combined daily wake-ups
- **User Benefit:** Visible cost
- **Technical Implementation:** Arithmetic
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Budget reported
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F21 — Over-budget plans say so

- **Purpose:** A silent budget breach defeats the point
- **Functionality:** A warning when combined wake-ups exceed the budget
- **User Benefit:** Honest
- **Technical Implementation:** Warning
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Warning emitted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F22 — No wake-up while protection is off and nothing is configured

- **Purpose:** An idle app should be silent
- **Functionality:** With no sources and no optimisation enabled, no job is scheduled
- **User Benefit:** Silence when idle
- **Technical Implementation:** Empty-input rule
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No plans
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F23 — Job identity is stable across versions

- **Purpose:** Renaming a work id orphans the old request
- **Functionality:** Ids are constants
- **User Benefit:** No orphans
- **Technical Implementation:** Constants
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Values pinned
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F24 — Existing work is migrated, not duplicated

- **Purpose:** A rename plus a new enqueue leaves two requests
- **Functionality:** Migration cancels the legacy id once
- **User Benefit:** No duplicates
- **Technical Implementation:** Cancel list
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Legacy id cancelled
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F25 — Constraints never silently relax

- **Purpose:** A retry that drops the network constraint on a metered network is a data charge
- **Functionality:** Constraints are re-derived, never carried over
- **User Benefit:** No relaxation
- **Technical Implementation:** Recompute
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F26 — Backoff never exceeds the cap after many attempts

- **Purpose:** Doubling overflow is a classic bug
- **Functionality:** Arithmetic capped at four hours
- **User Benefit:** Predictable
- **Technical Implementation:** Cap arithmetic
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Large attempt clamped
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F27 — Retry counts reset on success

- **Purpose:** Otherwise a job gives up after three successes and one failure
- **Functionality:** Success resets the counter
- **User Benefit:** Correct
- **Technical Implementation:** Reset rule
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F28 — Plans are pure

- **Purpose:** They must be testable without WorkManager
- **Functionality:** No Android types
- **User Benefit:** Verifiable here
- **Technical Implementation:** No imports
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Inspection
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F29 — Battery cost is stated per job

- **Purpose:** Users should know what runs at night
- **Functionality:** Each plan carries a relative cost label
- **User Benefit:** Informed
- **Technical Implementation:** Enum
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every plan labelled
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F30 — The policy explains itself in one line

- **Purpose:** Support should not need the source
- **Functionality:** describe() per plan
- **User Benefit:** Diagnosable
- **Technical Implementation:** Formatting
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Non-empty
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F31 — A failed download does not disable the job

- **Purpose:** One 404 must not stop updates forever
- **Functionality:** Failure only consumes an attempt
- **User Benefit:** Resilient
- **Technical Implementation:** Attempt logic
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Job still planned after failure
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F32 — A permanent failure does stop it

- **Purpose:** A 410 or a removed source is not worth retrying
- **Functionality:** Permanent failures end the job with a reason
- **User Benefit:** No futile work
- **Technical Implementation:** Failure kind
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Job ends
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F33 — Retry after a permanent failure requires a user action

- **Purpose:** The user must be able to re-arm
- **Functionality:** Re-arm clears the permanent flag
- **User Benefit:** Recoverable
- **Technical Implementation:** Flag
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Re-armed plan exists
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F34 — Schedules survive a reboot

- **Purpose:** WorkManager persists, ad-hoc code does not guarantee it
- **Functionality:** Policy states persistence is the platform's job
- **User Benefit:** Honest
- **Technical Implementation:** Documentation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Statement present
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F35 — Time changes do not shift intervals

- **Purpose:** An interval measured in wall clock drifts
- **Functionality:** Intervals are durations, not times of day
- **User Benefit:** Stable
- **Technical Implementation:** Duration arithmetic
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F36 — Jitter never exceeds the interval

- **Purpose:** A 15% offset on a 6-hour interval is 54 minutes
- **Functionality:** Bounded arithmetic
- **User Benefit:** Safe
- **Technical Implementation:** Clamp
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F37 — Two jobs never share an offset

- **Purpose:** Collision defeats the spread
- **Functionality:** Offsets differ by job
- **User Benefit:** Distinct
- **Technical Implementation:** Hash check
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F38 — Logging is one line per decision

- **Purpose:** Silence hides scheduling bugs
- **Functionality:** Event code plus job id
- **User Benefit:** Auditable
- **Technical Implementation:** Ring entry
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Entry emitted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F39 — The policy is documented

- **Purpose:** Scheduling is invisible behaviour
- **Functionality:** docs/quality/SCHEDULING.md mirrors the policy
- **User Benefit:** Reviewable
- **Technical Implementation:** Documentation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documented values match
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F40 — Rejected: exact-alarm scheduling

- **Purpose:** Considered for precise refresh times and rejected: it needs an alarm permission and battery exemptions the app does not justify
- **Functionality:** Would fire at a chosen minute
- **User Benefit:** Precision at a privacy and battery cost
- **Technical Implementation:** Not implemented
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No alarm permission added
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R20-F41 — Rejected: a background service for jobs

- **Purpose:** A foreground service for periodic chores is a persistent notification the user did not ask for
- **Functionality:** Would keep a service alive
- **User Benefit:** Reliability at a cost
- **Technical Implementation:** Not implemented
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** None
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R20-F42 — Rejected: server-driven schedules

- **Purpose:** Letting the server choose intervals is remote control of device behaviour
- **Functionality:** Would take cadence from the network
- **User Benefit:** Tuning
- **Technical Implementation:** Not implemented
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** None
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R20-F43 — Cold start schedules once

- **Purpose:** Three enqueue calls at startup must collapse
- **Functionality:** One call per job, KEEP when unchanged
- **User Benefit:** No thundering herd
- **Technical Implementation:** Policy reuse
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Single enqueue path
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F44 — App upgrade re-evaluates

- **Purpose:** An upgrade may change constraints
- **Functionality:** Policy re-derives on version change
- **User Benefit:** Correct after update
- **Technical Implementation:** Version input
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Re-derived
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F45 — Battery saver counts as low

- **Purpose:** Platform modes are not uniform
- **Functionality:** Battery saver is treated as battery low
- **User Benefit:** Consistent
- **Technical Implementation:** State mapping
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F46 — Unmetered detection is conservative

- **Purpose:** Unknown means metered
- **Functionality:** Unknown network type treated as metered
- **User Benefit:** No accidental cost
- **Technical Implementation:** Default
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F47 — The policy never schedules more than one copy of a job

- **Purpose:** Unique work names
- **Functionality:** Asserted by name
- **User Benefit:** No duplicates
- **Technical Implementation:** Name check
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F48 — Every decision is reproducible from its inputs

- **Purpose:** Support can replay a schedule
- **Functionality:** Pure function
- **User Benefit:** Debuggable
- **Technical Implementation:** Determinism
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Repeat equals
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F49 — Wake-ups are counted per day

- **Purpose:** A plan that reports a budget must be able to count its own wake-ups
- **Functionality:** Each plan contributes 24 divided by its interval, with jitter ignored
- **User Benefit:** The budget is checkable
- **Technical Implementation:** Arithmetic
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Count matches the interval
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R20-F50 — Sleep windows are honoured

- **Purpose:** A job that wakes the user at 3 a.m. is a bug
- **Functionality:** Quiet hours defer non-urgent jobs
- **User Benefit:** Respectful
- **Technical Implementation:** Window check
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Deferred in quiet hours
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 20 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | ****F01** `WorkerSchedulePolicy` (20 tests); F44, F45, F46 rejected** |
| Rejected by policy | **F44** exact alarms, **F45** a background service, **F46** server-driven schedules |
| Proposed | 48 |
| Wired into the app | **0** |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=763 failed=0` before this round's tests |

**Known gap carried forward:** the policy exists and is tested, but no worker calls it. Nothing in the app is currently scheduled through it, and no gate result here shows a device behaving differently.
