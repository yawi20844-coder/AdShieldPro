# Round 18 — Update trust: signer, version and cooldown gates

**Round purpose:** the updater verifies a digest taken from the same metadata that names the download.
That is one real check and a single point of failure; nothing looks at the signer, the version
direction, the size, or a failing update loop.

**Measured starting point (2026-12-09):** `UpdateSecurity` enforces https, a fixed host set and
constant-time digest comparison. `GitHubUpdate` derives `versionCode = major*10000 + minor*100 + patch`,
refuses a non-positive code, and throws when the digest is missing or wrong. There is no signer check,
no downgrade check, no size bound and no failure cooldown (grep for `signer|downgrade|cooldown` under
`update/` returns nothing), and update failures are silent (R14-F19 is only proposed).

---

### R18-F01 — A trust policy for offering an update
- **Purpose:** One metadata-supplied digest is a thin basis for asking a user to install code.
- **Functionality:** Ordered checks over a release descriptor, installed facts and policy; returns allow/deny with each check recorded.
- **User Benefit:** The prompt appears only when the app has positively confirmed it should.
- **Technical Implementation:** `core/update/UpdateTrustPolicy.kt`, pure and deterministic; reuses `UpdateSecurity.normalizeSha256`.
- **Dependencies:** `UpdateSecurity`.
- **Resource Impact:** Trivial arithmetic.
- **Privacy and Security:** Layered trust instead of one source.
- **Testing Requirements:** Each rejection, each pass, ordering, determinism. **Implemented and tested in this round.**
- **Priority:** High
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R18-F02 — Package identity
- **Purpose:** A release naming another package must never be offered.
- **Functionality:** Reject on package mismatch.
- **User Benefit:** No cross-app install.
- **Technical Implementation:** Exact comparison.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Match and mismatch.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F03 — Signer continuity
- **Purpose:** The platform refuses a different signer at install; the app can say so before a 30 MB download.
- **Functionality:** Known signer digests must match, else reject.
- **User Benefit:** No wasted download.
- **Technical Implementation:** Lower-cased hex comparison.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Defence in depth against tampered metadata.
- **Testing Requirements:** Match, mismatch, unknown.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs APK inspection on device)

### R18-F04 — Unknown signer is a warning
- **Purpose:** Before download the signer is genuinely unknown.
- **Functionality:** The check is `SKIPPED` with a reason and the decision carries a warning.
- **User Benefit:** Honest state.
- **Technical Implementation:** Tri-state check result.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Unknown never reports `PASS`.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F05 — Strict upgrade only
- **Purpose:** Equal and older builds are not updates.
- **Functionality:** Offer only when `versionCode` is strictly greater.
- **User Benefit:** No reinstall prompts.
- **Technical Implementation:** Integer comparison.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Blocks downgrade attacks.
- **Testing Requirements:** +1, equal, −1.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F06 — Explicit downgrade opt-in
- **Purpose:** A tester may deliberately install an older build.
- **Functionality:** A policy flag allows it and the decision records that.
- **User Benefit:** Testability without disabling the gate.
- **Technical Implementation:** Flag checked after the strict rule.
- **Dependencies:** R18-F05.
- **Resource Impact:** None.
- **Privacy and Security:** Override is visible.
- **Testing Requirements:** Off rejects, on allows with a note.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F07 — Minimum installable version
- **Purpose:** A release below a declared floor must not be offered.
- **Functionality:** Reject below the policy floor.
- **User Benefit:** No accidental old build.
- **Technical Implementation:** Constant in policy.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Below, equal, above.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F08 — Digest shape checked before download
- **Purpose:** A malformed digest currently fails only after the bytes arrive.
- **Functionality:** Require a normalised 64-hex digest.
- **User Benefit:** Faster, clearer failure.
- **Technical Implementation:** `normalizeSha256`.
- **Dependencies:** `UpdateSecurity`.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Missing, short, non-hex, upper-case.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F09 — Size bounds
- **Purpose:** A 4 GB or zero-byte APK signals a problem.
- **Functionality:** Reject outside a documented range before any request.
- **User Benefit:** No wasted bandwidth.
- **Technical Implementation:** Min/max constants.
- **Dependencies:** R18-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Zero, below, above, inside.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F10 — Failure cooldown
- **Purpose:** A failing update is retried on a schedule nobody watched.
- **Functionality:** After N consecutive failures, suppress offers for a window and record why.
- **User Benefit:** No battery spent on a broken release.
- **Technical Implementation:** Policy window plus counter in state.
- **Dependencies:** R18-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Under, at, and after the window.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F11 — Every check reported
- **Purpose:** A bare "denied" is not debuggable.
- **Functionality:** The decision lists every check with outcome and one sentence.
- **User Benefit:** Visible reason.
- **Technical Implementation:** Ordered list in the result.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** All checks present in every decision.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F12 — Fixed check order
- **Purpose:** Order decides which rejection the user sees.
- **Functionality:** Identity, integrity, version, size, cooldown.
- **User Benefit:** Predictable messaging.
- **Technical Implementation:** Enum order.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Order pinned.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F13 — No download outside the gate
- **Purpose:** A retry path that skips the gate defeats it.
- **Functionality:** The downloader consumes the decision; no alternate allow path.
- **User Benefit:** One gate.
- **Technical Implementation:** Single call site, reviewed.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Grep for direct download calls.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F14 — Signer never comes from metadata
- **Purpose:** A signer field in the release JSON is as trustworthy as the JSON.
- **Functionality:** The signer is read from the APK only.
- **User Benefit:** The check has independent value.
- **Technical Implementation:** No signer property on the descriptor.
- **Dependencies:** R18-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Structural.
- **Testing Requirements:** Descriptor type has no signer field.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F15 — Metadata over TLS to a fixed host
- **Purpose:** The metadata is the root of the digest.
- **Functionality:** Fixed API host over HTTPS, no off-host redirect.
- **User Benefit:** Trust root cannot be silently downgraded.
- **Technical Implementation:** Existing host rule extended to metadata.
- **Dependencies:** `UpdateSecurity`.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Plaintext and off-host rejected.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F16 — One prompt per release
- **Purpose:** Two prompts for one release is noise.
- **Functionality:** A staged release suppresses a second offer until resolved.
- **User Benefit:** One prompt.
- **Technical Implementation:** Release id in state.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Same release suppressed, newer allowed.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F17 — Staged files expire
- **Purpose:** Half-downloaded APKs are storage nobody asked for.
- **Functionality:** Expired staged files are deleted on entry.
- **User Benefit:** No silent growth.
- **Technical Implementation:** `UpdateFileStore` cleanup.
- **Dependencies:** `UpdateFileStore`.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Expired removed, fresh kept.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F18 — A partial file never installs
- **Purpose:** A truncated APK with a valid prefix must not reach the installer.
- **Functionality:** Streamed digest compared before atomic publish.
- **User Benefit:** No corrupt install.
- **Technical Implementation:** Existing staging path.
- **Dependencies:** `UpdateFileStore`.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Truncated rejected.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F19 — Install is the user's action
- **Purpose:** Silent self-update outside a store is unacceptable.
- **Functionality:** Stage and prompt; the platform installer takes its own consent.
- **User Benefit:** Control.
- **Technical Implementation:** No silent install path.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No silent install call.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F20 — Declining is remembered
- **Purpose:** Re-prompting a declined release every launch is nagging.
- **Functionality:** Declined version suppressed until a newer one appears.
- **User Benefit:** Quiet.
- **Technical Implementation:** Declined version in state.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Declined suppressed, newer shown.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F21 — Update failure is a warning
- **Purpose:** A failed update leaves old rules with no signal.
- **Functionality:** One warning per day with a category, through FX-14.
- **User Benefit:** Visible staleness.
- **Technical Implementation:** `Event.UPDATE_FAILED`.
- **Dependencies:** FX-14.
- **Resource Impact:** None.
- **Privacy and Security:** No exception text.
- **Testing Requirements:** One per day; category only.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F22 — Success is silent
- **Purpose:** A successful background check is not news.
- **Functionality:** No notification on a successful check.
- **User Benefit:** Quiet.
- **Technical Implementation:** No event mapping.
- **Dependencies:** FX-14.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No notification for success.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F23 — Release notes are plain text
- **Purpose:** Remote HTML with images is a tracking surface.
- **Functionality:** Notes are rendered as text with links shown, not fetched.
- **User Benefit:** No remote content in the prompt.
- **Technical Implementation:** Text-only rendering.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** No remote pixel.
- **Testing Requirements:** No image or HTML fetch in the notes path.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F24 — Notes length is bounded
- **Purpose:** A 200 KB changelog is not readable on a phone.
- **Functionality:** Truncate at a documented length with an explicit marker.
- **User Benefit:** Readable prompt.
- **Technical Implementation:** Constant plus ellipsis marker.
- **Dependencies:** R18-F23.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** At and over the bound.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F25 — Version and size shown before download
- **Purpose:** The user cannot judge an offer without them.
- **Functionality:** The prompt states both values from the descriptor.
- **User Benefit:** Informed choice.
- **Technical Implementation:** Fields from the decision input.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Both present; no invented values.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F26 — Offline behaviour is stated
- **Purpose:** A check that silently does nothing looks broken.
- **Functionality:** With no network the prompt says the check was skipped and when it will retry.
- **User Benefit:** No mystery.
- **Technical Implementation:** Skip reason in the decision.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Offline skip reason present.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F27 — No background download without consent
- **Purpose:** Fetching 30 MB unasked is not a background task, it is a decision.
- **Functionality:** Downloads start only from the prompt.
- **User Benefit:** Data control.
- **Technical Implementation:** No worker path that downloads.
- **Dependencies:** R18-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No download call from any worker.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F28 — Metered networks defer downloads
- **Purpose:** Leaving Wi-Fi mid-download should not cost the user money.
- **Functionality:** The handover flag (FX-12) pauses the download unless allowed.
- **User Benefit:** Data cost control.
- **Technical Implementation:** Plan flag consumed by the downloader.
- **Dependencies:** FX-12.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Metered pauses; unmetered resumes.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F29 — Progress is measured
- **Purpose:** An animated bar is not progress.
- **Functionality:** Bytes received over total, both shown.
- **User Benefit:** Truthful feedback.
- **Technical Implementation:** Counters from the stream.
- **Dependencies:** R18-F18.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Progress monotonic; total from the descriptor.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F30 — Cancelling removes the file
- **Purpose:** A cancelled download must not leave a partial APK.
- **Functionality:** Cancellation deletes the staging file.
- **User Benefit:** No residue.
- **Technical Implementation:** `UpdateFileStore` delete on cancel.
- **Dependencies:** `UpdateFileStore`.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Cancel leaves no file.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F31 — Check interval is honoured
- **Purpose:** The stored interval is meaningless if the checker ignores it.
- **Functionality:** Checks respect the resolved 6–168 hour interval.
- **User Benefit:** Predictable network use.
- **Technical Implementation:** Settings value consumed by the checker.
- **Dependencies:** R13-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Early check skipped; due check runs.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F32 — No check storm on launch
- **Purpose:** Foregrounding repeatedly should not trigger repeated checks.
- **Functionality:** Checks are debounced to one per interval per process.
- **User Benefit:** No wasted requests.
- **Technical Implementation:** In-memory timestamp.
- **Dependencies:** R18-F31.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Repeated launches produce one check.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F33 — Metadata is cached with a TTL
- **Purpose:** Re-fetching the same JSON wastes battery.
- **Functionality:** Cached for the policy window; a manual check bypasses the cache.
- **User Benefit:** Fewer requests.
- **Technical Implementation:** Small cache with expiry.
- **Dependencies:** R18-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Cache hit inside window; manual bypass.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F34 — Stable channel only by default
- **Purpose:** Pre-releases should not arrive unasked.
- **Functionality:** Only stable releases are offered unless the user opts in.
- **User Benefit:** Predictability.
- **Technical Implementation:** Channel flag in the descriptor.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Pre-release rejected by default, allowed when opted in.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F35 — Channel downgrade is blocked
- **Purpose:** Switching back to stable must not install an older build silently.
- **Functionality:** The strict upgrade rule applies across channels.
- **User Benefit:** No surprise downgrade.
- **Technical Implementation:** Channel-independent version comparison.
- **Dependencies:** R18-F05.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Cross-channel lower version rejected.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F36 — Version arithmetic is documented and tested
- **Purpose:** `major*10000 + minor*100 + patch` is a convention nobody wrote down.
- **Functionality:** The formula is documented and pinned by a table test.
- **User Benefit:** Predictable ordering.
- **Technical Implementation:** Shared function used by parser and test.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Table of tags → codes; overflow rejected.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F37 — Tag parsing is strict
- **Purpose:** A tag like `v3.2.0-beta` must not be read as `3.2.0`.
- **Functionality:** Only the documented pattern is accepted; anything else is rejected.
- **User Benefit:** No mis-ordered releases.
- **Technical Implementation:** Anchored pattern.
- **Dependencies:** R18-F36.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Accepted and rejected tag table.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F38 — Signature state is shown in the prompt
- **Purpose:** The user is being asked to trust code; say what was verified.
- **Functionality:** The prompt states digest verified and signer verified/skipped.
- **User Benefit:** Informed consent.
- **Technical Implementation:** From the check list.
- **Dependencies:** R18-F11.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Both states rendered.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F39 — Prompt is accessible
- **Purpose:** A prompt with icon-only actions is unusable with TalkBack.
- **Functionality:** Every action has a descriptive label.
- **User Benefit:** Operable.
- **Technical Implementation:** Text actions.
- **Dependencies:** R18-F25.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Labels present.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F40 — Prompt is localisable
- **Purpose:** The updater bypasses Compose string handling.
- **Functionality:** All text from resources.
- **User Benefit:** Correct language.
- **Technical Implementation:** Resource ids.
- **Dependencies:** R18-F25.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No literal text in the update prompt.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Blocked (string extraction)

### R18-F41 — Dismiss without a decision
- **Purpose:** Backing out of a prompt should not count as declining.
- **Functionality:** Dismiss keeps the release available; decline suppresses it.
- **User Benefit:** No accidental suppression.
- **Technical Implementation:** Two distinct state transitions.
- **Dependencies:** R18-F20.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Dismiss ≠ decline.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F42 — Update history is local and bounded
- **Purpose:** "When did it last update?" has no answer today.
- **Functionality:** Last N attempts with outcome and version, local only.
- **User Benefit:** Explainable.
- **Technical Implementation:** Bounded ring in DataStore.
- **Dependencies:** R10-F09.
- **Resource Impact:** Bounded.
- **Privacy and Security:** No identifiers.
- **Testing Requirements:** Bounded growth; no network data stored.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F43 — No update analytics
- **Purpose:** Reporting update outcomes is behavioural data.
- **Functionality:** Nothing leaves the device.
- **User Benefit:** No tracking.
- **Technical Implementation:** No network calls in the history path.
- **Dependencies:** R18-F42.
- **Resource Impact:** None.
- **Privacy and Security:** Structural.
- **Testing Requirements:** No HTTP client in the history path.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F44 — Rejected: silent background install
- **Purpose:** Considered as a convenience, and rejected: installing code without a tap is not a behaviour this app will have.
- **Functionality:** Would install automatically.
- **User Benefit:** Convenience, at the cost of control.
- **Technical Implementation:** Not implemented.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Rejected by policy.
- **Testing Requirements:** Covered by F19.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R18-F45 — Rejected: third-party APK mirrors
- **Purpose:** Considered as a fallback if GitHub is unreachable, and rejected: an untrusted mirror is an untrusted update.
- **Functionality:** Would download from alternative hosts.
- **User Benefit:** Availability, at the cost of the trust root.
- **Technical Implementation:** Not implemented.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Rejected by policy.
- **Testing Requirements:** Host set remains closed (existing test).
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R18-F46 — Diagnostics report the gate, not the URL
- **Purpose:** Support needs the reason, not the download link.
- **Functionality:** Bundle carries check outcomes and the release version code.
- **User Benefit:** Diagnosable.
- **Technical Implementation:** R10 section, `INTERNAL`.
- **Dependencies:** R10-F01.
- **Resource Impact:** Small.
- **Privacy and Security:** No URL, no host.
- **Testing Requirements:** No URL field in the bundle.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F47 — A failed digest is never retried blindly
- **Purpose:** A digest mismatch means the bytes are wrong; retrying the same URL wastes data.
- **Functionality:** A digest failure counts toward the cooldown and is not retried automatically.
- **User Benefit:** No loop.
- **Technical Implementation:** Failure classification in state.
- **Dependencies:** R18-F10.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Digest failure stops retries.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F48 — The gate is fuzzed
- **Purpose:** Trust decisions are exactly where parsing bugs hurt.
- **Functionality:** Random descriptors never throw; every rejection is typed.
- **User Benefit:** Robustness.
- **Technical Implementation:** Property-style sweep over junk values.
- **Dependencies:** R18-F01.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Junk sweep passes.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F49 — Trust chain documented
- **Purpose:** The chain (TLS → metadata → digest → signer → platform installer) must be reviewable as a whole.
- **Functionality:** `docs/quality/UPDATE_TRUST.md` states each link and what it does not protect against.
- **User Benefit:** Honest security claim.
- **Technical Implementation:** Documentation.
- **Dependencies:** R18-F01.
- **Resource Impact:** None.
- **Privacy and Security:** States the TOFU limitation explicitly.
- **Testing Requirements:** Every documented link maps to a check.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R18-F50 — The gate is the only path
- **Purpose:** Documentation and tests are worthless if a second path exists.
- **Functionality:** CI asserts that no download or install call exists outside the gated flow.
- **User Benefit:** The guarantee holds.
- **Technical Implementation:** Grep check in CI.
- **Dependencies:** R18-F13.
- **Resource Impact:** None.
- **Privacy and Security:** Structural.
- **Testing Requirements:** Grep passes today and fails on regression.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 18 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | **F01** `UpdateTrustPolicy` (pure gate, 18 tests) |
| Rejected by policy | **F44** (silent background install), **F45** (third-party mirrors) |
| Proposed | 48 |
| Wired into the app | **0** — `GitHubUpdate` still decides for itself |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=722 failed=0` before this round's tests |
