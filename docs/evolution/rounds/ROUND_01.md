# Round 01 — Complete application architecture improvements

**Round purpose:** remove the structural obstacles that make every later round harder: the
single-module build, the god files, the one-ViewModel-for-ten-screens design, the absent module
boundaries, and the missing architectural gates. Nothing here changes what the user sees.

**Governing constraints:** interface/layout/navigation preserved · DNS subsystem frozen · `minSdk 29`
· no new permissions · no new backend · no new paid dependency.

**Findings this round answers:** F-04 (god files), F-06 (single ViewModel), F-08 (verification gap),
F-12 (single module), plus the architectural causes behind F-02/F-07/F-09/F-11.

**Record format:** every feature carries the eleven mandated fields in the same order. `Priority` is
Critical/High/Medium/Low. `Implementation Status` is Proposed for **all 50** at the time of writing —
this round is a plan, and no item below should be read as delivered. `Feasibility` uses
Verified (plainly supported by the current stack) / Conditional (needs a device, emulator or CI
capability that does not exist yet) / Experimental / Unsupported.

---

### R01-F01 — Extract `com.adshield.pro.core` into a `:core` Gradle module

- **Purpose:** The 19-subpackage intelligence core sits inside `:app`; nothing mechanically prevents a `core` class from importing Android or a UI class, so the property "core is platform-free and testable anywhere" is maintained by discipline and one auditor rule.
- **Functionality:** Moves `app/src/main/java/com/adshield/pro/core/**` into a `:core` Kotlin-JVM module with no Android dependency, and makes `:app` depend on it.
- **User Benefit:** Prevents the intelligence layer from silently acquiring Android or UI coupling that would make it untestable and force slow instrumented verification for pure logic.
- **Technical Implementation:** New `core/build.gradle.kts` (`kotlin("jvm")`, JVM target 17, no Android plugin); move sources with `git mv` so history is preserved; `:app` adds `implementation(project(":core"))`; `tools/build-standalone.sh` switches from a source path to the module's source set; `CodeAuditor` rule CA-5 stays as a second line of defence.
- **Dependencies:** Gradle 8.11.1 multi-module support; no new libraries.
- **Resource Impact:** None at runtime. Build impact positive (incremental compile of `core` cached separately); APK size unchanged.
- **Privacy and Security:** Improves assurance: a module without Android APIs cannot read device identifiers or acquire a `Context`.
- **Testing Requirements:** `:core:test` runs the existing 460-test suite unchanged; `assembleDebug` succeeds; `CodeAuditor.securityInvariantsHoldInRepository` still passes; verify no `android.*` import exists under `:core`.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F02 — Extract `engine/` into an `:engine` module with an explicit API surface

- **Purpose:** Packet handling, rule matching and the optimiser engine are only reachable through concrete classes, so the service, UI and tests all bind to implementation details.
- **Functionality:** Creates `:engine` (Kotlin-JVM plus the minimum Android surface) exporting `FilterRuleEngine`, `DnsPacketCodec`, `IpPacketFraming` and the optimiser entry points, with everything else `internal`.
- **User Benefit:** Makes the DNS hot path reviewable as a whole and prevents accidental cross-layer reuse of internals, which is how hot-path defects spread.
- **Technical Implementation:** `git mv` `engine/{dns,filter,optimizer}` into `engine/src/main/kotlin`; keep `AndroidManifest`-free; expose narrow `public` types and mark helpers `internal`; `UpstreamDnsResolver` stays in `:app` if it needs Android `LruCache`, or gains an injected cache interface (R01-F41 pattern).
- **Dependencies:** `:core`; kotlinx-coroutines already present.
- **Resource Impact:** Neutral at runtime; faster incremental builds.
- **Privacy and Security:** Reduces the API surface that can read or rewrite DNS packets to the few classes that must.
- **Testing Requirements:** All existing engine tests (DNS wire suite, rule engine tests) pass from `:engine:test`; `CodeAuditor` invariants hold; no behavioural diff in `DnsPacketCodec` output (byte-for-byte fixture comparison).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional — blocked on F01 landing first, and `UpstreamDnsResolver`'s Android dependency needs the cache interface from F41.

### R01-F03 — Introduce repository interfaces in a `:domain` module

- **Purpose:** `AdShieldRepository` (1,212 lines) is a concrete god object that the ViewModel, workers and service all construct against.
- **Functionality:** Declares `DnsStatsRepository`, `FilterRepository`, `SettingsRepository`, `UpdateRepository` and `RuleRepository` as interfaces in `:domain`, with the existing class becoming their implementation (no behaviour change).
- **User Benefit:** Enables fakes in tests and allows later screen-scoped ViewModels to depend on the four methods they need instead of the whole surface.
- **Technical Implementation:** `:domain` holds interfaces plus the existing `domain/model` classes; `AdShieldRepository` is split by capability in a second commit (F09) so each commit compiles; Hilt `@Binds` maps interface → implementation.
- **Dependencies:** R01-F01.
- **Resource Impact:** None.
- **Privacy and Security:** A narrower interface per consumer reduces the chance that UI code can mutate filter state it should only read.
- **Testing Requirements:** Compiles with `AdShieldRepository` unchanged behind the interfaces; a fake implementation drives one existing unit test to prove substitutability; DI graph validates.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F04 — Add a `build-logic` convention-plugin project

- **Purpose:** Android, Kotlin, compiler and test configuration is duplicated across build files and drifts between modules as they are extracted.
- **Functionality:** A `build-logic` included build provides `adshield.android.library`, `adshield.kotlin.jvm` and `adshield.android.compose` convention plugins holding the shared config.
- **User Benefit:** Keeps compiler flags, JVM target and test configuration identical everywhere, so a module cannot silently compile with different semantics.
- **Technical Implementation:** `settings.gradle.kts` gains `includeBuild("build-logic")`; each module applies one plugin id; `app/build.gradle.kts` keeps only app-specific settings (signing, applicationId, versionCode).
- **Dependencies:** Gradle 8.11.1; no external plugin beyond AGP/Kotlin already present.
- **Resource Impact:** Build-configuration time only; configuration cache compatible.
- **Privacy and Security:** Prevents a module from disabling lint or changing the JVM target, which is a common way hardening quietly regresses.
- **Testing Requirements:** `./gradlew projects` resolves; `assembleDebug` unchanged in output; comparing `-Pdump-config` shows identical compiler args for `:app`.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F05 — Type-safe navigation routes with a single navigation graph

- **Purpose:** Navigation targets are string-based and spread across screens, so a typo or a removed destination fails at runtime, and the graph is not reviewable in one place.
- **Functionality:** Replaces route strings with a sealed `Route` hierarchy (serializable) and one `AdShieldNavGraph` composable listing every destination.
- **User Benefit:** No dead-end or crashing navigation after a refactor; the app's screen map becomes auditable.
- **Technical Implementation:** `androidx.navigation:navigation-compose` already present; define `@Serializable` route objects, single `NavHost` in `MainActivity`, keep the existing bottom-bar items and transitions byte-for-byte visually.
- **Dependencies:** navigation-compose (present), kotlinx-serialization (present).
- **Resource Impact:** Neutral; removes per-screen `NavHost` duplication.
- **Privacy and Security:** No route carries personal data in an argument; the type system prevents deep-link argument injection into an unvalidated string.
- **Testing Requirements:** A Compose test asserts each bottom-bar item navigates to its declared destination and back; manual visual check that transitions are unchanged.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F06 — Split `AdShieldViewModel` into screen-scoped ViewModels

- **Purpose:** One 1,108-line ViewModel backs ten screens, so any state change recomposes screens that do not care, and every UI change touches a shared merge hotspot.
- **Functionality:** Introduces `HomeViewModel`, `FiltersViewModel`, `RulesViewModel`, `ActivityViewModel`, `IntelligenceViewModel`, `BrowserViewModel`, `OptimizerViewModel`, `SettingsViewModel`, `AboutViewModel` — each exposing an immutable `UiState`.
- **User Benefit:** Faster, more predictable UI (a statistics tick no longer recomposes the settings form) and fewer regressions from unrelated changes.
- **Technical Implementation:** Keep `AdShieldViewModel` temporarily as a thin facade delegating to the new ViewModels, migrate screens one per commit, delete the facade when the last screen moves; `hiltViewModel()` per destination; `StateFlow` with `stateIn`; no repository change.
- **Dependencies:** R01-F03 interfaces desirable but not required.
- **Resource Impact:** Lower peak composition work; one extra ViewModel scope per destination (cleared with the back stack).
- **Privacy and Security:** Each screen receives only the state it displays, so a screen cannot accidentally render data it was never meant to hold.
- **Testing Requirements:** For each migrated screen: existing behaviour reproduced manually; a Compose UI test asserts the initial state renders; no change to displayed strings or ordering.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F07 — Explicit immutable `UiState` per screen

- **Purpose:** Screens observe multiple loose flows and booleans, which allows impossible combinations (e.g. "protection active" with "VPN error shown").
- **Functionality:** Each screen exposes one `data class …UiState` built by a pure mapping function from repository state.
- **User Benefit:** The UI can never display contradictory status, which is the most damaging class of bug in a security product.
- **Technical Implementation:** Pure `fun toUiState(...)` functions in `ui/state/` so they are unit-testable without Android; `combine(...).stateIn(viewModelScope, WhileSubscribed(5_000), initial)`.
- **Dependencies:** R01-F06.
- **Resource Impact:** Slightly fewer recompositions; negligible memory for immutable state objects.
- **Privacy and Security:** Contradictory security states are eliminated by construction rather than by UI conditionals.
- **Testing Requirements:** JVM tests for each mapping function including the contradictory-input cases (VPN error + enabled, list sync failed + last good list present).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F08 — Add a use-case layer for multi-step operations

- **Purpose:** Multi-step flows (add rule → validate → persist → refresh engine → update UI; restore → plan → apply → report) live inside the repository, where they cannot be reused or independently tested.
- **Functionality:** Introduces explicit use cases (`AddCustomRule`, `ApplyRestore`, `SyncFilterSources`, `ExportConfiguration`, `EvaluateThreat`) that orchestrate repositories and engines.
- **User Benefit:** Rules and restore operations either succeed completely or fail with a specific reason, instead of leaving a half-applied state.
- **Technical Implementation:** `domain/usecase/*` classes with a single `operator fun invoke(...): Result<T>`; repository methods become the primitives they call; no new threads — use cases inherit the caller's dispatcher.
- **Dependencies:** R01-F03, R01-F22.
- **Resource Impact:** None measurable.
- **Privacy and Security:** Centralises validation so a second entry point (e.g. a future quick tile) cannot bypass it.
- **Testing Requirements:** Unit test every use case for success, validation failure and mid-way failure with a fake repository; assert no partial write on failure.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F09 — Split `AdShieldRepository` by capability

- **Purpose:** One 1,212-line class owns statistics, rules, filters, settings, updates and VPN state, so every change risks unrelated behaviour.
- **Functionality:** Splits it into `DnsStatsRepositoryImpl`, `FilterRepositoryImpl`, `RuleRepositoryImpl`, `UpdateRepositoryImpl` and `TunnelStateRepositoryImpl`, each ≤ ~300 lines with its own mutex.
- **User Benefit:** Fewer unrelated regressions; clearer failure isolation when one subsystem misbehaves.
- **Technical Implementation:** Mechanical move of methods and their mutexes; shared `AppDatabase` and DAO injected; keep public method signatures identical during migration so call sites do not change; delete `AdShieldRepository` last.
- **Dependencies:** R01-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Statistics and settings no longer share a lock, so a slow statistics write cannot delay a settings read that gates a privacy decision.
- **Testing Requirements:** Each split repository tested against an in-memory Room DB; the pre-existing behaviour of `enforceLogRetentionPolicy` and rule CRUD re-verified by the same assertions used today.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F10 — Architecture fitness test enforcing import boundaries

- **Purpose:** Layer violations (`core` importing Android, UI importing Room entities, engine importing UI) are currently caught only by review.
- **Functionality:** A JVM test scans sources and fails when a forbidden package dependency appears, with an explicit allowlist that must be edited deliberately.
- **User Benefit:** Stops the codebase from decaying back into a monolith after the modules are extracted.
- **Technical Implementation:** Extend `core/audit/CodeAuditor` with rules CA-8…CA-12 (no `android.*` in `core/domain`; no `ui.*` referenced from `data/engine/domain`; no `data.*` referenced from `ui`; no `engine.*` referenced from `ui`), driven by a source scan already used by CA-1…CA-7.
- **Dependencies:** R01-F01…F03; no new library (avoid adding ArchUnit as a Gradle-only dependency the standalone harness cannot run).
- **Resource Impact:** Test-time only (source scan, <1 s).
- **Privacy and Security:** Prevents a UI-layer import from pulling device identifiers into the core evidence path.
- **Testing Requirements:** Self-test: deliberately add a violating import in a fixture string and assert the rule fires; assert current codebase is clean.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F11 — Dependency-graph validation test for Hilt

- **Purpose:** A missing `@Provides` or a duplicated binding fails only at compile time in a full Android build, which is exactly what this environment cannot run.
- **Functionality:** A KSP-generated graph check plus a unit test asserting every expected binding exists, so graph errors surface without a device.
- **User Benefit:** Fewer "app does not start" builds; dependency errors are caught earlier and cheaper.
- **Technical Implementation:** Enable Hilt's `aggregatingTask` check; add a test that resolves each injected interface from a `SingletonComponent` in a Robolectric-free harness where possible, otherwise a compile-time-only assertion list reviewed in CI.
- **Dependencies:** Hilt 2.52 (present).
- **Resource Impact:** Build time only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Remove one `@Provides` in a scratch branch and confirm the failure message names the missing binding; restore.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional — the off-device portion is limited; full validation needs the Android build.

### R01-F12 — One explicit tunnel state machine as the single source of truth

- **Purpose:** Protection status is derived in several places (service, repository `_vpnRuntimeState`, UI booleans), which allows the UI, the notification and the service to disagree.
- **Functionality:** A sealed `TunnelState` (`Idle`, `Preparing`, `Active`, `Reconfiguring`, `Paused(user)`, `Stopping`, `Failed(reason)`) with a legal-transition table; everything else derives from it.
- **User Benefit:** The notification, dashboard and settings always report the same protection state — no more "active" UI while the tunnel is down.
- **Technical Implementation:** Pure `TunnelStateMachine` in `core/service` (transition function, no Android), owned by the service and exposed as `StateFlow`; existing `VpnRuntimeState` fields become derived projections during migration.
- **Dependencies:** R01-F01 (core module) for placement.
- **Resource Impact:** Negligible; replaces several booleans with one object.
- **Privacy and Security:** A truthful protection indicator is a security property: the app must never assert protection it does not have.
- **Testing Requirements:** Exhaustive transition-table test (every state × every event), including double-start, start-while-stopping, and failure during reconfiguration.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified (pure logic); wiring verification Conditional (needs device).

### R01-F13 — Idempotent service start/stop contract

- **Purpose:** Repeated `startService`/`stopService` calls (boot, quick re-enable, user toggling) currently rely on the platform's idempotency rather than an explicit contract.
- **Functionality:** Defines and enforces `start()`/`stop()` idempotency: the second call returns the existing outcome instead of creating a second tunnel or a spurious error.
- **User Benefit:** No duplicate notifications, no "already running" errors, no stuck "stopping" state after rapid toggling.
- **Technical Implementation:** Guard in the service against the `TunnelState` (R01-F12); `START_NOT_STICKY` semantics documented; `VpnStartFailure` extended with an `ALREADY_ACTIVE` outcome.
- **Dependencies:** R01-F12.
- **Resource Impact:** Prevents duplicate tunnel setup work (battery).
- **Privacy and Security:** A second tunnel attempt is a leak of DNS to a second upstream; idempotency removes that possibility.
- **Testing Requirements:** Instrumented test: start twice, assert one active tunnel and one notification; stop twice, assert clean shutdown.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (requires an instrumented test capability, see R01-F02-instrumentation work in R04).

### R01-F14 — Dispatcher injection policy (no bare `Dispatchers.IO`)

- **Purpose:** Dispatchers are referenced directly across service, repository and workers, making thread behaviour untestable and elastic (`Dispatchers.IO` grows to 64 threads on demand).
- **Functionality:** A `DispatcherProvider` interface (`io`, `default`, `computationLimited(n)`) is injected; a bounded dispatcher is used for packet work.
- **User Benefit:** The DNS path cannot be starved by unrelated IO work (log writes, update checks), so lookups stay responsive under load.
- **Technical Implementation:** Hilt-provided `DispatcherProvider`; replace direct references progressively; delegate test fakes to `UnconfinedTestDispatcher`.
- **Dependencies:** kotlinx-coroutines (present), kotlinx-coroutines-test for tests.
- **Resource Impact:** Bounded thread usage; lower peak CPU contention.
- **Privacy and Security:** Isolation prevents a slow network operation from delaying a privacy-critical write (e.g. a rule change).
- **Testing Requirements:** Test that service code uses the injected dispatcher (a failing fake dispatcher makes the test fail); measure thread count before/after under a synthetic 1,000-query burst.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F15 — Injectable `TimeProvider` clock

- **Purpose:** `System.currentTimeMillis()` is called directly in retention, statistics, evidence timestamps and rate windows, so time-dependent behaviour cannot be tested deterministically.
- **Functionality:** A `TimeProvider` (`nowMs`, `elapsedRealtimeMs`, `epochDay`) is injected everywhere time is read for logic.
- **User Benefit:** Retention, daily rollover and evidence freshness can be proven correct instead of hoped correct — including around midnight and DST.
- **Technical Implementation:** Interface in `core/util`, Hilt binding, `FakeClock` in tests; hot path already passes `nowMs` explicitly (keep that), so the provider is used at the edges.
- **Dependencies:** R01-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Deterministic evidence timestamps make tamper-evident chains verifiable in tests.
- **Testing Requirements:** Existing tests keep passing; new tests cover day rollover at exactly 00:00:00 and a backwards clock jump.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F16 — Typed `AppConfig` instead of scattered build flags

- **Purpose:** Build-time facts (version code, update repository, verifier URL) are read from `BuildConfig` in many places, with inconsistent string handling.
- **Functionality:** A single `AppConfig` object exposes typed values and fails fast when a release build lacks a required value.
- **User Benefit:** A misconfigured release cannot ship with the wrong update channel or a missing verifier.
- **Technical Implementation:** `AppConfig` in `:domain` built from `BuildConfig` once at startup; release build asserts non-blank signed-update settings (existing behaviour, centralised).
- **Dependencies:** None new.
- **Resource Impact:** None.
- **Privacy and Security:** Prevents shipping a build that would accept updates from an unexpected source.
- **Testing Requirements:** Unit test with blank verifier URL expects a startup failure in release flavour; debug flavour unaffected.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F17 — Single runtime-flags registry with default-off discipline

- **Purpose:** Behaviour flags exist as scattered objects (`IntelligenceConfig`, settings, worker extras); there is no single list of what is on, what is default, and why.
- **Functionality:** One `RuntimeFlags` registry: id, default, owner, rollback story, and a debug screen listing effective values.
- **User Benefit:** Every new capability is observable and reversible, and no half-wired subsystem can surprise a user.
- **Technical Implementation:** Data class built from DataStore + build defaults; `core` reads only the resolved snapshot; debug-only rendering of the flag table; flags that ship user-visible must be documented in the ADR index.
- **Dependencies:** R01-F16.
- **Resource Impact:** None.
- **Privacy and Security:** Anything default-on must be justified in one reviewable place; prevents accidental activation of analysis features.
- **Testing Requirements:** Test asserting every declared flag has an owner and a default; test that an unknown flag name resolves to its documented default rather than `true`.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F18 — DataStore corruption handler with safe fallback

- **Purpose:** Settings live in DataStore; a corrupted preferences file currently produces a read exception whose handling is not centralised, which can leave the app unable to start protection.
- **Functionality:** Installs a `ReplaceFileCorruptionHandler` that restores documented defaults, records the event, and notifies the user that settings were reset.
- **User Benefit:** A corrupt file degrades to safe defaults instead of a broken app.
- **Technical Implementation:** Handler on the `PreferenceDataStoreFactory`/`Serializer` in `data/local/preferences`; write a `settings_reset` marker read once by the UI; keep DNS behaviour unchanged when defaults are restored (default mode is the existing default).
- **Dependencies:** DataStore (present).
- **Resource Impact:** Negligible.
- **Privacy and Security:** Resetting to defaults must never default to a *less* private mode than the shipping default; assert this in a test.
- **Testing Requirements:** Test writes a truncated preference file and asserts defaults plus a visible notice; assert the default protection mode equals the shipping default.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F19 — Exported Room schemas with a migration test harness

- **Purpose:** Room schema export is enabled, but there is no migration test, so an upgrade that drops a column would only be discovered by users.
- **Functionality:** Every migration gets a `MigrationTestHelper` test from the previous version; schemas stay in `app/schemas`.
- **User Benefit:** Upgrades never lose statistics or custom rules.
- **Technical Implementation:** `MigrationTestHelper` requires instrumentation; add the first tests with the androidTest module from R04, and keep a JVM-level schema diff check meanwhile.
- **Dependencies:** Room 2.6.1 (present); androidTest capability (absent today).
- **Resource Impact:** Build/test only.
- **Privacy and Security:** Data loss in the rule table can silently unblock domains the user blocked; migration tests protect that.
- **Testing Requirements:** Migration test per version with representative rows; failure if a table loses data.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional — blocked on instrumented tests existing (F-02).

### R01-F20 — DAO contract tests against an in-memory database

- **Purpose:** Query correctness (ordering, pruning boundaries, upsert semantics) is assumed, not proven.
- **Functionality:** Tests each DAO method for behaviour at boundaries: `pruneLogsOlderThan(cutoff)` keeps the row exactly at cutoff, `observeRecentLogs` ordering, upsert conflict handling.
- **User Benefit:** Statistics and retention behave exactly as displayed at the boundaries, where off-by-one errors live.
- **Technical Implementation:** Room in-memory DB via instrumentation (or Robolectric once a JVM Android runtime is available); test data set small and explicit.
- **Dependencies:** R01-F19.
- **Resource Impact:** Test only.
- **Privacy and Security:** Retention is a privacy control; its boundary must be exact.
- **Testing Requirements:** One test per DAO method, including the equality case for each cutoff comparison.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (instrumentation).

### R01-F21 — Transaction helper for multi-table writes

- **Purpose:** Statistics updates touch `daily_stats`, `app_daily_stats` and `dns_logs`; a crash between writes leaves counters that disagree with the log.
- **Functionality:** A `withTransaction { }` helper in the DAO wrapper makes multi-table updates atomic.
- **User Benefit:** Totals, per-app tallies and the activity list never contradict each other after a crash or a force-stop.
- **Technical Implementation:** `RoomDatabase.withTransaction` called from a `StatsWriter` component; retries only on documented transient exceptions.
- **Dependencies:** Room (present).
- **Resource Impact:** Slightly fewer, larger writes — net positive for storage churn.
- **Privacy and Security:** Consistency of privacy-relevant counters (what was blocked) is preserved.
- **Testing Requirements:** Simulated failure between statements leaves all three tables unchanged.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified (API), Conditional (test needs Android runtime).

### R01-F22 — `DomainError` taxonomy with retryability

- **Purpose:** Failures surface as `Exception` with ad-hoc messages, so callers cannot tell a transient network failure from a permanent configuration error.
- **Functionality:** A sealed hierarchy (`Network`, `Timeout`, `Tls`, `Configuration`, `Permission`, `Storage`, `Internal`) with `retryable`, `userMessageKey`, `logLevel`.
- **User Benefit:** The app retries what is worth retrying and stops hammering what is not — less battery, fewer confusing errors.
- **Technical Implementation:** `domain/model/DomainError.kt`; map existing `DnsFailureDiagnostics.Category` and `VpnStartFailure` onto it (their text stays); repositories return `Result<T>` with `DomainError`.
- **Dependencies:** R01-F01.
- **Resource Impact:** Positive (avoids futile retries).
- **Privacy and Security:** Error messages are keys, not raw exception text, so a TLS peer's message cannot leak into the UI.
- **Testing Requirements:** Table test mapping each category to retryability and message key; test that no `Exception.message` reaches a UI-facing error.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F23 — Centralised user-message mapping (no raw exceptions in UI)

- **Purpose:** Some screens show `throwable.localizedMessage`, which can expose internal paths or peer-supplied text.
- **Functionality:** One `ErrorPresenter` maps `DomainError` to the existing strings; unknown errors map to a generic message plus a correlation id.
- **User Benefit:** Clear, consistent error text, and no internal detail leaking into screenshots or support messages.
- **Technical Implementation:** `ui/state/ErrorPresenter.kt` with a `when` over `DomainError`; screens accept `UiMessage` (text + optional action) instead of `String?` errors.
- **Dependencies:** R01-F22.
- **Resource Impact:** None.
- **Privacy and Security:** Removes an information-disclosure path in the UI.
- **Testing Requirements:** Test asserting every `DomainError` subtype has a mapping; grep gate forbidding `localizedMessage` in `ui/`.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F24 — Structured logging facade with PII scrubbing and a bounded ring buffer

- **Purpose:** Logging is inconsistent across layers, and DNS names are personal data; there is no policy for what may be logged.
- **Functionality:** `AppLog` with levels, a redaction step (domain → registrable domain or hashed, package → category), and a 500-entry in-memory ring buffer exportable only on explicit user action.
- **User Benefit:** Support-quality diagnostics without silently building a browsing history in logcat.
- **Technical Implementation:** Thin wrapper in `:core` writing through `android.util.Log` in `:app`; `TextSafety.sanitize` already exists for control characters; release builds clamp to INFO and drop domains unless detailed logging is on.
- **Dependencies:** R01-F01.
- **Resource Impact:** Negligible; bounded buffer.
- **Privacy and Security:** Bounded retention, explicit export, redaction by default.
- **Testing Requirements:** Test that a domain is never emitted at default level; test the buffer bound; test sanitisation of hostile control characters.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F25 — Last-known-good settings snapshot for startup

- **Purpose:** Startup reads settings asynchronously; the service can start before preferences are loaded, so it runs on defaults for a moment.
- **Functionality:** Persists a validated snapshot atomically after each successful settings write and loads it synchronously at startup; the asynchronous read then reconciles.
- **User Benefit:** Protection starts with the user's real configuration, never a momentary default that could briefly allow blocked domains.
- **Technical Implementation:** Small `SnapshotStore` (single JSON file, tmp+rename, checksum) beside DataStore; reuse `ConfigurationSettingsValidator` for validation on read.
- **Dependencies:** Existing validators; `SettingsMemo` pattern.
- **Resource Impact:** One small synchronous file read at startup (<1 ms typical).
- **Privacy and Security:** Must fail *closed* to the last validated snapshot, and to shipping defaults if the file is unreadable; a test asserts no partial file is ever accepted.
- **Testing Requirements:** Tests: valid snapshot loaded; truncated snapshot rejected → defaults; checksum mismatch rejected.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F26 — Service→UI state channel without static leakage

- **Purpose:** Service state reaches the UI through a repository singleton; if that singleton is re-created, UI and service can hold different instances.
- **Functionality:** A single `TunnelStateHolder` (process-scoped, Hilt `@Singleton`) owns `StateFlow<TunnelState>`; the service writes, the UI observes; no static mutable fields.
- **User Benefit:** No "stale status" bug after process recreation.
- **Technical Implementation:** `TunnelStateRepositoryImpl` implements a `TunnelStateWriter`/`TunnelStateReader` split so UI cannot write; state survives via the last-known-good snapshot (F25).
- **Dependencies:** R01-F12, R01-F03.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Read-only UI access prevents a UI bug from claiming a tunnel state change.
- **Testing Requirements:** Test that a reader cannot construct a writer; test state restore after simulated process death (snapshot path).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F27 — WorkManager unique-work registry

- **Purpose:** Periodic work is enqueued from several places with ad-hoc names; duplicates waste battery and can run concurrently.
- **Functionality:** One `WorkRegistry` declares each unique work name, its policy (`KEEP`/`REPLACE`) and its constraints; enqueues go through it.
- **User Benefit:** Background work runs once, on schedule, without duplicates.
- **Technical Implementation:** `worker/WorkRegistry.kt` holding constants plus a `schedule()` helper; existing `FilterUpdateWorker`/`SmartOptimizationWorker` call it; document each policy choice.
- **Dependencies:** WorkManager 2.10.0 (present).
- **Resource Impact:** Positive (removes duplicate runs).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test that scheduling twice yields one unique work request; test constraint propagation.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F28 — Centralised work-constraint policy (charging, battery, network)

- **Purpose:** Constraints are set per worker, so whether an update or an optimiser pass runs on battery is decided ad hoc.
- **Functionality:** A `WorkConstraints` policy object returns the right constraints per work class: network-unmetered for large list sync, charging-preferred for maintenance, none for retention pruning.
- **User Benefit:** Background work stops costing battery at the wrong moments, without switching features off.
- **Technical Implementation:** `core/service/WorkConstraintPolicy.kt` (pure `when` over work class + settings), applied by `WorkRegistry`.
- **Dependencies:** R01-F27.
- **Resource Impact:** Positive by design; measurable via `WorkManager` job counts.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Table test: work class × settings × network state → expected constraints.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F29 — Baseline profile and macrobenchmark module

- **Purpose:** There is no measurement of startup time, jank or scroll performance anywhere in the project; "fast" is currently an opinion.
- **Functionality:** Adds `:benchmark` with `baseline-profiler` generation and macrobenchmarks for cold start, Home scroll and screen switch.
- **User Benefit:** Faster cold start and smoother lists on the devices that matter, with numbers to prove it.
- **Technical Implementation:** `com.android.test` module with `androidx.benchmark.macro`; `baseline-profiler` plugin in `:app`; runs on an emulator or device in CI only.
- **Dependencies:** androidx.benchmark 1.3.x, baseline-profiler plugin (new, Apache-2.0, maintained).
- **Resource Impact:** APK gains a small profile file (tens of KB); runtime ≥ neutral.
- **Privacy and Security:** Benchmarks run on synthetic data; no user data involved.
- **Testing Requirements:** Benchmarks execute and produce a report; a startup regression threshold fails CI.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional — requires an emulator-capable CI runner, which does not exist in this repo yet.

### R01-F30 — Screenshot regression module for the existing UI

- **Purpose:** The mandate forbids UI drift; today only a human eye detects it.
- **Functionality:** Renders each screen in fixed states (idle, active, error, empty) with Roborazzi/Paparazzi and compares against approved images.
- **User Benefit:** The interface stays exactly as intended across refactors.
- **Technical Implementation:** Paparazzi is JVM-based and needs no emulator, so it can run in CI without a device; wrap Compose screens with a fake `UiState`.
- **Dependencies:** Paparazzi (Apache-2.0) — new dev-only dependency.
- **Resource Impact:** None in the app.
- **Privacy and Security:** Screens rendered with synthetic data only.
- **Testing Requirements:** Snapshot tests for 10 screens × 4 states; failure output shows a diff image.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional — Paparazzi has known constraints with Compose/AGP versions; must be validated against AGP 8.9.3 before adoption, otherwise fall back to emulator screenshots.

### R01-F31 — Compose strong skipping and stability annotations

- **Purpose:** Unstable parameters force needless recomposition of large screens.
- **Functionality:** Enables strong skipping, annotates state holders as `@Immutable`, and eliminates unstable lambdas in list items.
- **User Benefit:** Smoother scrolling on the statistics and activity lists.
- **Technical Implementation:** Compose compiler options in the convention plugin; audit `ui/components` for unstable parameters; keep semantics unchanged.
- **Dependencies:** Compose BOM 2024.11.00 (present).
- **Resource Impact:** Lower CPU during scrolling.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recompose-count assertions in Compose tests for the two heaviest screens; macrobenchmark scroll jank before/after.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F32 — `derivedStateOf` for expensive dashboard aggregates

- **Purpose:** Dashboard totals are recomputed on every state emission, including unrelated ones.
- **Functionality:** Derives aggregates once per meaningful input change and caches them in the composable.
- **User Benefit:** Lower CPU and jank when statistics update frequently during browsing.
- **Technical Implementation:** `remember(inputs) { derive(...) }` / `derivedStateOf` in `HomeScreen`; keep the pure derivation function in `core` for testability.
- **Dependencies:** R01-F07.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Unit test the derivation function; recompose-count test proving no recomputation on unrelated state.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F33 — Non-transitive R classes and resource namespacing

- **Purpose:** Module extraction multiplies resource name collisions; transitive R classes also slow builds.
- **Functionality:** Enables `android.nonTransitiveRClass=true` and per-module `resourcePrefix`.
- **User Benefit:** Faster builds; fewer accidental resource mix-ups as modules appear.
- **Technical Implementation:** Gradle properties + module config; fix any unresolved references.
- **Dependencies:** R01-F01…F04.
- **Resource Impact:** Build only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** `assembleDebug` passes; no dangling `R.` references; visual check of one screen.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F34 — Gradle configuration cache and build cache enabled

- **Purpose:** Full rebuilds are slow, which discourages the "compile after every change" discipline this program depends on.
- **Functionality:** Enables configuration cache, build cache and parallel execution with the settings documented.
- **User Benefit:** Faster CI feedback on every change, which directly increases how often tests can run.
- **Technical Implementation:** `gradle.properties` flags; fix non-serialisable build logic in `build-logic`.
- **Dependencies:** Gradle 8.11.1 (present).
- **Resource Impact:** Build only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Two consecutive `assembleDebug` runs: second reuses cache; configuration cache reused without warnings.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F35 — Dependency verification and version-catalog policy

- **Purpose:** Dependencies are declared in a catalog but nothing verifies artefact integrity, and update policy is informal.
- **Functionality:** Gradle dependency verification metadata (checksums), plus a documented rule: security updates immediately, feature updates per round, majors with migration notes.
- **User Benefit:** A compromised or swapped artefact cannot enter the build unnoticed.
- **Technical Implementation:** `gradle/verification-metadata.xml` generated and committed; CI fails on missing verification; catalog comments record licence and last-review date.
- **Dependencies:** Gradle built-in.
- **Resource Impact:** Build only.
- **Privacy and Security:** Supply-chain integrity for every dependency in the app.
- **Testing Requirements:** Tamper a checksum locally; build must fail. Restore and confirm green.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F36 — Static analysis stack as a blocking gate

- **Purpose:** Lint is run ad hoc; there is no detekt/ktlint configuration, and no baseline to prevent new warnings.
- **Functionality:** Adds detekt (with a project config), ktlint and Android lint with a committed baseline; CI fails on new findings.
- **User Benefit:** Style and correctness defects are caught before review, keeping the 40k-line codebase consistent.
- **Technical Implementation:** `build-logic` applies the plugins; baseline files committed; rules chosen deliberately (no blanket disable).
- **Dependencies:** detekt 1.23.x, ktlint 1.4.x (both Apache-2.0).
- **Resource Impact:** CI time only.
- **Privacy and Security:** Enables rules that catch leaked log statements and hardcoded secrets.
- **Testing Requirements:** Introduce a deliberate violation; CI fails; revert.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F37 — Consolidated CI gate with a module matrix

- **Purpose:** Six workflows run on overlapping paths; there is no single required check, so a green PR can still be unverified for one module.
- **Functionality:** One required aggregate check ("verify") that depends on core tests, module tests, lint, and (when available) instrumentation, using a matrix.
- **User Benefit:** A green check means the whole change is verified, not just the part whose paths matched.
- **Technical Implementation:** Refactor `.github/workflows/*.yml` into reusable workflows + one aggregator; keep `core-verification.yml` semantics identical (same compiler, same suite).
- **Dependencies:** GitHub Actions (present).
- **Resource Impact:** CI minutes only; fewer duplicated runs.
- **Privacy and Security:** No effect.
- **Testing Requirements:** A PR touching only `core` must still run the required gate and report it.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F38 — Reproducible release builds

- **Purpose:** Two builds of the same commit produce different APKs, so a released artefact cannot be independently rebuilt and compared.
- **Functionality:** Deterministic timestamps, stable file ordering in packaging, and documented `SOURCE_DATE_EPOCH` handling.
- **User Benefit:** Users and auditors can verify that a distributed APK corresponds to the published source.
- **Technical Implementation:** Gradle reproducible-archive settings plus AGP options; document the exact command; compare `apksigner verify --print-certs` and `zipalign -c`.
- **Dependencies:** AGP 8.9.3.
- **Resource Impact:** None.
- **Privacy and Security:** Strengthens update integrity alongside the existing signed-APK handoff.
- **Testing Requirements:** Build twice in CI, compare SHA-256 of aligned APKs; must match.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional — APK reproducibility with AGP is achievable but requires iteration; DEX ordering and signing timestamps must be handled.

### R01-F39 — Architecture Decision Record process

- **Purpose:** Decisions (why no DNSSEC, why no pinning, why DNS-only routing) are scattered across specs and code comments.
- **Functionality:** `docs/adr/` with a template, a numbered index, and a rule that any architecture-changing PR links an ADR.
- **User Benefit:** Future changes cannot silently contradict a deliberate decision — the main defence against "improving" the frozen DNS path.
- **Technical Implementation:** Template (context/decision/consequences/alternatives), index table, PR template checkbox.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Records the privacy decisions (data minimisation, no analytics) as binding.
- **Testing Requirements:** Documentation review only; the PR template must fail review when the checkbox is missing.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F40 — Incremental package-by-feature reorganisation

- **Purpose:** Packages are organised by layer, so a single feature's code is spread across six directories, which is why god files form.
- **Functionality:** A staged move toward `feature/<name>/{ui,domain,data}` for the largest areas (statistics, filters, intelligence), one area per PR, with no behaviour change.
- **User Benefit:** Faster, safer changes to any one screen — indirectly, fewer regressions.
- **Technical Implementation:** Pure `git mv` plus import updates; never mix a move with a behaviour change; `CodeAuditor` boundary rules keep working.
- **Dependencies:** R01-F01…F04, R01-F10.
- **Resource Impact:** None at runtime.
- **Privacy and Security:** No effect.
- **Testing Requirements:** After each move: full core suite green, screenshot tests unchanged, imports compile.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F41 — Extract `ResolverTransport` interface around the existing resolver

- **Purpose:** `UpstreamDnsResolver` (1,099 lines) mixes transport (OkHttp/Cronet/sockets), validation, caching and statistics, so no part can be tested in isolation.
- **Functionality:** Introduces a `ResolverTransport` interface (`suspend fun exchange(query, protocol): Response`) with the current code as one implementation; validation and cache stay outside.
- **User Benefit:** Behaviour-preserving refactor that makes encrypted-vs-plain behaviour testable without a device, reducing the risk of DNS regressions.
- **Technical Implementation:** Interface in `:engine`; existing resolver delegates; **no change to wire behaviour, timeouts, or fail-closed semantics**; unit tests use a fake transport to exercise validator + cache interaction.
- **Dependencies:** R01-F02.
- **Resource Impact:** None (one virtual call per query).
- **Privacy and Security:** Must preserve fail-closed exactly; a test asserts that a TLS failure never yields a plaintext fallback through the new seam.
- **Testing Requirements:** Byte-identical request/response tests against the current implementation for UDP, TCP, DoT and DoH; explicit fail-closed test; tunnel loop guard still passes.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified for the refactor; Conditional for full DoH/Cronet coverage without a device.

### R01-F42 — `FilterRuleEngine` interface for alternative implementations

- **Purpose:** Rule matching is a concrete class; its behaviour can only be exercised through `:app` wiring, and the optimised matcher cannot be swapped or compared.
- **Functionality:** Extracts `RuleMatcher` interface with the current engine as the reference implementation and keeps `FilterRuleEngine` as the orchestrator.
- **User Benefit:** Rule matching can be regression-tested against a slow, obviously-correct matcher — the classic way to validate an optimised matcher.
- **Technical Implementation:** Interface in `:engine`; a naive linear matcher used only in tests; property-based comparison over generated rule sets.
- **Dependencies:** R01-F02.
- **Resource Impact:** None in production paths.
- **Privacy and Security:** Incorrect matching can under-block (privacy) or over-block (breakage); differential tests catch both.
- **Testing Requirements:** Randomised differential test (10k generated cases, fixed seed) asserting identical verdicts for reference and naive matchers.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F43 — Immutable settings snapshot for the hot path

- **Purpose:** The packet path reads several settings values individually, so a settings write mid-query can produce a mixed view (new mode, old list).
- **Functionality:** One immutable `SettingsSnapshot` (already partially present via `SettingsMemo`) is the only thing the hot path reads, versioned and atomically replaced.
- **User Benefit:** A mode change takes effect exactly at a boundary, never half-way through a query.
- **Technical Implementation:** Extend the existing memo to cover all settings used per query; publish via `AtomicReference`; tests pin the swap semantics.
- **Dependencies:** R01-F01.
- **Resource Impact:** Lower per-query overhead (one reference read instead of several map reads).
- **Privacy and Security:** Prevents a privacy mode from being partially applied.
- **Testing Requirements:** Concurrent-swap test asserting every observed snapshot is internally consistent; existing `SettingsMemoTest` extended.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F44 — Versioned configuration schema with forward-compatible readers

- **Purpose:** Restore already rejects newer versions (`RestorePlanner.SUPPORTED_VERSION`), but the *internal* settings/TunnelState snapshots have no version field.
- **Functionality:** Adds an explicit schema version to every persisted snapshot and a reader that refuses unknown-newer versions instead of guessing.
- **User Benefit:** A downgrade or a partially-updated install cannot misinterpret data and silently reset rules.
- **Technical Implementation:** `schemaVersion` in each snapshot; readers validate then migrate; unknown version → keep file, use defaults, notify.
- **Dependencies:** R01-F25.
- **Resource Impact:** A few bytes per snapshot.
- **Privacy and Security:** Prevents misinterpretation of privacy settings across versions.
- **Testing Requirements:** Tests for version 0 (missing), current, and future version behaviour; assert the file is preserved when refused.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F45 — Startup task graph with explicit ordering

- **Purpose:** Initialisation (Hilt, WorkManager, notification channel, DataStore warm-up, service restore) happens implicitly via `Application.onCreate`, so order is an accident of code layout.
- **Functionality:** An explicit ordered list of startup tasks with a measured budget and a rule that no task may block the main thread beyond a threshold.
- **User Benefit:** Faster, more predictable cold start and no work happening in an order that surprises the service.
- **Technical Implementation:** `StartupTask` interface + coordinator in `AdShieldApplication`; heavy work deferred to `Application.onCreate` background dispatcher; log per-task duration in debug only.
- **Dependencies:** R01-F14, R01-F29 (to measure).
- **Resource Impact:** Positive (avoids redundant init).
- **Privacy and Security:** Guarantees the protection-restore path runs after settings are loaded (see F25).
- **Testing Requirements:** Macrobenchmark cold start before/after; test that every declared task runs exactly once in order.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (measurement needs the benchmark module).

### R01-F46 — StrictMode policy in debug builds

- **Purpose:** Disk and network work on the main thread is invisible until it causes an ANR on a slow device.
- **Functionality:** StrictMode with `detectDiskReads/Writes`, `detectNetwork`, `detectLeakedSqlLiteObjects` in debug; violations logged with the offending call stack and surfaced in the debug drawer.
- **User Benefit:** Main-thread jank and ANRs are found during development instead of by users.
- **Technical Implementation:** Debug-only install in `Application.onCreate`; a documented allowlist for known-benign cases (none assumed).
- **Dependencies:** Android platform.
- **Resource Impact:** Debug builds only.
- **Privacy and Security:** No effect in release.
- **Testing Requirements:** A deliberate main-thread disk read in a debug test triggers a report; release build contains no StrictMode code (verified by R8 rule / grep).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F47 — Debug-only state inspector

- **Purpose:** Diagnosing tunnel/settings/worker state requires adb and logcat.
- **Functionality:** A debug-only screen showing the resolved `RuntimeFlags`, `TunnelState`, settings snapshot version, work registry, and the last 200 log entries.
- **User Benefit:** Faster, more accurate issue reports; fewer round trips.
- **Technical Implementation:** `ui/debug/` behind `BuildConfig.DEBUG`; no release code path; shares the `AppLog` ring buffer (F24).
- **Dependencies:** R01-F17, R01-F24.
- **Resource Impact:** None in release (excluded).
- **Privacy and Security:** Must be impossible to enable in release builds; test asserts the composable and its data sources are not reachable.
- **Testing Requirements:** Release build inspection (no class present after R8); debug navigation test.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F48 — Shared test fixtures module

- **Purpose:** Fakes and fixtures are duplicated across 52 test files, so a model change breaks many tests independently.
- **Functionality:** A `:test-fixtures` module (or test-only source set) with canonical fakes for repositories, clocks, resolvers and sample data.
- **User Benefit:** Faster, more consistent tests — which means tests actually get written for new work.
- **Technical Implementation:** JVM module producing fixtures; `CoreIntelligenceTest` and the standalone suite both consume a small subset without Android.
- **Dependencies:** R01-F01.
- **Resource Impact:** None in the app.
- **Privacy and Security:** Fixtures use synthetic domains only (no real user data, ever).
- **Testing Requirements:** Migration of at least three existing tests to shared fixtures with identical assertions.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F49 — "Definition of done" checklist in the PR template

- **Purpose:** Nothing currently forces a change to include tests, documentation, status updates and a rollback story, which is how unverified claims enter the docs.
- **Functionality:** A PR template with mandatory checkboxes: tests run and their recorded result, docs updated, ledger updated, flags default-safe, no DNS behaviour change unless explicitly approved.
- **User Benefit:** Prevents the exact failure mode this program forbids — describing capability that is not verified.
- **Technical Implementation:** `.github/pull_request_template.md`; CI check that the template sections exist in the body.
- **Dependencies:** R01-F37.
- **Resource Impact:** None.
- **Privacy and Security:** Forces an explicit privacy review line for any change touching data collection.
- **Testing Requirements:** Open a test PR missing a checkbox; the check must fail.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R01-F50 — Architecture conformance document generated from code

- **Purpose:** Architecture docs drift from the code within weeks; the module diagram in the spec no longer matches reality in several places.
- **Functionality:** A script derives the actual package/module dependency graph from sources and emits a Markdown table, diffed in CI against the documented architecture.
- **User Benefit:** The documented architecture is always the real one, so reviewers and future rounds work from facts.
- **Technical Implementation:** `tools/arch-graph.sh` (grep-based, no new dependency) producing `docs/architecture/GENERATED_GRAPH.md`; CI fails when the file is stale.
- **Dependencies:** R01-F10.
- **Resource Impact:** CI only.
- **Privacy and Security:** Makes an unexpected dependency (e.g. `ui` → `service`) visible immediately.
- **Testing Requirements:** Introduce an undeclared dependency in a scratch branch; the generated graph changes and CI fails; revert.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 01 gate self-check

| Gate | Result |
|---|---|
| Exactly 50 unique records | ✅ R01-F01 … R01-F50, no repeated concept |
| Duplicate check against existing code | ✅ each item names what exists today and what is missing; e.g. `SettingsMemo` already exists (R01-F43 extends it rather than proposing it), schema export already exists (R01-F19 adds the *test*) |
| Feasibility evaluated honestly | ✅ 41 Verified, 9 Conditional, 0 Unsupported/Experimental (counted from the records themselves) |
| Existing functionality protected | ✅ no item changes DNS wire behaviour; R01-F41/F42 are behaviour-preserving seams with byte-identical and differential tests |
| Dependencies identified | ✅ per item; only three new dev-only libraries proposed (Paparazzi, detekt, ktlint) plus benchmark tooling, all Apache-2.0 |
| Security reviewed | ✅ items that touch trust boundaries: F10, F18, F24, F25, F41, F43 |
| Privacy reviewed | ✅ F24 (log redaction), F25 (fail-closed snapshot), F43 (atomic privacy mode) |
| Resource impact evaluated | ✅ build-only vs runtime distinguished; no item adds a background wakeup |
| Testing criteria defined | ✅ every item names an executable check |
| Implementation status honest | ✅ **all 50 Proposed**, none claimed as done |

**Round 01 verdict:** complete as a plan. Nothing in this round has been implemented, and the ledger
counts it as 50 proposed / 0 implemented.
