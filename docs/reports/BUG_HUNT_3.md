# BUG HUNT 3 — UI button audit and compile-level sweep

Date: 2026-12-09 (UTC)  
Branch: `arena/26d3db35-adshieldpro`  
Baseline: `329a997f97fdff078eb78f91654dfcbf0addb4aa`

Scope: *"fix all bugs like a bug hunter — especially UI buttons — anything big, fix it."*
This pass (a) audited every interactive UI element in the app for broken/misleading button
behaviour, (b) compiled everything compilable with a real Kotlin compiler (the exact project
version, 2.0.21, plus 2.5.0 for forward compatibility) to catch compile-level defects, and
(c) re-verified the core suite and the website smoke test.

Method notes. The sandbox has no Android SDK, so the Compose/UI layer cannot be fully type-checked
locally. UI files were compiled with missing-Android-dependency noise filtered out and every
remaining diagnostic classified by hand (all residuals were dependency artefacts — listed in §4).
Core/pure-Kotlin code was compiled **and executed** via `tools/build-standalone.sh` on a locally
provisioned JDK 25 + kotlinc toolchain. Android-dependent layers were audited statically with
focus on destructive actions and settings-surprise behaviour.

---

## 1. UI button defects — found and fixed

| Sev | Defect | Evidence | Fix |
|---|---|---|---|
| **High** | **"Export receipts" exported nothing.** The Intelligence screen button built the hash-chained JSON receipt and then dropped it, showing only *"Receipts exported (N chars)"*. No file, no share sheet — a user who trusted the message had no receipts at all. | `MainActivity.kt` `onExportReceipts` callback only measured `json.length`. | The export now launches the Android share sheet (`ACTION_SEND`, `text/plain`) with the receipt JSON so it can be saved/sent/verified offline; the feedback text is truthful either way (and reports when no share target exists). |
| **Medium** | **Browser Back/Forward buttons were permanently enabled.** Tapping them with no history did nothing — dead buttons. | `BrowserScreen.kt`: `IconButton(onClick = { webViewRef.value?.goBack() })` with no `enabled`. | `canGoBack`/`canGoForward` are now tracked from `WebView.canGoBack()/canGoForward()` (updated in `onPageFinished` + `doUpdateVisitedHistory`) and the buttons are disabled when they cannot act. |
| **Medium** | **Cosmetic-filter JS was re-injected on every keystroke.** The `AndroidView` `update` block re-runs on *every* recomposition — typing in the address bar, each load-progress tick — and each run called `evaluateJavascript` on the live page. | `BrowserScreen.kt` `update = { … evaluateJavascript(cosmeticScript …) }` unconditional. | The injection is keyed on `(cosmeticFiltering, host, siteExceptions, customSelectors)` and only re-runs when that key changes. Page loads still inject via `onPageFinished`. |
| **Medium** | **"Clear" history button was one tap from permanent data loss.** Wipes every DNS log and statistic on the device with no confirmation. | `ActivityScreen.kt` `OutlinedButton(onClick = onClearHistory)`. | Added a confirmation `AlertDialog` ("This permanently deletes… cannot be undone") with a red confirm action; cancel is the safe default. |
| **Low** | **"Restore JSON" button active on an empty input.** Tapping restore with a blank buffer produced a confusing "Restore failed" toast. | `SettingsScreen.kt` backup dialog confirm button. | Button is now `enabled = backupJsonBuffer.isNotBlank()` (same guard the rules import dialog already had). |
| **Low** | **System back on Intelligence exited the app.** Intelligence is a sub-surface of Home (deliberately not a bottom-bar tab), but the back handler only unwound the About overlay. | `MainActivity.kt` `BackHandler(enabled = showAboutScreen)`. | Back now unwinds one level at a time: About → previous, Intelligence → Home. |

Audited and found **correct** (no change): the shield power tap and protection switch
(`onToggleVpn(!isActiveOrPaused)` semantics match their labels in every state), Pause/Resume
(incl. notification action buttons, which toggle on the real `isPaused` state), quick actions
row, protection-mode selector, Optimizer sub-tabs and all five tab action sets (Smart Boost,
Junk Cleaner incl. exclusion dialog, RAM Manager, Game Booster, Battery & Temp — the battery
mode button re-applies the persisted `settings.batteryMode`, which `runAutoBatteryOptimize`
persists before returning), Filters/Rules dialogs (add/edit/import/export/sandbox tester,
with export populating the shared buffer correctly), Settings resolver editors (validated
before apply), app-exclusion dialog, privacy dialog, About links, UpdatePrompt download/install
buttons, and the website's demo/reset controls (`tools/website-smoke.mjs` passes).

## 2. Compile-level sweep — found and fixed

| Sev | Defect | Evidence | Fix |
|---|---|---|---|
| **Medium (forward-compat)** | `QueryDispatcher.release` used bare `return` inside an expression-body function (`fun release(...) = synchronized(this) { … return … }`). Accepted by Kotlin 2.0.21, **hard error** in Kotlin 2.5 (`"returns are prohibited in functions with expression body and without explicit return type"` — verified both compilers locally). This is exactly the kind of latent break that blocks a toolchain upgrade. | `core/dns/QueryDispatcher.kt:113`. | Rewrote as a block body. Behaviour identical (non-local returns from the inline `synchronized` lambda); `QueryDispatcherTest` passes unchanged. |

Also fixed while in the area: dead code in `AdShieldViewModel.reloadTunnelIfConnected`
(an `Intent` was constructed, then a different path sent the command — the variable was never
used).

Verified **clean** by compilation: `core/` (all), `engine/filter`, `engine/dns` packet/TCP
layers, `update/UpdateSecurity + UpdateFileStore`, `domain/model` (Optimizer, Stats, resolver
validator), `data/repository` (BundledFilterCatalog, ConfigurationImportValidator,
AdaptiveRulesCoordinator), `data/local/preferences/ConfigurationSettingsValidator`,
`engine/dns/CnameChainExtractor` — plus all 10 UI files structurally (see §4).

## 3. Regression evidence

- Standalone core gate: `tools/build-standalone.sh` on JDK 25 + kotlinc 2.5.0 —
  `SUMMARY passed=436 failed=0` (includes `QueryDispatcherTest`, DNS wire suite, restore
  planning, filter precedence, configuration validators).
- Exact-version check: the `QueryDispatcher` snippet compiles on kotlinc **2.0.21** (project
  version) before and after the rewrite, so this is a safe, behaviour-preserving change.
- Website: `npm --prefix tools run test:website` — `PASS website smoke: … unique IDs, anchors,
  runtime, demo, reduced motion, recovery`.
- UI structural compile (whole `com.adshield.pro` tree, dependency noise filtered): zero
  structural/syntax errors after the fixes.
- CI gates (`android-verification`, `core-verification`) run on push and are the authoritative
  build gate for the Android-only layers.

## 4. Diagnostics that looked scary but were dependency noise (kept for the next hunter)

Without the Android SDK, kotlinc cannot resolve `androidx.*`, Room, Hilt, WorkManager, Cronet,
OkHttp or `android.*`. After filtering unresolved-reference cascades, the residuals — each
traced to its cause so nobody re-investigates them:

- *"annotation is not applicable to target 'member property with backing field'"*
  (`@Inject` property injection in Application/Service/Receiver): the local `javax.inject`
  shim lacks the `FIELD` target that the real JSR-330 annotation has.
- *"annotation argument must be a compile-time constant"* (`Entities.kt`): Room `@Entity`
  annotation parameters, unresolvable without Room.
- *"operator '==' cannot be applied to 'BigInteger' and 'Int'"* (`AdShieldRepository.getInstalledApps`,
  `SystemOptimizerEngine.discoverInstalledGames`): `ApplicationInfo.flags` is unresolved, so the
  compiler falls back to `BigInteger.and`; in a real build `flags` is `Int` and the bitmask tests
  are correct.
- *"one type argument expected for 'class Result'"* (`GitHubUpdate.kt`): `CoroutineWorker.Result`
  falls back to `kotlin.Result` without WorkManager.
- *"suspend function can only be called from a coroutine"* (`V5Kit.v5Entrance`, `ActivityScreen`,
  `HomeScreen`): `LaunchedEffect`/`produceState` are unresolved, so their suspend lambdas are
  not recognised as suspend contexts.
- *"'when' expression must be exhaustive"* (`Theme.kt:132`): `DarkThemePreference` (3 values) is
  unresolvable from `UserPreferencesRepository.kt`; the `when` covers all three.
- *"return type mismatch: expected '???'"* (`FuturisticKit.kt:548`): `return@forEachIndexed`
  through `remember`-derived unknown type.
- Cronet `UrlRequest/UrlResponseInfo/CronetException` unresolved echoes (`CronetDohClient.kt`).

## 5. Deliberate non-fixes

- Battery profiles re-asserting `detailedDnsLogging` / auto-sync interval: the `BatteryMode`
  contract (`OptimizerModels.kt` `enableDetailedDiskLogs`, UI subtitles) documents this as
  intended behaviour of applying a profile, not a settings-surprise bug.
- The Switch showing "off" while the tunnel is STARTING (tap re-issues start): harmless because
  `startVpnService` is idempotent per generation and the label says "Connecting…"; changing the
  switch's semantic during a transient state would add complexity for no user gain.
- Rules "Save & Apply" accepts a blank pattern: the repository rejects it and the snackbar
  reports "Malformed domain rule" — the failure is surfaced, just not inline.

## 6. Release boundary

Not a publication approval. Device/emulator smoke testing remains mandatory (see
`docs/verification/DEVICE_SMOKE_TEST.md`); CI-signed artifacts are for testing only
(`docs/RELEASE_RUNBOOK.md`).
