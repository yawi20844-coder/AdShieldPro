# Round 17 — First-run setup, consent and readiness

**Round purpose:** the app has no first-run experience at all: permission, consent and platform caveats
are discovered by trial, and nothing states whether protection can actually start. This round models
setup as a plan with real gates, so the app cannot claim readiness it does not have.

**Measured starting point (2026-12-09):**

- There is **no** onboarding, welcome or first-run flow: grep for `onboard|firstRun|welcome` across
  `app/src/main/java` returns nothing, and the screen package contains only feature screens
  (`HomeScreen`, `SettingsScreen`, `FiltersScreen`, …).
- VPN consent is requested when the user taps start; notification permission is never requested
  (`POST_NOTIFICATIONS` absent), and battery-optimisation exemption is not part of any flow.
- Nothing tells the user which of these steps are *required* and which are optional, and nothing
  distinguishes "protection is running" from "protection could run if you agreed".
- The product's honest-capability rule (rounds 07/10) requires that a "ready" claim be measurable;
  today there is nothing to measure.

**Already owned elsewhere:** restore decisions (FX-04), notification permission as a first-class state
(R14-F37), health snapshot (R10-F06), settings resolution (FX-13). This round adds **sequencing and
gating for the first run**.

---

### R17-F01 — A setup plan with real gates

- **Purpose:** Without a model, "setup complete" is whatever a screen decided to show.
- **Functionality:** Given platform readiness, produce an ordered step list where each step is done, pending, blocked or not applicable, with a reason; plus `readyToProtect` and `setupComplete` derived from those states.
- **User Benefit:** The app states exactly what is missing before protection can run.
- **Technical Implementation:** `core/setup/SetupPlan.kt` (pure, deterministic); required steps are VPN consent, starting protection and verifying resolution; notifications, battery exemption and always-on are optional and never block readiness.
- **Dependencies:** None.
- **Resource Impact:** Trivial; computed on screen entry.
- **Privacy and Security:** Reasons name platform capabilities only; no identifiers.
- **Testing Requirements:** Every status, ordering, gating by SDK level, refusal to report complete without consent. **Implemented and tested in this round.**
- **Priority:** High
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R17-F02 — Consent is a hard gate

- **Purpose:** Android will not let the tunnel start without VPN consent, and a plan that says "ready" beforehand is wrong.
- **Functionality:** Starting protection is `BLOCKED` until consent is granted, and `readyToProtect` is false.
- **User Benefit:** The button state matches reality.
- **Technical Implementation:** Dependency expressed in the planner, not in the UI.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Consent missing → blocked; granted → pending/done as appropriate.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F03 — Notifications are optional and version-gated

- **Purpose:** `POST_NOTIFICATIONS` exists only on API 33+, and notifications are helpful rather than necessary.
- **Functionality:** The step is `NOT_APPLICABLE` below API 33, `PENDING` when denied, and never blocks readiness.
- **User Benefit:** No spurious setup failure on older devices.
- **Technical Implementation:** SDK constant in the planner.
- **Dependencies:** R17-F01, R14-F04.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** API 32 and 33 boundary; optional status.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F04 — Battery exemption is explained, not pushed

- **Purpose:** Asking for an exemption without a reason is the pattern users correctly distrust.
- **Functionality:** The step is optional and its explanation states what it changes and what happens without it.
- **User Benefit:** Informed choice.
- **Technical Implementation:** Wording plus the power policy (FX-08).
- **Dependencies:** FX-08.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Explanation present; declining leaves readiness intact.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F05 — Always-on is offered only where supported

- **Purpose:** The setting does not exist on every device or profile.
- **Functionality:** `NOT_APPLICABLE` when unsupported, `PENDING` otherwise, never blocking.
- **User Benefit:** No dead-end instruction.
- **Technical Implementation:** Support flag as input.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Supported/unsupported both asserted.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F06 — Verification needs a network

- **Purpose:** The final step resolves a documentation domain; without a network it cannot pass.
- **Functionality:** `BLOCKED` with a network reason, and `setupComplete` false, rather than a false success.
- **User Benefit:** Honest completion.
- **Technical Implementation:** Network flag as input.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral (the verification domain is fixed and public).
- **Testing Requirements:** No network → blocked and incomplete; network + verified → complete.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F07 — Completion is derived, never asserted

- **Purpose:** A stored "onboarding done" flag outlives the conditions that justified it.
- **Functionality:** `setupComplete` is recomputed from the current states every time it is read.
- **User Benefit:** Revoking consent reopens setup instead of leaving a false "done".
- **Technical Implementation:** No persisted completion flag in the plan.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Revoked consent after completion yields incomplete.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F08 — Setup is resumable

- **Purpose:** A user who grants consent and closes the app should not start over.
- **Functionality:** Each step's state is derived from the platform, so reopening resumes wherever reality is.
- **User Benefit:** No repeated prompts.
- **Technical Implementation:** Stateless plan recomputation.
- **Dependencies:** R17-F07.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Recompute after each partial step reaches the same state as a continuous run.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F09 — Onboarding is skippable

- **Purpose:** A blocking tutorial is a reason to uninstall.
- **Functionality:** The user can leave setup at any point; the home screen states protection is not active.
- **User Benefit:** Control.
- **Privacy and Security:** Neutral.
- **Technical Implementation:** Skip action does not write a "complete" flag.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Testing Requirements:** Skipping leaves readiness false and completion false.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F10 — One screen states what the app does not do

- **Purpose:** Capability expectations decide whether the product feels honest.
- **Functionality:** States that it filters DNS (not all traffic), cannot remove video ads served from the same host, and does not see encrypted content.
- **User Benefit:** Accurate expectations at the start rather than a support thread later.
- **Technical Implementation:** Wording tied to the round-07/10 honesty policy.
- **Dependencies:** R16-F38.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** All three statements present; no "blocks all ads" phrasing.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F11 — Defaults are protection-maximal and choice-minimal

- **Purpose:** A first run that preselects exclusions or weakens filtering has made decisions for the user.
- **Functionality:** Whole-device exclusion mode, no exclusions, standard protection, no custom rules.
- **User Benefit:** Protection on by default.
- **Technical Implementation:** Values pinned by the settings defaults test (R13-F40).
- **Dependencies:** R13-F40.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Defaults asserted; no preselected packages.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F12 — No account, no sign-in, no email

- **Purpose:** Identity is the first thing a privacy tool should not ask for.
- **Functionality:** Setup has no identity step and there is no account concept anywhere.
- **User Benefit:** Nothing to leak.
- **Technical Implementation:** Absent by construction; asserted by grep.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Structural.
- **Testing Requirements:** Grep for account/auth primitives in onboarding paths.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F13 — Terms are shown, not accepted by scrolling

- **Purpose:** A consent screen that requires scrolling to the bottom is theatre.
- **Functionality:** If any acknowledgement is shown, it is a single explicit action with the text visible.
- **User Benefit:** Honest consent.
- **Technical Implementation:** No scroll-gated acceptance.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No scroll-position gate in the flow.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F14 — The verification step uses a fixed public domain

- **Purpose:** Verifying with a user's domain would leak interest.
- **Functionality:** A documented fixed domain is resolved once.
- **User Benefit:** Verification without disclosure.
- **Technical Implementation:** Constant in the policy.
- **Dependencies:** R17-F06.
- **Resource Impact:** One query.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Constant used; no user input path.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F15 — A failed verification explains itself

- **Purpose:** "Setup failed" with no cause is the most common support ticket shape.
- **Functionality:** The failure maps to a category (no network, resolver unreachable, filtering intercepted) with one sentence of advice.
- **User Benefit:** Self-service.
- **Technical Implementation:** Reuses `DnsFailureDiagnostics` categories.
- **Dependencies:** `DnsFailureDiagnostics`.
- **Resource Impact:** None.
- **Privacy and Security:** Categories only.
- **Testing Requirements:** Each category rendered; no raw exception text.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F16 — Setup progress is measured, not animated

- **Purpose:** A progress bar that fills on a timer is a lie.
- **Functionality:** Progress is done-steps over required-steps.
- **User Benefit:** Truthful feedback.
- **Technical Implementation:** Derived from the plan.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** 0/3, 1/3 … 3/3 mapping; optional steps excluded.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F17 — The home screen shows the same state as setup

- **Purpose:** Two surfaces computing readiness differently will disagree.
- **Functionality:** Both read the same plan.
- **User Benefit:** Consistent messaging.
- **Technical Implementation:** Single source.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Same inputs → identical strings.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F18 — Setup reopens when protection stops unexpectedly

- **Purpose:** A revoked VPN permission silently ends protection; the app should say so on next open.
- **Functionality:** The plan reports blocked/incomplete and the home screen offers the fix.
- **User Benefit:** No silent unprotected state.
- **Technical Implementation:** Derived, not stored (F07).
- **Dependencies:** R17-F07.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Revoked consent → blocked with the reason.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F19 — Reduced-capability devices are supported honestly

- **Purpose:** Some devices restrict VPN or battery features.
- **Functionality:** Unsupported optional steps become `NOT_APPLICABLE`, and required steps that cannot be satisfied produce a clear statement rather than a workaround.
- **User Benefit:** No fake setup.
- **Technical Implementation:** Explicit not-applicable branch.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Each unsupported combination asserted.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F20 — No permission is requested before it is explained

- **Purpose:** A permission dialog without context is a coin flip.
- **Functionality:** Each permission step carries a one-sentence explanation shown before the system prompt.
- **User Benefit:** Better-informed decisions.
- **Technical Implementation:** Explanation string per step.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every permission-taking step has an explanation.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F21 — Declining is remembered without nagging

- **Purpose:** Repeated prompts after a refusal are hostile.
- **Functionality:** A declined optional step stays pending but is not re-prompted automatically in the same session.
- **User Benefit:** Control.
- **Technical Implementation:** Session-scoped suppression.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** One prompt per session; explicit retry always available.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F22 — The first run reports the device's VPN capability

- **Purpose:** Some configurations (another always-on VPN, managed profile) prevent this app's tunnel.
- **Functionality:** The plan reports the capability it detected, and setup explains a refusal.
- **User Benefit:** No dead end.
- **Technical Implementation:** Capability flag as input.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Capability absent → required step blocked with the reason.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F23 — Setup never starts protection on its own

- **Purpose:** A VPN starting without an explicit tap is exactly what users fear.
- **Functionality:** Every path to starting requires the user's action after consent.
- **User Benefit:** Explicit control.
- **Technical Implementation:** No automatic start in the flow.
- **Dependencies:** R17-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No auto-start call in the setup path.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F24 — The setup text is localisable

- **Purpose:** First-run text is the most-read text in the app.
- **Functionality:** All strings come from resources with no concatenation.
- **User Benefit:** Correct language at the worst possible time to be confused.
- **Technical Implementation:** Resource ids.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No literal text in the setup package.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Blocked (string extraction)

### R17-F25 — Setup is accessible

- **Purpose:** A blocked step conveyed by colour alone is invisible to some users.
- **Functionality:** Each state has a text label and a content description.
- **User Benefit:** Usable by everyone.
- **Technical Implementation:** Compose semantics per step.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every state has a label; no colour-only signal.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (UI tooling)

### R17-F26 — First run records nothing

- **Purpose:** A "onboarding completed" event with timestamps is behavioural data.
- **Functionality:** Setup writes no analytics and no timestamp; the only persistence is the settings the user actually chose.
- **User Benefit:** No tracing of the first session.
- **Technical Implementation:** No event emission from setup.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Structural.
- **Testing Requirements:** Grep for event calls in the setup package.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F27 — The plan is pure and testable

- **Purpose:** Setup logic that needs a device is logic that never gets tested here.
- **Functionality:** All inputs are booleans and an SDK level.
- **User Benefit:** Verified behaviour.
- **Technical Implementation:** No Android imports in the planner.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No Android type in the planner signature.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F28 — A blocked step names its dependency

- **Purpose:** "Blocked" without "because" is not actionable.
- **Functionality:** The explanation names the step that must come first.
- **User Benefit:** The user knows the next action.
- **Technical Implementation:** Reason strings from the planner.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Blocked reasons mention their prerequisite.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F29 — No hidden defaults for optional permissions

- **Purpose:** Requesting battery exemption silently on first launch is a dark pattern.
- **Functionality:** Optional steps are only entered by explicit action.
- **User Benefit:** No surprise prompts.
- **Technical Implementation:** Flow enters step only on tap.
- **Dependencies:** R17-F04.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No automatic request on launch.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F30 — Setup states what data never leaves the device

- **Purpose:** The first run is the only moment a user will read this.
- **Functionality:** One short block states: no account, no browsing history upload, no analytics, support bundle only on request.
- **User Benefit:** Trust grounded in specific claims.
- **Technical Implementation:** Wording tied to rounds 10 and 14.
- **Dependencies:** R10-F24, R14-F36.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** All four statements present.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F31 — Onboarding cannot be used to upsell

- **Purpose:** The first run is the easiest place to push a subscription.
- **Functionality:** No promotional step exists; a closed enum of steps forbids it.
- **User Benefit:** No manipulation at the moment of least knowledge.
- **Technical Implementation:** Step enum with no promotional member.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Enum enumeration test; grep for pricing text.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F32 — Rejected: mandatory tutorial before use

- **Purpose:** Considered as a way to explain the product, and rejected: a gate between the user and protection is a reason to uninstall.
- **Functionality:** Would block the app until completed.
- **User Benefit:** Explanations, at the cost of access.
- **Technical Implementation:** Not implemented.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Rejected by policy; setup is skippable (F09).
- **Testing Requirements:** Covered by F09.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R17-F33 — Rejected: account creation for cross-device sync

- **Purpose:** Considered for convenience, and rejected for the same reason as R13-F35.
- **Functionality:** Would identify the user to a server.
- **User Benefit:** Convenience, paid for with identity.
- **Technical Implementation:** Not implemented.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Rejected by policy.
- **Testing Requirements:** Covered by F12.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R17-F34 — Setup state appears in diagnostics

- **Purpose:** "It never worked" needs a state, not a guess.
- **Functionality:** Bundle reports which required steps are missing and which optional steps are pending — booleans only.
- **User Benefit:** Faster triage.
- **Technical Implementation:** R10 section, `INTERNAL`.
- **Dependencies:** R10-F01.
- **Resource Impact:** Small.
- **Privacy and Security:** Booleans only.
- **Testing Requirements:** Section contains step names and booleans, no timestamps.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F35 — No "setup complete" notification

- **Purpose:** Celebrating a permission grant is noise.
- **Functionality:** Completion changes the home screen, nothing else.
- **User Benefit:** Quiet.
- **Technical Implementation:** No notification on completion.
- **Dependencies:** R14-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No completion event mapped to a notification.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F36 — The verification query is not logged

- **Purpose:** A logged setup query is a tiny browsing record.
- **Functionality:** The verification query is excluded from the query log like any other system query.
- **User Benefit:** No residue.
- **Technical Implementation:** System-query flag in the logging path (FX-02).
- **Dependencies:** FX-02.
- **Resource Impact:** None.
- **Privacy and Security:** Prevents a small leak.
- **Testing Requirements:** Verification query produces no log row.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F37 — Acknowledge the platform's own VPN disclosure

- **Purpose:** Android shows its own VPN consent dialog with a disclaimer; the app should not contradict it.
- **Functionality:** The app's text matches the platform's framing rather than promising something the dialog did not.
- **User Benefit:** Consistent consent.
- **Technical Implementation:** Wording review.
- **Dependencies:** R17-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Wording review checklist item.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F38 — Setup handles a second VPN honestly

- **Purpose:** If another VPN is active, consent will be requested and then the tunnel may be superseded.
- **Functionality:** Setup states the possibility and does not promise stability it cannot control.
- **User Benefit:** No surprise disconnect.
- **Technical Implementation:** Wording plus R12-F33.
- **Dependencies:** R12-F33.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Statement present.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F39 — The plan is versioned with the app

- **Purpose:** Steps differ by platform level; a plan built for one version must not be reused for another.
- **Functionality:** The SDK level is an explicit input and every branch is asserted per level.
- **User Benefit:** Correct behaviour across devices.
- **Technical Implementation:** Boundary tests at 32/33.
- **Dependencies:** R17-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Boundary tests.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F40 — Setup text avoids fear appeals

- **Purpose:** "You are unprotected!" on first launch is manipulation.
- **Functionality:** Neutral statements of fact with a next action.
- **User Benefit:** Trust.
- **Technical Implementation:** Wording policy (R14-F46).
- **Dependencies:** R14-F46.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Grep for banned phrases.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F41 — The plan reports what it cannot know

- **Purpose:** Platform state can be unreadable without extra permissions.
- **Functionality:** Unknown inputs are modelled as unknown, not false.
- **User Benefit:** No invented state.
- **Technical Implementation:** Tri-state where needed.
- **Dependencies:** R10-F46.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Unknown input yields pending with an honest reason, never "done".
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F42 — Setup does not pre-select a resolver

- **Purpose:** Defaults are a product decision, and the default resolver is documented (R13-F39).
- **Functionality:** The default resolver is used and named; setup does not silently vary it.
- **User Benefit:** Predictability.
- **Technical Implementation:** Default from settings.
- **Dependencies:** R13-F39.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Default named in setup; unchanged by setup.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F43 — The home screen explains a blocked start

- **Purpose:** A start button that does nothing is the worst first impression.
- **Functionality:** The button state and the reason come from the plan.
- **User Benefit:** Actionable.
- **Technical Implementation:** Same plan.
- **Dependencies:** R17-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Blocked button has a visible reason.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F44 — Setup does not request the battery exemption by default

- **Purpose:** It is the most intrusive optional permission and the least necessary.
- **Functionality:** Offered, explained, never automatic.
- **User Benefit:** No surprise.
- **Technical Implementation:** Explicit action only.
- **Dependencies:** R17-F04.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No request during setup entry.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F45 — Setup steps have stable identifiers

- **Purpose:** Diagnostics and tests refer to steps by name across releases.
- **Functionality:** Enum values, not strings built at call sites.
- **User Benefit:** Consistent reporting.
- **Technical Implementation:** Step enum.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Values pinned by a test.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F46 — Completion does not depend on the optional steps

- **Purpose:** A user who declines notifications has still completed setup.
- **Functionality:** `setupComplete` only considers required steps.
- **User Benefit:** No nag.
- **Technical Implementation:** One predicate.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** All optional pending + required done → complete.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F47 — A first-run test asserts no network calls

- **Purpose:** Setup is where a privacy tool most often phones home.
- **Functionality:** Architecture check that the setup package performs no request beyond the single verification query, which goes through the normal resolver path.
- **User Benefit:** Verifiable promise.
- **Technical Implementation:** Grep plus review.
- **Dependencies:** R17-F14.
- **Resource Impact:** None.
- **Privacy and Security:** Structural.
- **Testing Requirements:** No HTTP client in the setup package.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F48 — Setup can be revisited

- **Purpose:** Settings change after the first run; the user should be able to see the checklist again.
- **Functionality:** A settings entry opens the same plan view read-only.
- **User Benefit:** Recoverable.
- **Technical Implementation:** Same screen, different entry.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Reopened view shows current state.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F49 — Setup documentation

- **Purpose:** The gating logic and the optional/required split must be reviewable.
- **Functionality:** `docs/quality/SETUP_POLICY.md` states each step, its gate and its consequence.
- **User Benefit:** Predictable product.
- **Technical Implementation:** Documentation plus the planner as executable form.
- **Dependencies:** R17-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every documented step exists in the enum.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R17-F50 — Setup honesty is part of the release checklist
- **Purpose:** A new required step or a new permission can break the honesty of the readiness claim.
- **Functionality:** Any change to the step set or its gating requires updating the policy document and the tests in the same change.
- **User Benefit:** The claim stays true.
- **Technical Implementation:** Checklist item in the release process.
- **Dependencies:** R17-F49.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Review checklist.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 17 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | **F01** `SetupPlan` (pure planner, 19 tests) |
| Rejected by policy | **F32** (mandatory tutorial), **F33** (account creation) |
| Proposed | 48 |
| Wired into the app | **0** — no setup screen exists; readiness is not computed anywhere |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=704 failed=0` before this round's tests |
