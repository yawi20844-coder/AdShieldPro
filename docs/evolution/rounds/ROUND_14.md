# Round 14 — Notifications and user communication

**Round purpose:** notifications are the app's only voice when the screen is off, and today that
voice is three channels created inline, with no rule about when to speak, how often, or what to say
when the user has already muted the channel. A VPN also has one notification it cannot suppress, and
pretending otherwise would be dishonest.

**Measured starting point (2026-12-09):**

- Three channels are created at three different call sites:
  `AdShieldVpnService.createNotificationChannel()` (`IMPORTANCE_LOW`, badge off),
  `GitHubUpdate.kt:133` (`"App updates"`, `IMPORTANCE_DEFAULT`) and
  `SmartOptimizationWorker.kt:100` (optimizer). There is **no** shared channel registry, so ids,
  names and importance can drift independently.
- There is **no** decision layer: nothing deduplicates, nothing rate-limits, nothing respects a quiet
  period, and nothing checks whether the user has blocked a channel before posting to it.
- Notification permission (API 33+) is not requested anywhere — grep for `POST_NOTIFICATIONS` in the
  Kotlin sources returns nothing, although the manifest targets SDK 36.
- The foreground-service notification is mandatory on modern Android. It is the one notification the
  app cannot choose to omit, and no screen says so.

**Already owned elsewhere:** power deferral reasons (FX-08), diagnostics event ring (R10), storage
pressure (R09), handover status text (R12). This round adds **whether, when and what to notify**.

---

### R14-F01 — One notification decision for every event

- **Purpose:** Every call site today decides on its own to post; there is no dedup, no rate limit, no quiet period and no channel check.
- **Functionality:** Given an event, the channel's state, recent history and a policy, return one decision: show, suppress with a reason, or defer to a stated time.
- **User Benefit:** Notifications become predictable instead of whatever the last code path wanted.
- **Technical Implementation:** `core/notify/NotificationPolicy.kt` (pure, deterministic); critical events bypass quiet hours and rate limits, but a channel the user blocked is never bypassed.
- **Dependencies:** None.
- **Resource Impact:** Arithmetic over a bounded history.
- **Privacy and Security:** Decisions carry event kinds and fingerprints, never a domain or package name.
- **Testing Requirements:** Channel-disabled, duplicate, rate-limit, quiet-hour, critical-bypass, deterministic ordering. **Implemented and tested in this round.**
- **Priority:** High
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R14-F02 — A single channel registry

- **Purpose:** Three channels created in three places can disagree about id, name and importance.
- **Functionality:** All channel ids, names, descriptions and importances are declared once and created from that registry.
- **User Benefit:** Consistent notification settings screen.
- **Technical Implementation:** `core/notify/NotificationChannels.kt`; ids are constants, never string literals at call sites.
- **Dependencies:** R14-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every channel id is a constant; no duplicate id; importance values pinned.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F03 — The foreground notification is honest

- **Purpose:** The ongoing notification cannot be removed while the tunnel runs; users interpret a mandatory notification as a nuisance unless it explains itself.
- **Functionality:** Its text states what is running and why it must be visible; no promotional copy is ever placed in it.
- **User Benefit:** The requirement is explained rather than hidden.
- **Technical Implementation:** Text from the status model (R12-F28), actions pause/stop only.
- **Dependencies:** R12-F28.
- **Resource Impact:** None.
- **Privacy and Security:** No domain, no per-app detail.
- **Testing Requirements:** Text contains the reason; no marketing string; actions are pause/stop only.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F04 — Notification permission is requested with a reason

- **Purpose:** On API 33+ posting without permission silently fails, and the user sees a VPN with no status.
- **Functionality:** The permission is requested at the moment it becomes relevant, with a one-line explanation, and denial is respected without repeated prompts.
- **User Benefit:** No silent failure to notify.
- **Technical Implementation:** `POST_NOTIFICATIONS` flow; denial state surfaced in the health snapshot (R10-F06).
- **Dependencies:** R10-F06.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Denied state detected; no second automatic prompt; status still accurate without notifications.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs device)

### R14-F05 — Blocked channels are never worked around

- **Purpose:** If a user muted a channel, posting to another channel is a violation of an explicit choice.
- **Functionality:** A disabled channel yields `SUPPRESS_CHANNEL_DISABLED`, and the app does not substitute a different channel.
- **User Benefit:** Muting means muting.
- **Technical Implementation:** Channel state read before posting; policy cannot select a fallback channel.
- **Dependencies:** R14-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Respects the user's surface.
- **Testing Requirements:** Disabled channel suppresses; no fallback outcome exists in the enum.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F06 — De-duplication with a fingerprint

- **Purpose:** A retry loop that fails five times must not produce five identical notifications.
- **Functionality:** Notifications within a policy window that share a fingerprint are suppressed, and the count of suppressed repeats is available for later display.
- **User Benefit:** One message instead of a stream.
- **Technical Implementation:** Fingerprint is a stable hash of event kind and a non-identifying detail key.
- **Dependencies:** R14-F01.
- **Resource Impact:** Bounded history.
- **Privacy and Security:** The fingerprint must not encode a domain or package.
- **Testing Requirements:** Duplicate suppressed; different fingerprint passes; window boundary exact.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F07 — Rate limit with a stated budget

- **Purpose:** Even distinct events can become noise during a bad network day.
- **Functionality:** At most N notifications per rolling hour per channel, after which events are counted and summarised rather than posted.
- **User Benefit:** A ceiling on interruption.
- **Technical Implementation:** Sliding window over bounded history.
- **Dependencies:** R14-F01.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Limit respected; critical bypass documented and tested; summary count accurate.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F08 — Quiet hours

- **Purpose:** Notifications at 03:00 about a filter update are hostile.
- **Functionality:** A user-defined quiet window defers non-critical notifications to its end instead of dropping them.
- **User Benefit:** Nothing important is lost, nothing wakes the user.
- **Technical Implementation:** Window as start/end minutes of day, wrap-around supported.
- **Dependencies:** R14-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Inside, outside, wrap-around, exact boundaries; critical bypass.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F09 — Critical means critical

- **Purpose:** Protection being off is not the same as an update being available.
- **Functionality:** A named, closed set of critical events (protection stopped unexpectedly, VPN revoked by another app, lockdown blocking traffic) bypasses quiet hours and rate limits.
- **User Benefit:** The user hears the things that matter.
- **Technical Implementation:** Severity derived from a closed enum; a test enumerates the critical set.
- **Dependencies:** R14-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every critical event bypasses both; non-critical never does.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F10 — No notification carries a domain

- **Purpose:** A notification appears on the lock screen and in the shade, which is the least private place in the system.
- **Functionality:** Notification text is restricted to event kinds, counts and states; never a hostname, package name or IP.
- **User Benefit:** Lock-screen privacy by construction.
- **Technical Implementation:** Text builders accept only enum-derived strings; a test asserts no domain-like token is possible.
- **Dependencies:** R14-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Removes the most common leak in ad-blocker apps.
- **Testing Requirements:** Fixture text contains no domain; builder API has no string parameter for a domain.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F11 — Lock-screen visibility is a user choice

- **Purpose:** Some users want the ongoing notification visible; others do not.
- **Functionality:** The channel's lock-screen visibility is set explicitly and explained.
- **User Benefit:** Control over what appears on a locked device.
- **Technical Implementation:** Channel visibility constant in the registry (R14-F02).
- **Dependencies:** R14-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral, but respects a real boundary.
- **Testing Requirements:** Visibility value asserted per channel.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F12 — Notification actions are safe by default

- **Purpose:** A notification action that stops protection with one tap and no confirmation is a footgun.
- **Functionality:** Stop and pause actions are explicit and labelled; nothing destructive is a single silent tap from the shade.
- **User Benefit:** No accidental loss of protection.
- **Technical Implementation:** Action labels name the effect ("Pause filtering for 5 minutes").
- **Dependencies:** R14-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Action labels contain their effect; no action stops protection without an explicit label.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F13 — Group summaries instead of stacks

- **Purpose:** Android groups notifications per app; unrelated events stacked in the shade are hard to read.
- **Functionality:** Related events share a group key and produce one summary.
- **User Benefit:** The shade stays readable.
- **Technical Implementation:** Group key per channel family.
- **Dependencies:** R14-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Group keys stable per family; summary count matches children.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F14 — Routine events are silent

- **Purpose:** A successful background sync does not deserve a sound.
- **Functionality:** Routine completion events use a silent, low-importance channel or no notification at all.
- **User Benefit:** Only meaningful things interrupt.
- **Technical Implementation:** Importance per event in the registry.
- **Dependencies:** R14-F02.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Routine events map to silent importance; no sound request on that channel.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F15 — Protection degraded is always communicated

- **Purpose:** The worst state for a blocker is running while filtering nothing, and it is currently silent.
- **Functionality:** A degraded state (no usable upstream, rules refused, paused) posts a critical notification with the reason and a one-tap path to the health screen.
- **User Benefit:** The user is not falsely protected.
- **Technical Implementation:** Degraded state derived from the health snapshot (R10-F06); severity critical.
- **Dependencies:** R10-F06, R14-F09.
- **Resource Impact:** One notification per degradation, deduplicated.
- **Privacy and Security:** Honest absence of protection.
- **Testing Requirements:** Each degraded cause produces exactly one notification; recovery clears it; no domain in text.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F16 — Storage pressure warning is specific

- **Purpose:** "Storage low" without a number is not actionable.
- **Functionality:** The warning states the measured size, the cap and the proposed action, reusing the retention plan (FX-09).
- **User Benefit:** Understandable and fixable.
- **Technical Implementation:** Numbers from `RetentionPlanner.Plan`.
- **Dependencies:** FX-09.
- **Resource Impact:** None.
- **Privacy and Security:** Sizes only.
- **Testing Requirements:** Text includes both numbers; no domain or package.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F17 — Deferral notices are opt-in

- **Purpose:** Explaining every deferred background job would be a notification feed, not a product.
- **Functionality:** Battery deferrals are shown in diagnostics only unless the user asks to be told.
- **User Benefit:** No chatter.
- **Technical Implementation:** Severity INFO, default suppressed.
- **Dependencies:** FX-08.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Default suppression asserted; opt-in produces one summarised notification per day at most.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F18 — Update notifications name the version

- **Purpose:** "An update is available" without a version cannot be judged.
- **Functionality:** Version, size and signature state are included; installation remains a user action.
- **User Benefit:** Informed update.
- **Technical Implementation:** Values from the update checker.
- **Dependencies:** Existing update path.
- **Resource Impact:** None.
- **Privacy and Security:** No download URL with tracking parameters.
- **Testing Requirements:** Version present; no tracking query parameters; signature state shown.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F19 — Update failure is a warning, not silence

- **Purpose:** A failed update leaves the user on an old rule set with no signal.
- **Functionality:** A failure posts one warning with the failure category from `DnsFailureDiagnostics`-style categorisation, not a raw exception.
- **User Benefit:** Visible staleness.
- **Technical Implementation:** Category enum, deduplicated per day.
- **Dependencies:** R14-F06.
- **Resource Impact:** None.
- **Privacy and Security:** No exception text in the shade.
- **Testing Requirements:** Category rendered; raw message never; dedup within the day.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F20 — No marketing notifications, ever

- **Purpose:** A "rate us" or "try premium" notification in a privacy tool reads as a betrayal.
- **Functionality:** The event enum contains only operational events; there is no promotional event kind.
- **User Benefit:** The notification surface stays operational.
- **Technical Implementation:** Closed enum plus a CI grep for promotional copy in notification builders.
- **Dependencies:** R14-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Enum enumeration test; grep check.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F21 — Notification content has a single source

- **Purpose:** Duplicated text between notification and screen drifts.
- **Functionality:** Notification text derives from the same status model the app displays.
- **User Benefit:** Consistent statements.
- **Technical Implementation:** Status model from R12-F28 passed to the builder.
- **Dependencies:** R12-F28.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Same inputs produce the same sentence in both places.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F22 — Deep links open the relevant screen

- **Purpose:** A notification that opens the home screen makes the user hunt.
- **Functionality:** Each event kind maps to one destination (health, updates, settings, log).
- **User Benefit:** One tap to the fix.
- **Technical Implementation:** Destination in the registry, not at the call site.
- **Dependencies:** R14-F02.
- **Resource Impact:** None.
- **Privacy and Security:** The destination must not carry a domain in its extras.
- **Testing Requirements:** Every event kind has a destination; no domain in intent extras.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F23 — Dismissal is respected for a window

- **Purpose:** A dismissed notification that reappears immediately teaches users to ignore all of them.
- **Functionality:** A dismissed non-critical notification is not reposted for the policy window.
- **User Benefit:** Dismiss means dismissed.
- **Technical Implementation:** Dismissal recorded in the bounded history.
- **Dependencies:** R14-F06.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Dismissed within window suppressed; after window allowed; critical ignores dismissal.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F24 — Ongoing notification is updated, not re-posted

- **Purpose:** Reposting an identical ongoing notification causes flicker and sound.
- **Functionality:** The same notification id is updated in place with `setOnlyAlertOnce`.
- **User Benefit:** No visual noise every status change.
- **Technical Implementation:** Fixed id per channel.
- **Dependencies:** R14-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Same id across updates; alert-once set.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F25 — Notification of a paused tunnel

- **Purpose:** Paused is a distinct state and the notification must not keep saying "protected".
- **Functionality:** Pause changes the ongoing text and, if the pause is time-boxed, shows the remaining time.
- **User Benefit:** The state is unambiguous.
- **Technical Implementation:** Status model includes pause remaining.
- **Dependencies:** R14-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Honest state.
- **Testing Requirements:** Paused text differs; remaining time accurate to the minute; resume restores text.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F26 — Notification after a crash-free restart

- **Purpose:** After a service restart, the user should not receive a "protection restored" fanfare for a normal restart.
- **Functionality:** Routine restarts update the ongoing notification silently; only abnormal recovery is a critical event.
- **User Benefit:** Fewer meaningless alerts.
- **Technical Implementation:** Restart cause from the restore decision (FX-04).
- **Dependencies:** FX-04.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Normal restart silent; abnormal recovery critical.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F27 — Channel names are stable identifiers

- **Purpose:** Renaming a channel resets the user's per-channel settings on some Android versions.
- **Functionality:** Channel ids never change; display names can.
- **User Benefit:** User's channel choices survive updates.
- **Technical Implementation:** Id constants frozen, documented.
- **Dependencies:** R14-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Id values pinned by a test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F28 — Notification channels are created once

- **Purpose:** Creating a channel on every service start is wasted work and risks re-applying importance.
- **Functionality:** Channel creation is idempotent and performed at application start.
- **User Benefit:** None directly; fewer surprises.
- **Technical Implementation:** Registry applied once in `Application.onCreate`.
- **Dependencies:** R14-F02.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Registry application is idempotent; importance not overridden after user change.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F29 — Importance is never raised silently

- **Purpose:** Bumping a channel's importance to get attention overrides the user's intent.
- **Functionality:** Importance is set at creation only, and lowered (never raised) if the app is still allowed to.
- **User Benefit:** The user stays in control.
- **Technical Implementation:** Explicit policy in the registry code.
- **Dependencies:** R14-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No run-time importance increase path exists (inspection + test).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F30 — Vibration and sound are opt-in per channel

- **Purpose:** A blocker that buzzes on every ruleset refresh is uninstalled.
- **Functionality:** Only the alerts channel may use default sound/vibration; others are silent.
- **User Benefit:** Predictable interruption.
- **Technical Implementation:** Registry defaults.
- **Dependencies:** R14-F02.
- **Resource Impact:** Positive (battery).
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Sound/vibration flags per channel pinned.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F31 — Notification text is localisable

- **Purpose:** Notifications bypass the Compose string handling and are the easiest place to hard-code English.
- **Functionality:** All notification text comes from string resources with formatted arguments.
- **User Benefit:** Correct language everywhere.
- **Technical Implementation:** Resource ids in the registry; no literal text in builders.
- **Dependencies:** R14-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No literal user-visible text in the notify package (grep).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Blocked (string extraction not done yet)

### R14-F32 — Accessibility of notification actions

- **Purpose:** Icon-only notification actions are unusable with TalkBack.
- **Functionality:** Every action has a content description naming its effect.
- **User Benefit:** The notification is operable without sight.
- **Technical Implementation:** Action titles are descriptive strings, not icons alone.
- **Dependencies:** R14-F12.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Each action has a non-empty descriptive title.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F33 — Notification counts are visible in diagnostics

- **Purpose:** "It notifies too much" should be measurable.
- **Functionality:** Counts shown and suppressed per event kind, in the local diagnostics ring.
- **User Benefit:** The claim can be checked.
- **Technical Implementation:** R10 counters keyed by event kind.
- **Dependencies:** R10-F08.
- **Resource Impact:** Fixed.
- **Privacy and Security:** Counts only.
- **Testing Requirements:** Show/suppress counts increment; no fingerprints exported.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F34 — Notification history is not persisted

- **Purpose:** A stored notification history is another behavioural log.
- **Functionality:** History lives in memory only, bounded, and is discarded on process death.
- **User Benefit:** No residual record of what was shown.
- **Technical Implementation:** In-memory ring inside the notifier.
- **Dependencies:** R14-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Removes a persistence path.
- **Testing Requirements:** No disk write from the history (grep); bounded size.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F35 — Notifications as a marketing channel

- **Purpose:** Considered as a way to announce features, and rejected: the notification surface is for operational state only.
- **Functionality:** Would post promotional content.
- **User Benefit:** None that survives the loss of trust.
- **Technical Implementation:** Not implemented.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral, but the decision protects the product's credibility. Rejected.
- **Testing Requirements:** Covered by F20's enum and grep checks.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R14-F36 — Notification-based analytics

- **Purpose:** Considered as a way to measure engagement, and rejected: the product has no analytics and this would be the first.
- **Functionality:** Would report which notifications were shown or tapped.
- **User Benefit:** Better messaging, at the cost of a behavioural record.
- **Technical Implementation:** Not implemented.
- **Dependencies:** Would need a backend.
- **Resource Impact:** None.
- **Privacy and Security:** Rejected for the same reason as R10-F37.
- **Testing Requirements:** CI grep for analytics calls in the notify package.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R14-F37 — Permission denial is a first-class state

- **Purpose:** Denied notifications mean the app cannot explain itself outside the screen, and pretending otherwise hides a support cause.
- **Functionality:** Denial appears in the health snapshot and in the diagnostics bundle (counts only).
- **User Benefit:** Diagnosable.
- **Technical Implementation:** State from R14-F04 into R10-F06.
- **Dependencies:** R14-F04.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Denied state present; bundle section carries the boolean.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F38 — No notifications before the user starts protection

- **Purpose:** A fresh install should not produce notifications for work it has not been asked to do.
- **Functionality:** Background notifications require that protection has been started at least once.
- **User Benefit:** Quiet install.
- **Technical Implementation:** Gate on the active-preference flag (R13).
- **Dependencies:** R13-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No notification before first start; after first start normal policy applies.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F39 — Notification suppression is explained in the app

- **Purpose:** If notifications are suppressed by policy, the user should be able to find out why.
- **Functionality:** The diagnostics screen lists recent suppressions with their reasons (channel, duplicate, quiet hours, rate limit).
- **User Benefit:** No invisible decision.
- **Technical Implementation:** In-memory history read by diagnostics.
- **Dependencies:** R14-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Event kinds only.
- **Testing Requirements:** Each suppression reason rendered with its policy value.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F40 — Rate-limit summary is honest

- **Purpose:** Suppressing ten notifications and saying nothing hides a real problem.
- **Functionality:** When the rate limit suppresses events, one summary notification states how many and of what kind.
- **User Benefit:** The ceiling does not hide the signal.
- **Technical Implementation:** Summary event fired when the window closes.
- **Dependencies:** R14-F07.
- **Resource Impact:** One notification.
- **Privacy and Security:** Counts and kinds only.
- **Testing Requirements:** Summary count equals suppressed count; no summary when zero suppressed.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F41 — Foreground-service notification survives a channel change

- **Purpose:** A user lowering the channel importance can hide the ongoing notification; the app must still function.
- **Functionality:** The service runs regardless and the app explains the consequence rather than fighting the setting.
- **User Benefit:** No broken behaviour and no hidden state.
- **Technical Implementation:** No re-prompt; explanatory text in the health screen.
- **Dependencies:** R14-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Low-importance channel still runs the service; explanation present.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F42 — Notification timing is testable

- **Purpose:** Timing rules are where notification bugs live.
- **Functionality:** The policy takes `now` and history as inputs; a table-driven test covers quiet hours across midnight and rate-limit windows.
- **User Benefit:** Predictable behaviour.
- **Technical Implementation:** Injected clock; no `System.currentTimeMillis()` in the policy.
- **Dependencies:** R14-F01.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No ambient clock reads in the policy (inspection); midnight wrap test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F43 — One notification per state change, not per packet

- **Purpose:** A busy DNS path could otherwise trigger status notifications constantly.
- **Functionality:** Status notifications are emitted on state transitions only, not on counters.
- **User Benefit:** A quiet shade during heavy traffic.
- **Technical Implementation:** Transition detection in the status model.
- **Dependencies:** R14-F21.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** N identical statuses produce one notification; a change produces one.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F44 — Notification of an exhausted retry budget

- **Purpose:** Handover retries that all failed produce a silent gap the user interprets as a broken app.
- **Functionality:** A single warning states that the network changed repeatedly and queries could not be completed.
- **User Benefit:** An explanation instead of mystery.
- **Technical Implementation:** Event from the handover plan's outcomes.
- **Dependencies:** FX-12.
- **Resource Impact:** One notification per window.
- **Privacy and Security:** No domains.
- **Testing Requirements:** Fires once per window; text names the network change, not a site.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F45 — Notification of revoked VPN permission

- **Purpose:** When another VPN or the user revokes permission, protection stops; this is the single most important notification the app can send.
- **Functionality:** Critical notification with the reason and a one-tap path to re-enable.
- **User Benefit:** Immediate awareness.
- **Technical Implementation:** Existing `onRevoke` path posts through the policy as critical.
- **Dependencies:** R14-F09.
- **Resource Impact:** None.
- **Privacy and Security:** Honest state.
- **Testing Requirements:** Revoke produces exactly one critical notification; no domain; recovery clears it.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F46 — Notification text avoids alarmism

- **Purpose:** "Your privacy is at risk!" for a paused tunnel is manipulative.
- **Functionality:** Wording states the fact and the action, without threat language.
- **User Benefit:** Trustworthy tone.
- **Technical Implementation:** Wording policy plus review checklist.
- **Dependencies:** R14-F15.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Grep for banned phrases; review.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F47 — Notification identifiers are not device identifiers

- **Purpose:** Using a stable per-install id in a notification tag or group could become a tracking key.
- **Functionality:** Notification ids are fixed constants per channel, never derived from a device value.
- **User Benefit:** No hidden identifier.
- **Technical Implementation:** Constant ids; no random per-install values.
- **Dependencies:** R14-F24.
- **Resource Impact:** None.
- **Privacy and Security:** Structural.
- **Testing Requirements:** Ids are compile-time constants (inspection + test).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F48 — A write-up of who may notify and when

- **Purpose:** Six rules across two packages are hard to keep consistent without one statement.
- **Functionality:** `docs/quality/NOTIFICATION_POLICY.md` states the event set, severities, channel mapping and suppression rules.
- **User Benefit:** Reviewable behaviour.
- **Technical Implementation:** Documentation plus the enum as the executable form.
- **Dependencies:** R14-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Makes "no marketing, no analytics" explicit.
- **Testing Requirements:** Every documented event exists in the enum; no enum entry is undocumented.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F49 — Notification behaviour is covered by the honesty policy

- **Purpose:** A notification saying "protected" while filtering is degraded is a false claim in the place users trust most.
- **Functionality:** Any status text must be derived from measured state; unknown renders as unknown.
- **User Benefit:** The app never lies in the shade.
- **Technical Implementation:** Status model uses `DiagnosticValue` (R10-F46).
- **Dependencies:** R10-F46, R14-F15.
- **Resource Impact:** None.
- **Privacy and Security:** Honest absence of protection.
- **Testing Requirements:** Unknown status renders an unknown string, never "protected".
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R14-F50 — Notify the user when an update changes notification behaviour

- **Purpose:** Muting a channel is a decision; an update that re-maps events quietly overrides it.
- **Functionality:** A mapping change is documented in the release notes and never re-applies importance.
- **User Benefit:** No silent re-routing.
- **Technical Implementation:** Registry changes reviewed against the policy document.
- **Dependencies:** R14-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Registry snapshot test diffs on change, forcing a review.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 14 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | **F01** `NotificationPolicy` (pure policy, 21 tests) |
| Rejected by policy | **F35** (marketing notifications), **F36** (notification analytics) |
| Proposed | 48 |
| Wired into the app | **0** — the three call sites still post unconditionally; no permission flow exists |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=639 failed=0` before this round's tests |
