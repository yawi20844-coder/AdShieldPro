# Bug hunt #3 — dead controls, stuck buttons, and a rule that keeps them fixed

**Date:** 2026-12-09 · **Branch:** `arena/7e6f42dc-adshieldpro` · **Base:** `329a997`
**Method:** a real toolchain (JDK 17 + Kotlin 2.0.21, the compiler version this repo pins), the
project's own gates executed locally, plus a written static sweep for the UI defect classes the
user reported ("fix UI button").
**Verification:** `tools/build-standalone.sh` → `SUMMARY passed=439 failed=0`;
`dns-harness.sh` → `34 passed, 0 failed`; `verify_room_migration.py 2 3` → `VALID`;
`website-smoke.mjs` → `PASS`; `git diff --check` → clean.
**CI on this branch:** core-verification, android-build and android-verification all green
(debug + release APKs built).

## Scope and evidence boundary (read this first)

- **What was reproduced:** every core-path claim below is backed by a local run or by reading the
  exact expression. The CodeAuditor rules CA-8/CA-9 were proven to **fail on the pre-fix source and
  pass on the fixed source** (`git archive HEAD` into `/tmp/origrepo`, then run the auditor).
- **What was not reproduced locally:** the Compose UI could not be compiled *in the sandbox* —
  AndroidX is not reachable from it (only npm/PyPI are), so `:app:compileDebugKotlin` cannot run
  here. UI edits were therefore kept to statements that need no new state or new composable types,
  every touched file was brace/quote-lexed, and every new value read is an ordinary `settings.*`
  field the file already reads elsewhere. **The compile gate was then run on GitHub Actions for
  this branch and passed** (see "CI evidence" at the end): `android-build` produced real debug and
  release APKs and `android-verification` ran unit tests + lint + both builds. The device smoke
  test remains mandatory.
- **Not claimed:** no device/OEM behaviour was observed. Where a UI symptom depends on runtime
  timing (DataStore emission order, a WebView callback thread) the reasoning is stated so it can be
  checked, not asserted as observed.

## Defects found and fixed

| # | Sev | Location | Defect | Fix |
|---|---|---|---|---|
| 1 | **High** | `ui/viewmodel/AdShieldViewModel.kt` (5 sites) | **Busy flags that gate buttons were only cleared on the success path.** `_isUpdatingFilters`, `_isRunningSmartBoost`, `_isScanningJunk` are bound to `enabled = !flag`. One exception (full disk during a junk scan, a revoked mount, an OkHttp crash) left "Sync lists", "Smart Boost", "CLEAN NOW" and "Rescan" permanently greyed out for the life of the process — with no error shown. | `try/catch(CancellationException→rethrow)/catch(Exception→report)/finally{flag=false}` on `triggerManualFilterUpdate`, `runOneTapSmartBoost`, `scanJunk`, `cleanSelectedJunk`. |
| 2 | **High** | `ui/viewmodel/AdShieldViewModel.kt` | **The QNAME-0x20 switch did nothing visible.** The resolver property *was* changed, but `qnameCaseRandomisationActive` comes only from `refreshIntelligenceState()`, which this function never called (its sibling `setAnswerValidationEnabled` did). The flow never emitted, so the controlled `Switch(checked = …)` kept rendering the old value and Compose snapped the thumb back: a control that performs its action and still looks broken. | `refreshIntelligenceState()` added, exactly as the sibling already had. |
| 3 | **High** | `ui/viewmodel/AdShieldViewModel.kt` + `UserPreferencesRepository.kt` | **Excluding an app rebuilt the list from a stale snapshot.** `loadInstalledApps()` read `settingsState.value` — the UI's *observed* copy, which lags the DataStore write that `toggleExcludedAppPackage` had just made. The switch redrew in its previous position. | `loadInstalledApps()` now reads `getSettingsSnapshot()`; the repo call returns whether the set actually changed. |
| 4 | **Medium** | `UserPreferencesRepository.toggleExcludedAppPackage` | At the 2 000-app cap the write was **silently discarded** while the caller reported "Excluded …". A refusal that looks like success is the classic "button does nothing". | Returns `Boolean`; the ViewModel reports that the cap was reached. |
| 5 | **Medium** | `ui/screens/OptimizerScreen.kt` (Battery & Temp) | The primary action applied `settings.batteryMode` — the mode **already active** — so picking Battery Saver and pressing it re-applied the old profile and announced it. The button and the mode list contradicted each other. | The button keeps its (correct) re-apply semantics but is now **labelled with the mode it applies** ("Re-apply Battery Saver profile"); selection stays on the list rows. |
| 6 | **Medium** | `ui/screens/RulesScreen.kt`, `ui/screens/FiltersScreen.kt` | **Submit-with-blank-form.** "Save & Apply" accepted an empty domain; "Add & Validate" accepted a name-less, `https://`-only source. Both closed the dialog *before* validation failed, so the only error was a snackbar behind the dismissed dialog — from the user's side the button did nothing. | Confirm buttons are `enabled` only with non-blank input; the dialog stays open. |
| 7 | **Medium** | `ui/viewmodel/AdShieldViewModel.refreshSystemTelemetry` | Ran **on the UI thread** from a 5-second loop. `readBatteryThermalSnapshot()` deserialises a sticky broadcast; `evaluateCurrentHealth()` then re-read all of the same sources, so the binder work happened twice per tick. | Moved to `Dispatchers.IO`, single set of reads. |
| 8 | **Medium** | `ui/screens/BrowserScreen.kt` | The "Blocked Ads / Pop-ups / Params Stripped" strip is plain Compose state fed only from WebView callbacks on page boundaries. Requests intercepted on a worker thread or stripped on a redirect never reached it, so a working blocker could read `0`. | 1 s poll of the blocker's atomic counters. |
| 9 | **Medium** | `ui/screens/BrowserScreen.kt` + VM | Custom cosmetic selectors could be **added but never listed or removed** (`removeCustomCosmeticSelector` had no caller anywhere). A typo stayed active on every page with no way to undo it short of wiping app data. | Active selectors are listed with a per-row Remove action, wired through `AdBlockerHubScreen` → `MainActivity`; the add path now reports "already exists / limit reached" instead of always claiming success. |
| 10 | Low | `core/dns/QueryDispatcher.release` | `fun release(…) = synchronized(this) { … return … }` — a non-local `return` in an expression body with inferred type. **Kotlin 2.0.21 accepts it; Kotlin 2.5.0 rejects it** ("returns are prohibited in functions with expression body and without explicit return type"). Pinned by compiling the file with both. | Block body with `return@synchronized`; compiles on 2.0.21 *and* 2.5.0. |
| 11 | Low | `core/audit/CodeAuditor.kt` | The auditor had no rule for either defect class above, so they could return unnoticed. | **CA-8** (a function that sets and clears a busy flag must have a `finally`) and **CA-9** (a ViewModel coroutine entry point with a generic `catch (Exception)` must rethrow `CancellationException` first). |

## The rules actually catch the bugs (this is the part that matters)

Running the same auditor binary against the **pre-fix** tree and the fixed tree:

```
pre-fix : CodeAuditor: 7/9 rules pass, 2 fail
          FAIL CA-8 [AdShieldViewModel.kt: a function sets and clears a busy flag without a finally]
          FAIL CA-9 [AdShieldViewModel.kt: generic Exception catch without CancellationException rethrow]

fixed   : CodeAuditor: 9/9 rules pass, 0 fail
```

CA-8 was first written as a *file-level* "does this file contain `finally`" test. That version
**passed on the pre-fix source**, because the ViewModel's 5-second polling loop has its own
`try/finally` in a different function. A rule that cannot fail is decoration, so the check was
rewritten to be scoped per function (`CodeAuditor.functionBodies`) and then verified to fail.
`CodeAuditorDowngradeRuleTest` gained three tests for this, including the exact pre-fix shape.

## Checked and found correct (no change made — recorded on purpose)

- **`AdShieldVpnService.startVpnTunnel` generation bookkeeping.** I suspected a double-start could
  cancel the *newer* tunnel. Reading the ternary
  `if (generation == tunnelGeneration.get()) tunnelJob = newJob else newJob.cancel()` shows it
  already cancels only the **stale** generation. I had rewritten it for clarity and **reverted it**:
  the change was behaviour-neutral and its justifying comment was overstated.
- **Every `MainActivity → ViewModel` reference resolves** (46 properties, all `viewModel::` methods)
  — scripted check, not eyeballed.
- **No composable button lacks `onClick`**; no `remember { }` captures a stale composable
  parameter; no `!!`/`.first()`/`.last()` on empty-capable data in `ui/`.
- **Room schema:** `version = 3`, `app_daily_stats` entity present, `MIGRATION_2_3` registered, and
  the real-SQLite migration check passes. (Note: `AdShieldDatabase/3.json` is **not committed** —
  `exportSchema = true` will regenerate it; the 2→3 migration itself is verified by the Python
  harness, not by a schema-diff test.)
- **Update path** (`GitHubReleaseClient` → `UpdatePromptActivity` → `GitHubApkDownload`): the
  `versionCode` derivation `major*10_000 + minor*100 + patch` matches `app/build.gradle.kts`, and
  the digest/URL/host checks agree end to end.
- **`Sparkline`** already guards the `points.size < 2` case; `KitGeometry.normalise` returns
  `emptyList()` for empty input, so the `last()` after the guard is unreachable for empty lists.
- **The website** (`docs/index.html`) passes its own suite: 127 146 bytes, unique IDs, anchors,
  runtime, demo interactions, reduced motion, no-script class, watchdog recovery.

## CI evidence (branch `arena/7e6f42dc-adshieldpro`, commit `ba81499`)

| Workflow | Result | Run |
|---|---|---|
| `core-verification` | **PASS** (439/439) | [`48376722265`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48376722265) |
| `android-build` | **PASS** — debug + release APKs attached (31 275 478 B / 15 016 454 B) | [`48376722261`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48376722261) |
| `android-verification` | **PASS** — unit tests, lint, `assembleDebug`, `assembleRelease` | [`48376722344`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48376722344) |

`android-verification` was **red on `main`** at the base commit `329a997` (run `48281840349`,
KSP plugin resolution error) and is green here; `core-verification` and `android-build` were green
on `main` both before and after.

## Remaining risk (stated, not hidden)

- The Compose UI changes in #3, #5, #6, #8 and #9 compile and pass lint/unit tests (CI above) but
  have **not been exercised on a device**. They are deliberately additive: no new screen parameter
  in the middle of a list (the one new callback is trailing and defaulted — the exact mistake
  `BUG_HUNT_2` recorded), and no new imports beyond `LaunchedEffect`, `delay` and `Delete` which the
  Gradle classpath already provides.
- `SegmentedBar` (`ui/components/FuturisticKit.kt`) has an `onSelect` parameter it never calls and
  no `clickable` affordance. It is **currently unused** by every screen, so it cannot produce a dead
  button today. It is left in place because it renders correctly and is not a defect in shipped UI;
  the next caller would need to add the interaction.
- UI symptoms that depend on DataStore emission order (#3) are reasoned from the code, not observed
  on a device.
