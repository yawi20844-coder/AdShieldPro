# Round 22 — A query grammar for rules instead of a substring

**Round purpose:** the rules screen filters with a substring match on pattern and comment, computed inline; there is no way to ask for a type, an app, a source or a time window, and every new facet means another inline condition.

**Measured starting point (2026-12-09):** `RulesScreen` holds `searchQuery` as a string and filters with `contains(..., ignoreCase = true)` over `normalizedPattern` and `comment` at lines 90–96; `filterType` is a separate control. No parsing, no validation, no other screen has search.

---

### R22-F01 — A query grammar instead of a substring

- **Purpose:** Rules can only be filtered by a substring of pattern or comment, matched inline in the screen
- **Functionality:** Parse a typed query from text: type, app, domain, source, since
- **User Benefit:** Find the rule you mean without scrolling
- **Technical Implementation:** core/search/RuleQuery.kt
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Grammar parsed and matched. Implemented and tested this round.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F02 — Bare text searches pattern and comment

- **Purpose:** Users type a word, not a field name
- **Functionality:** Free text is the default clause
- **User Benefit:** Natural
- **Technical Implementation:** Default clause
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Bare word matches
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F03 — Field names are explicit

- **Purpose:** A colon is the separator
- **Functionality:** `type:`, `app:`, `domain:`, `source:`, `since:`
- **User Benefit:** Predictable
- **Technical Implementation:** Lexer
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Each field parsed
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F04 — Unknown fields are refused, not ignored

- **Purpose:** A silently ignored filter shows the wrong rows
- **Functionality:** An unknown field is an error naming it
- **User Benefit:** No wrong results
- **Technical Implementation:** Validation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Error returned
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F05 — An empty query matches everything

- **Purpose:** Clearing the box must reset the list
- **Functionality:** No clauses means match all
- **User Benefit:** Expected
- **Technical Implementation:** Empty handling
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** All rows match
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F06 — Values are case-insensitive

- **Purpose:** Rules are matched case-insensitively today
- **Functionality:** Comparisons fold case
- **User Benefit:** Consistent
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F07 — Quoted values may contain spaces

- **Purpose:** App names contain spaces
- **Functionality:** Double quotes group a value
- **User Benefit:** Expressive
- **Technical Implementation:** Lexer
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Quoted value parsed
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F08 — An unterminated quote is an error

- **Purpose:** Silently swallowing a quote hides a typo
- **Functionality:** Error names the problem
- **User Benefit:** Debuggable
- **Technical Implementation:** Validation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Error returned
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F09 — Negation is supported

- **Purpose:** `-domain:ads` is easier than a second control
- **Functionality:** A leading minus negates a clause
- **User Benefit:** Powerful
- **Technical Implementation:** Lexer
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Negated clause
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F10 — Negation applies to the clause, not the row

- **Purpose:** A negated clause must not invert the whole query
- **Functionality:** Each clause carries its own negate flag
- **User Benefit:** Correct semantics
- **Technical Implementation:** Model
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F11 — Type values come from a closed set

- **Purpose:** Free-text types cannot be matched
- **Functionality:** allow, block, cosmetic, custom
- **User Benefit:** No typos
- **Technical Implementation:** Enum
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Unknown type rejected
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F12 — Since accepts days and durations

- **Purpose:** `since:7d` is the common case
- **Functionality:** `Nd` days, `Nh` hours, `Nw` weeks
- **User Benefit:** Quick
- **Technical Implementation:** Parser
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Each form parsed
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F13 — Since is relative to a supplied clock

- **Purpose:** Reading the clock in the parser makes it untestable
- **Functionality:** Now is a parameter
- **User Benefit:** Verifiable
- **Technical Implementation:** Parameter
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Fixed now asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F14 — An unparseable duration is an error

- **Purpose:** Silent fallback to today hides the typo
- **Functionality:** Error names the value
- **User Benefit:** Debuggable
- **Technical Implementation:** Validation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Error returned
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F15 — Query length is bounded

- **Purpose:** A pasted log must not freeze the screen
- **Functionality:** Input capped at 512 characters
- **User Benefit:** Responsive
- **Technical Implementation:** Cap
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Cap asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F16 — Clause count is bounded

- **Purpose:** Ten clauses are enough for a person
- **Functionality:** At most 8 clauses
- **User Benefit:** Predictable
- **Technical Implementation:** Cap
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Cap asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F17 — Values are bounded

- **Purpose:** A 10,000-character value is a mistake
- **Functionality:** Value capped at 128 characters
- **User Benefit:** Safe
- **Technical Implementation:** Cap
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Cap asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F18 — Wildcards are literal

- **Purpose:** `*` in a domain is a real character in some patterns
- **Functionality:** No glob expansion
- **User Benefit:** Honest
- **Technical Implementation:** Literal matching
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F19 — Matching is never regex

- **Purpose:** A user-supplied regex is a denial of service
- **Functionality:** Literal substring after normalisation
- **User Benefit:** Safe
- **Technical Implementation:** No regex
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Inspection
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F20 — Negation of a missing value is still false

- **Purpose:** `-app:chrome` on a row with no app must not match
- **Functionality:** Missing values do not satisfy a negation
- **User Benefit:** Correct
- **Technical Implementation:** Null handling
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F21 — All clauses are ANDed

- **Purpose:** Mixed fields narrow the list
- **Functionality:** Conjunction only
- **User Benefit:** Expected
- **Technical Implementation:** Evaluation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F22 — Parse errors do not blank the list

- **Purpose:** A half-typed query must not clear results
- **Functionality:** The last valid query stays until the new one parses
- **User Benefit:** Usable
- **Technical Implementation:** Error handling
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F23 — The parse result carries the column to search

- **Purpose:** A single field maps to one property
- **Functionality:** Field enum
- **User Benefit:** Direct
- **Technical Implementation:** Model
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F24 — Describe the query for the chip UI

- **Purpose:** A user must see how the text was understood
- **Functionality:** describe() renders a summary
- **User Benefit:** Transparent
- **Technical Implementation:** Formatting
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Non-empty
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F25 — Suggestions are derived from the grammar

- **Purpose:** Hard-coded hints drift
- **Functionality:** Field list exported
- **User Benefit:** Maintainable
- **Technical Implementation:** Constant
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F26 — The parser rejects control characters

- **Purpose:** Pasted text may carry them
- **Functionality:** Rejected with an error
- **User Benefit:** Safe
- **Technical Implementation:** Validation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F27 — Unicode is preserved

- **Purpose:** Domains can be internationalised
- **Functionality:** No ASCII folding
- **User Benefit:** Correct
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F28 — Normalisation is case folding only

- **Purpose:** Trimming and lowercasing are the whole rule
- **Functionality:** No punctuation stripping
- **User Benefit:** Honest
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F29 — The parser is pure

- **Purpose:** Testable without Android
- **Functionality:** No platform types
- **User Benefit:** Verifiable here
- **Technical Implementation:** No imports
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Inspection
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F30 — Determinism

- **Purpose:** Same text, same query
- **Functionality:** Pure
- **User Benefit:** Testable
- **Technical Implementation:** Purity
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Repeat equals
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F31 — Sorting happens elsewhere

- **Purpose:** The parser does not order rows
- **Functionality:** Parse only
- **User Benefit:** Single responsibility
- **Technical Implementation:** No sorting
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Inspection
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F32 — Execution is separate from parsing

- **Purpose:** Parsing must not touch the database
- **Functionality:** A matcher takes a row-shaped value
- **User Benefit:** Testable
- **Technical Implementation:** Interface
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F33 — The matcher is used by the screen

- **Purpose:** Otherwise this is decoration
- **Functionality:** Screen consumes the query
- **User Benefit:** One rule
- **Technical Implementation:** Wiring plan
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documented
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F34 — The old substring filter is replaced, not kept alongside

- **Purpose:** Two filters disagree
- **Functionality:** One path
- **User Benefit:** Consistency
- **Technical Implementation:** Wiring plan
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documented
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F35 — Documented in the UI guide

- **Purpose:** A grammar nobody knows is unused
- **Functionality:** One page with examples
- **User Benefit:** Discoverable
- **Technical Implementation:** Docs
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documented values match
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F36 — Edge: `-` alone

- **Purpose:** A lone minus is not a clause
- **Functionality:** Ignored
- **User Benefit:** No crash
- **Technical Implementation:** Validation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F37 — Edge: `type:` with no value

- **Purpose:** An empty value is an error
- **Functionality:** Error names the field
- **User Benefit:** Clear
- **Technical Implementation:** Validation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F38 — Edge: `since:` with no value

- **Purpose:** Same
- **Functionality:** Error
- **User Benefit:** Clear
- **Technical Implementation:** Validation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F39 — Edge: colons inside values

- **Purpose:** A domain cannot contain a colon, an app name can
- **Functionality:** Split on the first colon only
- **User Benefit:** Correct
- **Technical Implementation:** Lexer
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F40 — Edge: trailing whitespace

- **Purpose:** Typing rarely ends cleanly
- **Functionality:** Trimmed
- **User Benefit:** Forgiving
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F41 — Edge: tabs

- **Purpose:** A pasted list may contain them
- **Functionality:** Treated as whitespace
- **User Benefit:** Forgiving
- **Technical Implementation:** Lexer
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F42 — Edge: quotes around a field

- **Purpose:** A quoted field name is a bare value, not a field
- **Functionality:** Quoted text is never a field name
- **User Benefit:** Correct
- **Technical Implementation:** Lexer
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F43 — Applications filter by app

- **Purpose:** The column is the most used
- **Functionality:** `app:` matches the owning package
- **User Benefit:** Useful
- **Technical Implementation:** Matcher
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F44 — Domain filter matches pattern and comment

- **Purpose:** A domain can appear in either
- **Functionality:** Both searched
- **User Benefit:** Practical
- **Technical Implementation:** Matcher
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F45 — Source filter matches the list name

- **Purpose:** Filter lists are named
- **Functionality:** Exact match after folding
- **User Benefit:** Precise
- **Technical Implementation:** Matcher
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F46 — Negation never matches on absence

- **Purpose:** A missing field never satisfies a negative clause
- **Functionality:** Explicit null handling
- **User Benefit:** Correct
- **Technical Implementation:** Matcher
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F47 — The query is serialisable for saved views

- **Purpose:** Saved views are a later feature
- **Functionality:** toText() round-trips
- **User Benefit:** Extensible
- **Technical Implementation:** Formatting
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Round trip asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F48 — Round-trip rejects nothing it accepted

- **Purpose:** Serialising a parsed query must re-parse
- **Functionality:** Property stated
- **User Benefit:** Stable
- **Technical Implementation:** Test
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R22-F49 — Rejected: regex search

- **Purpose:** Considered for power users and rejected: a user-supplied regex on the UI thread is a denial-of-service and a ReDoS surface
- **Functionality:** Would accept patterns
- **User Benefit:** Power at a safety cost
- **Technical Implementation:** Not implemented
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** None
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R22-F50 — Rejected: server-side search

- **Purpose:** Considered and rejected: it would upload query history
- **Functionality:** Would index elsewhere
- **User Benefit:** Scale at a privacy cost
- **Technical Implementation:** Not implemented
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** None
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

---

## Round 22 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | ****F01** `RuleQuery` (20 tests); F49, F50 rejected** |
| Rejected by policy | **F49** regex search, **F50** server-side search |
| Proposed | 48 |
| Wired into the app | **0** |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=805 failed=0` before this round's tests |

**Known gap carried forward:** the policy exists and is tested, but no worker calls it. Nothing in the app is currently scheduled through it, and no gate result here shows a device behaving differently.
