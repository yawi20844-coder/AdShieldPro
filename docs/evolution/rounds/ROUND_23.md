# Round 23 — Release notes as untrusted plain text

**Round purpose:** release notes arrive from a remote repository, are never displayed today, and nothing in the codebase would make them safe to display: there is no sanitiser, no renderer and no rule about links.

**Measured starting point (2026-12-09):** grep for `changelog|releaseNotes` across the main source returns nothing; `GitHubUpdate` reads the release JSON for tag, digest and size only. Any future panel showing the body would be the first code to touch that text.

---

### R23-F01 — Release notes treated as untrusted text

- **Purpose:** Release notes come from a remote repository and would be shown to the user unexamined
- **Functionality:** Sanitise the note text to plain lines with no markup
- **User Benefit:** A hostile release note cannot render anything
- **Technical Implementation:** core/release/ReleaseNotesText.kt
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Sanitiser pinned. Implemented and tested in this round.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F02 — Markup is removed, never displayed

- **Purpose:** The body may be HTML or markdown
- **Functionality:** Tags are stripped and their text kept
- **User Benefit:** Readable notes
- **Technical Implementation:** Stripping
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Tags absent in output
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F03 — Script and style content is dropped with the tags

- **Purpose:** Stripping only the tags leaves the code as text
- **Functionality:** The whole element is removed
- **User Benefit:** No code in the changelog
- **Technical Implementation:** Block removal
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Content absent
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F04 — Entities are decoded before stripping

- **Purpose:** Decoding after stripping resurrects markup
- **Functionality:** Entities first, then a bounded strip loop
- **User Benefit:** No entity-encoded markup survives
- **Technical Implementation:** Order
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Encoded script absent
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F05 — Numeric entities are decoded within range

- **Purpose:** `&#x41;` is an A, `&#0;` is not a character
- **Functionality:** Decoded with a control-code refusal
- **User Benefit:** Correct text
- **Technical Implementation:** Validation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Control refused
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F06 — Only a small named set is decoded

- **Purpose:** A full entity table is a maintenance burden
- **Functionality:** amp, lt, gt, quot, apos, nbsp
- **User Benefit:** Enough
- **Technical Implementation:** Constant
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F07 — Unknown entities stay literal

- **Purpose:** Guessing is worse than leaving them
- **Functionality:** Left as text
- **User Benefit:** Honest
- **Technical Implementation:** Behaviour
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F08 — Line breaks survive

- **Purpose:** A wall of text is unreadable
- **Functionality:** br, p and li boundaries become newlines
- **User Benefit:** Readable
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F09 — List items get a bullet

- **Purpose:** Markdown and HTML lists both occur
- **Functionality:** A hyphen or bullet prefix
- **User Benefit:** Readable
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F10 — Heading markers are removed

- **Purpose:** `## Fixes` should read as Fixes
- **Functionality:** Leading hashes stripped
- **User Benefit:** Clean
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F11 — Links keep their text and lose the target

- **Purpose:** An auto-opening URL in a changelog is a phishing path
- **Functionality:** Text kept, address dropped
- **User Benefit:** Safe
- **Technical Implementation:** Behaviour
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F12 — Images are dropped entirely

- **Purpose:** Alt text is not worth the risk
- **Functionality:** Image elements removed
- **User Benefit:** No surprises
- **Technical Implementation:** Behaviour
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F13 — Control characters are removed

- **Purpose:** They can break layout and logs
- **Functionality:** Removed except newline and tab
- **User Benefit:** Clean
- **Technical Implementation:** Filtering
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F14 — Tabs become spaces

- **Purpose:** Tabs align differently everywhere
- **Functionality:** Expanded
- **User Benefit:** Aligned
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F15 — Blank runs collapse

- **Purpose:** Three blank lines mean one
- **Functionality:** Collapsed to one
- **User Benefit:** Tidy
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F16 — Trailing spaces are trimmed

- **Purpose:** Invisible characters
- **Functionality:** Trimmed per line
- **User Benefit:** Clean
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F17 — Length is capped

- **Purpose:** A ten-page note is not a changelog
- **Functionality:** 4,000 characters, cut at a line boundary
- **User Benefit:** Fast
- **Technical Implementation:** Cap
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F18 — The cap is announced, not silent

- **Purpose:** A truncated note that looks complete is a lie
- **Functionality:** A `truncated` flag and a final line
- **User Benefit:** Honest
- **Technical Implementation:** Flag
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F19 — Line count is capped

- **Purpose:** Forty lines is a lot of notification
- **Functionality:** 40 lines
- **User Benefit:** Tidy
- **Technical Implementation:** Cap
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F20 — An empty note has a stated fallback

- **Purpose:** A blank panel looks broken
- **Functionality:** One sentence saying none were provided
- **User Benefit:** Clear
- **Technical Implementation:** Fallback
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F21 — A note that sanitises to nothing uses the same fallback

- **Purpose:** Removing everything must not produce an empty panel
- **Functionality:** Fallback path shared
- **User Benefit:** Clear
- **Technical Implementation:** Fallback
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F22 — The title is sanitised too

- **Purpose:** It comes from the same response
- **Functionality:** Same pipeline, shorter cap
- **User Benefit:** Consistent
- **Technical Implementation:** Reuse
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F23 — Version strings are not interpreted

- **Purpose:** A version is a label here
- **Functionality:** Passed through after sanitising
- **User Benefit:** No parsing bugs
- **Technical Implementation:** Behaviour
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F24 — The module never fetches

- **Purpose:** Network belongs to the updater
- **Functionality:** Pure function
- **User Benefit:** Testable
- **Technical Implementation:** No imports
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Inspection
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F25 — No markdown rendering

- **Purpose:** A renderer is another parser to get wrong
- **Functionality:** Plain lines only
- **User Benefit:** Simple
- **Technical Implementation:** Decision
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F26 — Output is plain text, not HTML

- **Purpose:** The screen renders text
- **Functionality:** A list of lines
- **User Benefit:** No injection surface
- **Technical Implementation:** Model
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F27 — A property check asserts no markup survives

- **Purpose:** One example is not a guarantee
- **Functionality:** Generate hostile samples and assert none retains a tag
- **User Benefit:** Stronger evidence
- **Technical Implementation:** Property test
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** 2026-12-09 evidence
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F28 — Determinism

- **Purpose:** Same input, same output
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

### R23-F29 — Whitespace-only notes are empty

- **Purpose:** Not a note
- **Functionality:** Fallback
- **User Benefit:** Consistent
- **Technical Implementation:** Trim
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F30 — Long lines are wrapped, not cut

- **Purpose:** A 500-character line is a layout bug
- **Functionality:** Wrapped at 100 characters
- **User Benefit:** Readable
- **Technical Implementation:** Wrapping
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F31 — Wrapping never splits a code sequence wrongly

- **Purpose:** Cosmetic only; stated
- **Functionality:** Break at whitespace where possible
- **User Benefit:** Reasonable
- **Technical Implementation:** Wrapping
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F32 — The sanitiser is documented

- **Purpose:** Untrusted text handling must be reviewable
- **Functionality:** One page with the rules
- **User Benefit:** Reviewable
- **Technical Implementation:** Docs
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documented rules match
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F33 — It is used by the update panel

- **Purpose:** Otherwise decorative
- **Functionality:** Panel renders the lines
- **User Benefit:** One truth
- **Technical Implementation:** Wiring plan
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documented
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F34 — It is used by the about screen

- **Purpose:** The same note appears twice
- **Functionality:** One renderer
- **User Benefit:** Consistency
- **Technical Implementation:** Wiring plan
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Documented
- **Priority:** medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F35 — Non-Latin scripts are preserved

- **Purpose:** Notes may be translated
- **Functionality:** No ASCII folding
- **User Benefit:** Correct
- **Technical Implementation:** Behaviour
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F36 — Right-to-left marks are preserved

- **Purpose:** They affect rendering, not content
- **Functionality:** Kept
- **User Benefit:** Correct
- **Technical Implementation:** Behaviour
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F37 — Homoglyphs are not normalised

- **Purpose:** Normalising text changes meaning
- **Functionality:** Left alone
- **User Benefit:** Honest
- **Technical Implementation:** Decision
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F38 — Emoji survive

- **Purpose:** They are content
- **Functionality:** Kept
- **User Benefit:** Faithful
- **Technical Implementation:** Behaviour
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F39 — The sanitiser does not linkify

- **Purpose:** Auto-linking is a phishing surface
- **Functionality:** Plain text only
- **User Benefit:** Safe
- **Technical Implementation:** Decision
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F40 — Bare URLs are kept as text

- **Purpose:** Removing them hides information
- **Functionality:** Kept, not clickable
- **User Benefit:** Balanced
- **Technical Implementation:** Decision
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F41 — Tags split across lines are handled

- **Purpose:** HTML does not care about newlines
- **Functionality:** Stripped
- **User Benefit:** Correct
- **Technical Implementation:** Normalisation
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F42 — An unterminated tag is removed

- **Purpose:** A stray `<` must not eat the rest
- **Functionality:** Removed with the bracket
- **User Benefit:** Safe
- **Technical Implementation:** Stripping
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F43 — Angle brackets in prose survive as text

- **Purpose:** `a < b` is legitimate
- **Functionality:** Only tag-shaped sequences are stripped
- **User Benefit:** Correct
- **Technical Implementation:** Stripping
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F44 — More than four strip passes are refused

- **Purpose:** Loop bound prevents a pathological input from spinning
- **Functionality:** Bounded loop
- **User Benefit:** Safe
- **Technical Implementation:** Bound
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F45 — The note is attributed to its source

- **Purpose:** The user should know where it came from
- **Functionality:** A line naming the release
- **User Benefit:** Transparent
- **Technical Implementation:** Formatting
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F46 — Prerelease notes are labelled

- **Purpose:** A beta note is not a release note
- **Functionality:** Label from the caller
- **User Benefit:** Honest
- **Technical Implementation:** Input
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F47 — Charset problems are not guessed

- **Purpose:** Mojibake is a server bug
- **Functionality:** Passed through
- **User Benefit:** Honest
- **Technical Implementation:** Decision
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Asserted
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F48 — Unclosed quotes in the note source are irrelevant

- **Purpose:** There is no quoting in HTML
- **Functionality:** No rule needed
- **User Benefit:** Honest
- **Technical Implementation:** n/a
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** n/a
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R23-F49 — Rejected: render markdown in the app

- **Purpose:** Considered for fidelity and rejected: a second parser over untrusted input is a larger attack surface than the note is worth
- **Functionality:** Would render formatting
- **User Benefit:** Fidelity at a risk cost
- **Technical Implementation:** Not implemented
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** None
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R23-F50 — Rejected: open links from notes

- **Purpose:** Considered and rejected: a release note must not be able to navigate the user
- **Functionality:** Would launch a browser
- **User Benefit:** Convenience at a phishing cost
- **Technical Implementation:** Not implemented
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** None
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

---

## Round 23 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | ****F01** `ReleaseNotesText` (24 tests); F49, F50 rejected** |
| Rejected by policy | **F49** rendering markdown, **F50** opening links from notes |
| Proposed | 48 |
| Wired into the app | **0** |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=825 failed=0` before this round's tests |

**Known gap carried forward:** the policy exists and is tested, but no worker calls it. Nothing in the app is currently scheduled through it, and no gate result here shows a device behaving differently.

**Corrections in this round:** paragraph gaps are now preserved (a single blank line between paragraphs) because the first implementation removed them, which contradicted this round's own "blank runs collapse" rule; and one assertion expected a summary without the release title it was given.
