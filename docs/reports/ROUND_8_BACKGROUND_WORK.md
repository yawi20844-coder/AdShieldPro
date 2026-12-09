# Round 8 — One work window, honest retries, bounded maintenance

**Commit:** `b0dbb9b` · **Verified:** core-verification 719 passing / 0 failing · android-verification success (unit tests + `lintRelease` + debug/release APKs) · android-build success

Two workers, two different ideas of when the phone was allowed to work. Filter sync retried every
failure forever; maintenance ran every step regardless of how long it took.

| # | Addition | Kind | Backing |
|---|---|---|---|
| R8-01 | `WorkWindowPolicy` — battery, heat, battery saver, connectivity in one verdict | core + tests | `BackgroundWorkPolicyTest` |
| R8-02 | `WorkSchedulingAdvice` — decision → WorkManager constraints | core + tests | `BackgroundWorkPolicyTest` |
| R8-03 | `WorkRetryPolicy` — retry transient, abandon permanent, cap the attempts | core + tests | `BackgroundWorkPolicyTest` |
| R8-04 | `IdleMaintenancePlan` — steps with cost and benefit that fit the run's budget | core + tests | `BackgroundWorkPolicyTest` |
| R8-05 | `WorkDiagnostics` + `BackgroundWorkLog` — bounded record of run outcomes | core + tests | `BackgroundWorkPolicyTest` |
| R8-06 | `readWorkWindow()` — one device reading shared by both workers | **live code** | `worker/WorkWindowReader.kt` |
| R8-07 | Filter sync defers when the window is closed | **live code** | `FilterUpdateWorker` |
| R8-08 | Filter sync abandons permanent failures instead of retrying forever | **live code** | `FilterUpdateWorker` |
| R8-09 | Both periodic requests ask for constraints from the same mapping | **live code** | both workers |
| R8-10 | Maintenance gates each step on the plan and reports what it ran | **live code** | `SmartOptimizationWorker` |

## Behaviour that changed

- Filter sync no longer downloads at 8% battery, in a warm device, or with battery saver on and no
  network: it records `DEFERRED` with the reason and lets WorkManager retry later.
- A 404, a redirected-to-HTTP download, "zero valid rules" or a refused collapsing update is now
  `ABANDONED` after the policy decision (or after 4 attempts for transient errors) instead of
  waking the device every backoff interval forever. The next *scheduled* run still tries again, so a
  one-off outage cannot disable updates permanently.
- Maintenance records what it did (`IdleMaintenancePlan.explanation`) and the notification's
  sub-text says how many runs happened and how many need attention.

## Verification note

The regex that extracts `HTTP 404`-style codes from failure text was written through a shell
heredoc, which needs `\\\\d` to survive into Kotlin. `android-verification` compiled and
`lintRelease` passed, and the retry bounds are covered by `BackgroundWorkPolicyTest`, including the
`429`/`503` retry cases and the permanent-failure cases.

## Honest limits

- `BackgroundWorkLog` is process memory: after a force-stop the record is empty. It is deliberately
  not persisted, because "did it run?" does not justify a stored log.
- `WorkWindowPolicy` treats a device on battery above 15% with no thermal pressure as allowed. It
  does not model Doze maintenance windows directly; WorkManager does that.
- The maintenance plan's costs are static estimates, not measurements.
- No device run: deferral behaviour, the 4-attempt cap and the notification sub-text are
  compile-, lint- and unit-test-verified, not observed on hardware.
