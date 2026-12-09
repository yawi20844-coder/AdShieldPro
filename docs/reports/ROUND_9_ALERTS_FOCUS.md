# Round 9 — Alert severity, quiet hours and focus sessions

**Commit:** `e74f22b` · **Verified:** core-verification 727 passing / 0 failing · android-verification success (unit tests + `lintRelease` + debug/release APKs) · android-build success

Quiet hours existed as arithmetic in `QuietHoursPolicy` with nothing consulting it, "snooze" did
not exist at all, and each notification site created its own channel with its own importance.

| # | Addition | Kind | Backing |
|---|---|---|---|
| R9-01 | `AlertSeverityMap` — nine alert kinds, severity, quiet-hour bypass, channel | core + tests | `AlertRoutingTest` |
| R9-02 | `AlertDeliveryPolicy` — deliver / hold / suppress with a reason and a delivery time | core + tests | `AlertRoutingTest` |
| R9-03 | `FocusSessionPolicy` — presets, hard 240-minute cap, countdown, critical-only interruption | core + tests | `AlertRoutingTest` |
| R9-04 | `SnoozePolicy` — three snoozes, one for critical, then escalation instead of silence | core + tests | `AlertRoutingTest` |
| R9-05 | `NotificationChannelPlan` — the app's four channels defined once | core + tests | `AlertRoutingTest` |
| R9-06 | Quiet hours in settings (start/end minute, **default off**) | **data model** | `UserPreferencesRepository` |
| R9-07 | Maintenance alerts gated by the delivery policy | **live code** | `SmartOptimizationWorker` |
| R9-08 | VPN status channel built from the plan | **live code** | `AdShieldVpnService` |
| R9-09 | Maintenance channel built from the plan | **live code** | `SmartOptimizationWorker` |
| R9-10 | `NotificationPermissionAdvice` — a denied permission is recorded, not swallowed | core + tests, **wired** | `AlertRoutingTest` |

## Behaviour that changed

- A protection-critical alert (protection degraded, resolver probe failed, VPN stopped
  unexpectedly) is delivered even inside quiet hours and during a focus session. A list that is
  stale or a low-storage warning is held and states when it will arrive.
- Quiet hours default to **off**: a blocker that silences itself without being asked is a bug, not
  a feature. When enabled, the window is stored and consulted by the maintenance worker.
- A denied `POST_NOTIFICATIONS` no longer produces a silent no-op: the run is recorded as deferred
  with the sentence that explains how to fix it.
- Both channels now come from `NotificationChannelPlan`, so importance cannot drift between the
  VPN service and the optimizer worker.

## Honest limits

- Quiet hours and focus sessions have policy and storage but **no UI control yet**: the setting can
  be changed through the repository, and the worker honours it, but there is no toggle on the
  Settings screen. That is Round 10's accessibility/settings work, and this report does not claim
  otherwise.
- `SnoozePolicy` and `FocusSessionPolicy` are tested policies with no caller yet; the notification
  they would snooze is the maintenance one, which posts at most once per run.
- No device run: hold/suppress behaviour under a real Do Not Disturb profile is unobserved.
