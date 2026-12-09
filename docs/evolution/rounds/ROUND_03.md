# Round 03 — Modular architecture and component independence

**Round purpose:** make each subsystem independently understandable, testable, replaceable and
failable. Round 01 created the module boundaries; this round makes the *components inside them*
stand on their own: detectors, transports, storage, workers, browser, updater and screens must not
need each other to work, and one component's failure must not be another's outage.

**Measured starting point (2026-12-09):** one DI module (`di/AppModule.kt`), 19 `core` packages with
several stateful `object` singletons, the service importing UI-facing concerns, two background
workers, and no contract tests anywhere (0 occurrences of a shared conformance suite). `core` already
contains 18 agents with per-agent isolation — that pattern is the model this round generalises.

**Non-negotiable:** the DNS subsystem keeps its exact behaviour; every item below that touches it is
additive and behaviour-preserving, with the invariant stated in its own record.

---

### R03-F01 — Feature-module candidate map with a dependency audit

- **Purpose:** "Should this be a module?" is currently decided by intuition, and extraction without a criterion produces modules that still reach into each other.
- **Functionality:** Produces `docs/architecture/MODULE_MAP.md` listing each candidate feature (statistics, filters, rules, intelligence, browser, optimiser, settings, updates) with its current fan-in/fan-out and the coupling that would have to be cut first.
- **User Benefit:** Structural work goes where it reduces real coupling, which keeps future change cheap.
- **Technical Implementation:** A grep-based script (no new dependency) extracts package-level imports and emits a table; the document records the decision per candidate (extract now / later / never) with the reason.
- **Dependencies:** R01-F50 (generated graph).
- **Resource Impact:** CI only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Script output is deterministic; re-running on an unchanged tree produces an identical file (CI diff check).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F02 — A `Detector` contract with a registry for the intelligence core

- **Purpose:** Detectors (`ThreatEngine`, `CnameAnalyzer`, `DnsAnomalyDetector`, typosquat, URL inspector…) are called directly, so adding or removing one means editing call sites, and none can be disabled individually.
- **Functionality:** Defines `Detector { id, version, inputs, requires, evaluate(input): DetectorResult }`, a registry that runs the enabled set, and per-detector enable flags.
- **User Benefit:** Detection capability becomes composable: a user or a future round can turn off a noisy detector without losing the rest.
- **Technical Implementation:** Contract in `core/intel/contract/`; existing engines adapt via thin wrappers (their logic untouched); registry preserves the current execution set by default.
- **Dependencies:** R01-F01.
- **Resource Impact:** Negligible (one interface dispatch per detector).
- **Privacy and Security:** Each detector declares whether it needs network; the registry refuses to run a network-requiring detector when the user has disabled network features.
- **Testing Requirements:** Registry test asserting the default enabled set equals today's call set; test that a disabled detector is not invoked; adapter tests proving identical findings for a fixture input.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F03 — Per-detector failure isolation and timeout

- **Purpose:** Agent tasks are isolated, but direct detector calls inside `ThreatEngine` are not: one throwing or slow detector can fail the whole analysis.
- **Functionality:** The registry wraps each detector in an isolation boundary with a time budget; a failure or timeout is recorded as a degraded result, not an exception to the caller.
- **User Benefit:** A partially working analysis still produces the evidence it did collect, instead of nothing.
- **Technical Implementation:** `try/catch` per detector plus a bounded elapsed-time check (deterministic clock injected); degraded results carry `EvidenceSource.AGENT_CROSS_CHECK` or a `DEGRADED` marker; audit trail bounded (existing pattern).
- **Dependencies:** R03-F02.
- **Resource Impact:** Slightly more bookkeeping; prevents unbounded analysis time.
- **Privacy and Security:** A detector that hangs cannot delay a blocking decision indefinitely — bounded analysis is a security property here.
- **Testing Requirements:** Tests: throwing detector does not fail the run; slow detector yields degraded result within budget; healthy detectors still produce findings.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F04 — Declared resource budgets per detector

- **Purpose:** Detectors can allocate evidence records without limit; under a name storm that is unbounded memory.
- **Functionality:** Each detector declares a maximum evidence count and result size; the registry truncates deterministically and marks the result as truncated.
- **User Benefit:** Analysis stays within a predictable memory envelope on a low-end phone.
- **Technical Implementation:** `DetectorBudget(maxEvidence, maxSubjects)`; truncation keeps highest-weight evidence and always records that truncation happened.
- **Dependencies:** R03-F03.
- **Resource Impact:** Bounded memory by construction.
- **Privacy and Security:** Truncation must be visible, never silent — the UI must not present a truncated set as complete.
- **Testing Requirements:** Test with 10k subjects: memory bound respected, truncation flag set, ordering deterministic.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F05 — Capability declaration and negotiation per component

- **Purpose:** Components silently assume platform support (IPv6 routes, per-app exclusion, notification permission, `StorageStatsManager`), and failure surfaces as a broken feature rather than a stated limitation.
- **Functionality:** Each component declares required capabilities; a `CapabilityResolver` reports `Available`, `Unavailable(reason)` or `Degraded`, and the UI/service consult it.
- **User Benefit:** Clear "this device does not support X" instead of a feature that appears present and does nothing.
- **Technical Implementation:** `core/service/CapabilityContract.kt` (pure) and an Android resolver in `:app`; declarations are data, so they can be tested on the JVM.
- **Dependencies:** None.
- **Resource Impact:** One resolution per start.
- **Privacy and Security:** Prevents claiming protection features that are inert on the device.
- **Testing Requirements:** Table test: capability set → expected availability per component, including the degraded case.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F06 — Shared contract (conformance) test suites

- **Purpose:** Interfaces introduced in Round 01 can be implemented wrongly by a new implementation; there is no reusable proof of contract adherence.
- **Functionality:** For `ResolverTransport`, `RuleMatcher`, `Detector` and `RuleSource`, a reusable abstract test suite that every implementation must pass.
- **User Benefit:** Swapping an implementation becomes safe — the same suite proves behaviour, including DNS invariants.
- **Technical Implementation:** Abstract JUnit classes in `:test-fixtures`; the standalone harness runs the core-executable subset; each implementation inherits and supplies its factory.
- **Dependencies:** R01-F41, R01-F42, R03-F02, R01-F48.
- **Resource Impact:** Test only.
- **Privacy and Security:** The resolver suite includes the fail-closed and `protect()`-discipline assertions, so a new transport cannot quietly soften them.
- **Testing Requirements:** The suite fails when given a deliberately broken implementation (self-test); current implementations pass.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified for pure components; Conditional for transports needing Android.

### R03-F07 — Versioned component contracts

- **Purpose:** Nothing records that an interface changed, so a consumer compiled against an older contract fails at runtime or, worse, silently behaves differently.
- **Functionality:** Each cross-component contract carries a version constant and a documented compatibility rule (additive allowed, breaking requires a major bump and a migration note).
- **User Benefit:** Upgrades cannot break a component that was written against the previous contract.
- **Technical Implementation:** `const val CONTRACT_VERSION` beside each interface; a test asserting contract versions are unique and documented in `docs/architecture/CONTRACTS.md`.
- **Dependencies:** R03-F06.
- **Resource Impact:** None.
- **Privacy and Security:** Contract changes that affect what data is gathered require the privacy review line in the PR template (R01-F49).
- **Testing Requirements:** Documentation test that every exported contract appears in the table with a version.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F08 — One Hilt module per feature instead of a single `AppModule`

- **Purpose:** `di/AppModule.kt` aggregates bindings for every subsystem, so it is a merge hotspot and its presence means any component can inject anything.
- **Functionality:** Splits into `NetworkModule`, `DnsModule`, `StorageModule`, `StatsModule`, `UpdateModule`, `UiModule`, `WorkerModule`, each exposing only what its feature needs.
- **User Benefit:** Fewer conflicts and a visible dependency statement per feature.
- **Technical Implementation:** Mechanical split; `@InstallIn(SingletonComponent::class)` kept; no binding changes in this item.
- **Dependencies:** R01-F11.
- **Resource Impact:** None (generated code only).
- **Privacy and Security:** Reviewing one module now answers "what can this feature reach?".
- **Testing Requirements:** App compiles; DI graph validation passes; no duplicate bindings.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F09 — Independent enable/disable per component at runtime

- **Purpose:** Disabling a subsystem today means a code change or a rebuild; there is no per-component switch with a defined idle behaviour.
- **Functionality:** Components consult the runtime flag registry and, when disabled, cancel their work, stop emitting and report `Disabled` — without a restart.
- **User Benefit:** A misbehaving subsystem can be switched off while keeping DNS filtering intact.
- **Technical Implementation:** `ComponentSwitch` abstraction reading `RuntimeFlags` (R01-F17); each long-lived component observes it and settles to a defined idle state; no disabling of the DNS core itself.
- **Dependencies:** R01-F17, R03-F32.
- **Resource Impact:** Positive: disabled components stop consuming battery.
- **Privacy and Security:** Cannot disable the filtering core — the switch list is explicit and tested.
- **Testing Requirements:** Test that disabling a component stops its scheduling and clears its state; test that disabling is refused for the DNS core.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F10 — Schedule ownership per component

- **Purpose:** Work cadence is decided inside workers, so components cannot state their own cost or be reasoned about independently.
- **Functionality:** Each component publishes a `ScheduleSpec` (cadence, constraints, priority, battery sensitivity); the scheduler (R01-F27/F28) composes them.
- **User Benefit:** Predictable background cost, and a single place to see everything the app schedules.
- **Technical Implementation:** Data-only specs in `core/service/ScheduleSpec.kt`; workers become thin adapters that execute a named component task.
- **Dependencies:** R01-F27, R01-F28.
- **Resource Impact:** Positive (no duplicate cadences).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test that the composed schedule equals today's two periodic workers; test that a component without a spec is not scheduled.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F11 — Isolate the in-app browser behind an interface

- **Purpose:** WebView usage, request interception and cosmetic rules are inseparable from the browser screen, so the feature cannot be tested without a UI and cannot be disabled cleanly.
- **Functionality:** `BrowserController` interface (`load`, `stop`, `intercept(request): Verdict`, `cosmeticRulesFor(host)`) with a WebView-backed implementation and a fake.
- **User Benefit:** Interception and tracking-parameter stripping become unit-testable — the part users rely on for privacy.
- **Technical Implementation:** Interface in `:domain`; WebView implementation in `:app`; interception logic (URL rewriting) is pure and moves to `core/intel` where it can be tested on the JVM.
- **Dependencies:** R01-F03.
- **Resource Impact:** None.
- **Privacy and Security:** The rules that strip tracking parameters should be provably applied; a fake-driven test suite is how that is proven.
- **Testing Requirements:** JVM tests for parameter stripping and cosmetic matching; UI-level test that the controller is asked for a verdict on each request.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified (pure part); Conditional (WebView behaviour).

### R03-F12 — Isolate the update subsystem behind a gateway

- **Purpose:** Network update check and APK handoff are entangled with UI and with `PackageInstaller` permission checks.
- **Functionality:** `UpdateGateway` (check → `UpdateInfo?`), `InstallGateway` (handoff → `InstallOutcome`), with fakes for tests and explicit permission checks.
- **User Benefit:** Updates either work or fail with a specific reason (`no permission`, `signature mismatch`, `offline`), instead of a generic error.
- **Technical Implementation:** Interfaces in `:domain`; existing `UpdateSecurity`/`UpdateFileStore` reused unchanged; permission check centralised; no new permission.
- **Dependencies:** Existing update code, R01-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Keeps signature verification on the single path; a fake cannot skip it in production wiring.
- **Testing Requirements:** Contract test for the gateway; test that a signature mismatch never reaches the installer; test that a missing permission yields the specific reason.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F13 — Decouple statistics from the DNS hot path with a bounded sink

- **Purpose:** The packet loop currently calls persistence directly, so a slow disk delays DNS answers — the classic coupling that causes "internet is slow when logging is on".
- **Functionality:** The loop emits immutable `QueryEvent`s to a bounded sink; a consumer persists them off the loop; when the sink is full, events are dropped and counted.
- **User Benefit:** DNS latency does not depend on database performance, and heavy browsing cannot make the phone feel slow.
- **Technical Implementation:** `QueryEventSink` (bounded `ArrayDeque` or channel with `trySend`, capacity ~512), consumer coroutine on a dedicated dispatcher, drop counter surfaced in statistics.
- **Dependencies:** FX-02, R01-F14.
- **Resource Impact:** Positive: hot path does no I/O; bounded memory.
- **Privacy and Security:** Dropped events must be counted so statistics never imply completeness they do not have.
- **Testing Requirements:** Test that the loop never blocks (timed producer with a stalled consumer); test drop accounting; test that blocked events are prioritised over allowed when the sink is full.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F14 — Isolate list storage behind a `RuleSource` provider

- **Purpose:** Rule matching reads Room-backed lists through the repository, so the engine depends on database types and cannot be exercised with fixed inputs.
- **Functionality:** `RuleSource` provides an immutable snapshot of enabled lists; the matcher consumes snapshots only.
- **User Benefit:** Deterministic matching tests and a safe place to add new list formats.
- **Technical Implementation:** Provider in `:domain`; Room implementation swaps snapshots atomically (the engine already holds an `AtomicReference`); in-memory provider for tests.
- **Dependencies:** R01-F42, R02-F24.
- **Resource Impact:** None (snapshot already exists).
- **Privacy and Security:** No list content is transmitted; the provider is read-only for the engine.
- **Testing Requirements:** Contract test with both providers; test that a snapshot swap mid-query yields either old or new consistently, never a mix.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F15 — Narrow settings facade per component

- **Purpose:** Components read the whole settings object, so any component can depend on any setting and a change to an unrelated field forces a re-read everywhere.
- **Functionality:** Each component receives a small read-only interface exposing only the settings it uses (e.g. `DnsSettings { mode, upstream, ipv6 }`).
- **User Benefit:** Changes stay local, and the dependency of a component on a privacy setting becomes explicit.
- **Technical Implementation:** Interfaces in `:domain` implemented by the existing snapshot; hot path keeps `SettingsSnapshot` (R01-F43) as the single read.
- **Dependencies:** R01-F43.
- **Resource Impact:** None.
- **Privacy and Security:** Makes "which component can see what" answerable from types.
- **Testing Requirements:** Compile-time proof plus a test that each facade exposes only documented fields.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F16 — Remove cross-component static state

- **Purpose:** Several `object`s hold caches and counters, so component state outlives its owner and tests influence each other.
- **Functionality:** Inventory every `object` with mutable fields; either make it stateless or turn it into an injected `@Singleton`.
- **User Benefit:** Predictable lifecycle and isolated tests.
- **Technical Implementation:** Reflection-based test listing `object`s with non-final mutable state (fails the build until reviewed), plus manual migration.
- **Dependencies:** R02-F31.
- **Resource Impact:** None.
- **Privacy and Security:** In-memory query tracking that silently survived restarts becomes explicit and clearable.
- **Testing Requirements:** The reflection test is the gate; each migrated object gets a two-instance isolation test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified (reflection over the standalone-harness classpath).

### R03-F17 — Domain-free models for shared UI components

- **Purpose:** Design-system composables take Room entities and ViewModel types, so they cannot be previewed or reused without the data layer.
- **Functionality:** Components accept small display models (`StatTile(title, value, trend)`) built by pure mappers.
- **User Benefit:** Compose previews and screenshot tests become cheap, which is what makes UI regressions catchable.
- **Technical Implementation:** Display models in `ui/model`; mapping functions pure and unit-tested; no visual change.
- **Dependencies:** R01-F30.
- **Resource Impact:** None.
- **Privacy and Security:** Display models carry only what is shown — no accidental exposure of extra fields.
- **Testing Requirements:** Screenshot parity; mapper unit tests.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F18 — Dependency budget per screen

- **Purpose:** Screens can inject any repository, so a settings screen can acquire statistics data it does not need.
- **Functionality:** A per-screen dependency budget (≤ 2 repositories, declared in a table) enforced by a test that inspects constructor types.
- **User Benefit:** Screens stay focused; accidental coupling is caught at build time.
- **Technical Implementation:** Reflection test over ViewModel constructors with an allowlist; documented budget in `docs/architecture/MODULE_MAP.md`.
- **Dependencies:** R01-F06.
- **Resource Impact:** None.
- **Privacy and Security:** A screen cannot read data outside its declared budget.
- **Testing Requirements:** Reflection test fails when a screen exceeds its budget.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional — needs the Android test runtime to reflect over ViewModels; a source-scan version is available today.

### R03-F19 — Service must not depend on UI classes

- **Purpose:** The service references notification and UI helpers, so changing a screen can break protection.
- **Functionality:** Extracts the notification builder interface (R02-F47) and asserts no `ui.*` import in `service/`.
- **User Benefit:** UI work can never stop the VPN from starting.
- **Technical Implementation:** Move notification text/templates to `:app` notification package behind an interface; extend `CodeAuditor` with a rule for `service/** → ui/**`.
- **Dependencies:** R02-F47, R01-F10.
- **Resource Impact:** None.
- **Privacy and Security:** Notification text is built where domain data is available, with a redaction test.
- **Testing Requirements:** Auditor rule green; service start test with a no-op notifier.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F20 — Workers must not depend on the ViewModel layer

- **Purpose:** Workers currently reach shared state that the UI also uses; a UI refactor then breaks background scheduling.
- **Functionality:** Workers depend only on repositories/use cases; no ViewModel or UI import.
- **User Benefit:** Background maintenance keeps working across UI changes.
- **Technical Implementation:** Replace worker dependencies with use cases (R01-F08); auditor rule forbidding `worker/** → ui/**`.
- **Dependencies:** R01-F08.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Auditor rule green; worker test with fake use cases.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F21 — Notification text as a separate, testable builder

- **Purpose:** Notification strings are assembled inline with counts and states, so text bugs are found by users.
- **Functionality:** A pure `NotificationText.forState(...)` producing title/body from a typed state, with a redaction guarantee.
- **User Benefit:** Consistent notifications and no domain names in the shade (a privacy leak on a shared screen).
- **Technical Implementation:** Pure function in `:core` (text as data, not resources); UI layer maps to localised strings later (R01-F05).
- **Dependencies:** R03-F19.
- **Resource Impact:** None.
- **Privacy and Security:** Redaction is asserted by test: a hostile long domain never appears in output.
- **Testing Requirements:** Table test over all tunnel states; redaction test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F22 — Versioned bundled filter catalog with checksum

- **Purpose:** The bundled catalog is app code; a change to its contents is indistinguishable from a code change, and no checksum proves what shipped.
- **Functionality:** Catalog carries a data version and checksum; the app reports both in diagnostics; mismatch with the packaged checksum fails a test.
- **User Benefit:** Auditable list provenance, and a corrupted asset cannot silently change blocking behaviour.
- **Technical Implementation:** `catalogVersion`/`catalogChecksum` constants generated by a script; test recomputes the checksum from the asset and compares.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Proves what rules the app applies, which matters when explaining a block.
- **Testing Requirements:** Checksum test; version bump test that fails when contents change without a bump.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F23 — Separate evidence storage from statistics storage

- **Purpose:** Evidence and statistics share retention assumptions, so either evidence is deleted too early (losing the justification for a finding) or statistics are kept too long.
- **Functionality:** Two stores with independent policies: statistics by the user's retention setting; evidence by finding lifetime plus a hard cap.
- **User Benefit:** Findings remain explainable, while browsing history still expires as configured.
- **Technical Implementation:** Separate tables/DAOs; evidence references findings by id; both bounded.
- **Dependencies:** R01-F21.
- **Resource Impact:** Small additional storage, hard-capped.
- **Privacy and Security:** Evidence retention is a privacy decision and must be visible in settings.
- **Testing Requirements:** Test that pruning statistics does not delete evidence for an open finding; test the evidence cap.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F24 — Pluggable list-format parsers via registry

- **Purpose:** Format detection is embedded in the engine, so adding a format touches the file that decides what is blocked.
- **Functionality:** A `ListFormat` registry (`hosts`, `adblock`, `domain`, `plain`) with per-format parse functions and priority; unknown formats fail with an explicit reason.
- **User Benefit:** New list formats can be added (or a broken one removed) without touching matching.
- **Technical Implementation:** Registry in `core/lists` with pure parsers; engine consumes parsed rules only.
- **Dependencies:** R02-F24.
- **Resource Impact:** None.
- **Privacy and Security:** Parsers are the entry point for untrusted content; each is hardened and fuzzed individually.
- **Testing Requirements:** Per-format fixtures with adversarial lines; property test that parsing then serialising is stable.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F25 — Publish the DNS codec as a dependency-free contract

- **Purpose:** The wire codec is the most safety-critical code in the app but is only reachable through engine package semantics.
- **Functionality:** Explicitly documents `DnsPacketCodec`'s contract (no I/O, no Android, pure bytes) and adds a conformance suite covering query/answer/EDNS/malformed inputs.
- **User Benefit:** Codec changes are proven safe before they reach the tunnel.
- **Technical Implementation:** Contract doc + suite in `core/dns` tests, run by the standalone harness.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Codecs are parser attack surface; a dedicated suite is the defence.
- **Testing Requirements:** Fuzz corpus (truncated headers, bad counts, pointer loops, oversized names) with the existing hardening assertions.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F26 — Component health registry

- **Purpose:** When something stops working, there is no single place that says which component last succeeded and when.
- **Functionality:** Each component reports `lastSuccessMs`, `consecutiveFailures`, `state`; the diagnostics surface (R09-item) renders it.
- **User Benefit:** Support and self-diagnosis become factual instead of guesswork.
- **Technical Implementation:** `core/service/ComponentHealth.kt` with bounded map; components update on success/failure; no network.
- **Dependencies:** R01-F24.
- **Resource Impact:** Negligible memory (bounded entries).
- **Privacy and Security:** Reports component names and counters only — no domains, no packages.
- **Testing Requirements:** Test the bounded map and the failure counter reset on success.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F27 — Defined degraded-mode contract per component

- **Purpose:** Failures currently degrade ad hoc; there is no statement of what the app still guarantees when a part is unavailable.
- **Functionality:** A table: component unavailable → what still works, what the UI says, what the user can do (e.g. blocklist sync down → last list keeps filtering; evidence store full → findings read-only).
- **User Benefit:** Predictable behaviour under failure, with honest status instead of silent unsupported states.
- **Technical Implementation:** `docs/architecture/DEGRADED_MODES.md` plus typed states in code so the UI can render each mode.
- **Dependencies:** R03-F26.
- **Resource Impact:** None.
- **Privacy and Security:** The most important row: protection must keep working (with the last good list) when the network is unavailable.
- **Testing Requirements:** Test per mode that the stated guarantee holds (e.g. filter still blocks with stale lists).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F28 — Bounded queues and backpressure in the event bus

- **Purpose:** Subscribers can accumulate unbounded pending events when one is slow, which turns a UI stall into memory growth.
- **Functionality:** Each subscriber gets a bounded queue with a documented drop policy (drop-oldest for telemetry, drop-newest for security events with a counter).
- **User Benefit:** Stable memory under bursty browsing.
- **Technical Implementation:** Extend `core/events/SecurityEventBus` with per-subscriber capacity and drop counters; expose counts in diagnostics.
- **Dependencies:** Existing event bus tests.
- **Resource Impact:** Bounded memory.
- **Privacy and Security:** Dropping security events must be counted and surfaced; silence is not an option.
- **Testing Requirements:** Test with a blocked subscriber: producer never blocks, drops counted, other subscribers unaffected.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F29 — Runtime re-read of flags without restart

- **Purpose:** Some flags are read once at construction, so toggling them has no effect until the app restarts — which users read as a broken switch.
- **Functionality:** Long-lived components observe flag changes and apply them at a safe boundary.
- **User Benefit:** Settings take effect immediately and predictably.
- **Technical Implementation:** `StateFlow<RuntimeFlags>`; each component defines its "safe boundary" (e.g. after the current query) and applies there; DNS core flags limited to additive ones.
- **Dependencies:** R01-F17, R03-F09.
- **Resource Impact:** None.
- **Privacy and Security:** A privacy-toggle must apply at the next query, not after a restart.
- **Testing Requirements:** Test that flag change is observed within one boundary; test that DNS behaviour invariants still hold.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F30 — Contract test that core `object`s are stateless

- **Purpose:** `object` detectors are assumed stateless; nothing enforces it, and a cached field would leak state between analyses.
- **Functionality:** A reflective test that fails when a `core` `object` gains mutable instance state (excluding an explicit allowlist of caches with documented bounds).
- **User Benefit:** Analysis results stay independent of previous analyses — reproducibility.
- **Technical Implementation:** Reflection over `core` classes; allowlist requires a comment and a bound.
- **Dependencies:** R03-F16.
- **Resource Impact:** Test only.
- **Privacy and Security:** Prevents cross-user state leakage in a single process.
- **Testing Requirements:** Self-test with a deliberately stateful fixture object; current tree passes.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F31 — Explicit component lifecycle states

- **Purpose:** Long-lived components have no defined start/stop/idle and rely on incidental behaviour.
- **Functionality:** `Lifecycle { Created, Running, Idle, Stopped, Failed }` with legal transitions per component type.
- **User Benefit:** No component keeps working after the user turned it off; none is left half-started.
- **Technical Implementation:** Small pure state machine per component type (reuse `TunnelStateMachine` pattern); tests assert transitions.
- **Dependencies:** R01-F12.
- **Resource Impact:** None.
- **Privacy and Security:** "Stopped" must mean no scheduled work and no open sockets — asserted by test.
- **Testing Requirements:** Transition table tests; stopped-component test asserting no scheduled work.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F32 — Per-feature dependency budgets and cycle detection

- **Purpose:** Global boundary rules allow two features to depend on each other, which makes them one component in practice.
- **Functionality:** A script computes the feature-level dependency graph and fails on cycles; each feature declares its allowed dependencies.
- **User Benefit:** Components stay genuinely separable, so extraction or deletion remains possible.
- **Technical Implementation:** `tools/feature-graph.sh` (grep-based) plus a declared allowlist file; CI fails on a new edge.
- **Dependencies:** R03-F01, R01-F10.
- **Resource Impact:** CI only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Introduce a cycle in a scratch branch; CI fails; revert.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F33 — Module-extraction criteria (when *not* to split)

- **Purpose:** Over-modularisation is as costly as no modularisation; without criteria, this round could make the build slower for no benefit.
- **Functionality:** Criteria: extract only when the module has an independent release/test story or a hard boundary; otherwise keep packages inside a module with enforced boundaries.
- **User Benefit:** Build speed and simplicity are preserved while coupling still decreases.
- **Technical Implementation:** ADR (R01-F39) + a checklist in `MODULE_MAP.md`; applied to the candidates from R03-F01.
- **Dependencies:** R03-F01.
- **Resource Impact:** Build time protected.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Documentation review; decisions recorded per candidate.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F34 — A fake for every cross-component interface

- **Purpose:** Without fakes, components cannot be tested independently, which is the whole point of the round.
- **Functionality:** Every interface in `:domain` has a fake in `:test-fixtures`, with a completeness test.
- **User Benefit:** Component tests become fast and hermetic.
- **Technical Implementation:** Fakes with configurable outcomes (success/failure/never-returning); the completeness check is a test that scans interfaces and asserts a matching fake class exists.
- **Dependencies:** R01-F48.
- **Resource Impact:** Test only.
- **Privacy and Security:** Fakes use synthetic data only.
- **Testing Requirements:** The completeness test itself; one component test per fake.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F35 — Installer interaction behind a gateway with explicit outcomes

- **Purpose:** The APK handoff path mixes permission checks, file handoff and intents, so outcomes are ambiguous in logs and UI.
- **Functionality:** `InstallOutcome` (`Launched`, `NoPermission`, `SignatureMismatch`, `FileMissing`, `Unsupported`) returned from the gateway.
- **User Benefit:** A failed update tells the user why, and what to do.
- **Technical Implementation:** Gateway in `:app`; `UpdateSecurity` verification unchanged and mandatory before handoff.
- **Dependencies:** R03-F12.
- **Resource Impact:** None.
- **Privacy and Security:** Verification cannot be bypassed: the gateway only accepts already-verified files by type.
- **Testing Requirements:** Test each outcome; test that an unverified file is refused by the type system/marker.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F36 — Typed boot-restore contract

- **Purpose:** `BootCompletedReceiver` starts the service; the behaviour after reboot (was protection on? which mode? which exclusions?) is implicit.
- **Functionality:** An explicit `RestoreDecision` computed from the last-known-good snapshot (R01-F25): whether to restore, with which configuration, or to leave protection off and tell the user.
- **User Benefit:** Protection returns exactly as configured before reboot — or not at all, if the user had turned it off.
- **Technical Implementation:** Pure decision function in `core/service` tested on the JVM; receiver only performs the decision.
- **Dependencies:** R01-F25, R01-F12.
- **Resource Impact:** None.
- **Privacy and Security:** Must never start a tunnel the user disabled; must not start with defaults silently.
- **Testing Requirements:** Tests: enabled-before-reboot → restore with same config; disabled → no start; corrupt snapshot → no start + notice. **Implemented and tested in this round (`core/service/RestoreDecision.kt`, 11 tests).**
- **Priority:** Critical
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R03-F37 — Component-owned DTOs and serialization versions

- **Purpose:** A single configuration DTO is shared by settings, rules, filters and updates, so every component's format changes together.
- **Functionality:** Each persisted structure owns its DTO and version; migrations are owned by the component that understands the data.
- **User Benefit:** A change to one format cannot silently alter another.
- **Technical Implementation:** Per-component `version` field; readers validate and refuse unknown-newer; export format keeps a top-level version (already `RestorePlanner.SUPPORTED_VERSION`).
- **Dependencies:** R01-F44.
- **Resource Impact:** A few bytes per structure.
- **Privacy and Security:** Refusing unknown versions protects data from misinterpretation.
- **Testing Requirements:** Version tests per DTO (missing, current, future).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F38 — Migration ownership map

- **Purpose:** Room migrations are applied centrally, so it is unclear which feature's data a migration may touch.
- **Functionality:** A map from schema version → owning component → affected tables, with a test that every migration has an owner and a test.
- **User Benefit:** No migration can quietly modify another feature's data.
- **Technical Implementation:** Document + a JVM check that every registered `Migration` version appears in the map.
- **Dependencies:** R01-F19, R03-F37.
- **Resource Impact:** None.
- **Privacy and Security:** Data-loss risk is assigned to a reviewer, not to nobody.
- **Testing Requirements:** Check fails on an unmapped migration.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F39 — Component removal readiness checklist

- **Purpose:** Removing a feature today means hunting its residue (flags, work, strings, tables, receivers), which is why dead code accumulates.
- **Functionality:** A checklist and a test: a disabled component schedules no work, opens no socket, writes no rows, and its strings are unused.
- **User Benefit:** Features can be retired cleanly, keeping the app lean.
- **Technical Implementation:** Per-component removal doc; the "disabled → no side effects" test doubles as proof.
- **Dependencies:** R03-F09, R03-F31.
- **Resource Impact:** Positive over time.
- **Privacy and Security:** Removing a data-collecting component removes its data path entirely.
- **Testing Requirements:** Disable each component in a test harness and assert no work/rows.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs Android runtime for work/DB assertions).

### R03-F40 — Network egress allowlist enforced structurally

- **Purpose:** Any component can construct an HTTP client; nothing prevents a future feature from sending data the privacy policy does not cover.
- **Functionality:** All network calls go through a small set of gateways (DNS upstream, list sync, update check), each with a documented payload; a test forbids `OkHttpClient`/`URL` construction outside those gateways.
- **User Benefit:** The privacy promise ("no analytics, no telemetry") becomes mechanically checkable.
- **Technical Implementation:** `CodeAuditor` rule scanning for client construction outside allowlisted packages; gateways are the only place with network config.
- **Dependencies:** R01-F10.
- **Resource Impact:** None.
- **Privacy and Security:** **Direct privacy enforcement** — the strongest guarantee in this round.
- **Testing Requirements:** Auditor self-test with a fixture violation; current tree green.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F41 — Component-level performance budget in debug

- **Purpose:** There is no per-component cost visibility, so a slow detector or sync is indistinguishable from a slow phone.
- **Functionality:** Debug-only timings per component (p50/p95 over a rolling window) shown in the inspector.
- **User Benefit:** Finds the actual cause of slowness, and keeps the app honest about performance.
- **Technical Implementation:** Lightweight ring buffer of durations, sampling only in debug; no allocation on the hot path in release.
- **Dependencies:** R01-F47.
- **Resource Impact:** Debug only.
- **Privacy and Security:** No data leaves the device; windows bounded.
- **Testing Requirements:** Test the rolling window and that release builds do not compile the sampling code path.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F42 — Component-level memory budget with bounded structures

- **Purpose:** Memory usage is unmeasured; a bounded structure is only bounded if someone verifies it.
- **Functionality:** Each cache declares a maximum entry count and an estimated byte size; a test asserts the bound.
- **User Benefit:** Predictable memory on low-end devices (where the VPN process is most likely killed).
- **Technical Implementation:** `BoundedStructure` helper with `maxEntries`; tests fill to the limit and assert eviction.
- **Dependencies:** R03-F04.
- **Resource Impact:** Bounded by construction.
- **Privacy and Security:** Fewer OOM kills means protection stays on.
- **Testing Requirements:** Per-structure bound tests; a sweep test that no unbounded `HashMap` field exists in a long-lived component (audit).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F43 — Settings propagation with explicit invalidation

- **Purpose:** Components poll or re-read settings, so some changes apply late and others not at all.
- **Functionality:** A settings version counter; components compare and invalidate at their safe boundary.
- **User Benefit:** Every setting takes effect exactly once, promptly and predictably.
- **Technical Implementation:** Monotonic `settingsVersion` in the snapshot; components store the applied version and show "applied/not applied" honestly if lagging.
- **Dependencies:** R01-F43, R03-F29.
- **Resource Impact:** None.
- **Privacy and Security:** A privacy setting cannot remain silently unapplied.
- **Testing Requirements:** Test that each component's applied version catches up after a change; test the honest lag rendering.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F44 — Contract tests for the rule engine against both matchers

- **Purpose:** The optimised matcher has no independent oracle beyond hand-written cases.
- **Functionality:** Conformance suite run against the reference matcher and the naive linear matcher, with generated inputs.
- **User Benefit:** Blocking decisions are validated against an obviously-correct implementation.
- **Technical Implementation:** Extends R01-F42; generated rules/domains with fixed seed, asserting identical verdicts and identical precedence winners.
- **Dependencies:** R01-F42, R03-F06.
- **Resource Impact:** Test only.
- **Privacy and Security:** Catches under-blocking (privacy leak) and over-blocking (breakage).
- **Testing Requirements:** 10k generated cases; failure output shows the differing input.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F45 — Independent test seam for time and randomness in components

- **Purpose:** Components that use time or random values indirectly cannot be tested deterministically.
- **Functionality:** All such components take the injectable clock (R01-F15) and a seeded `RandomProvider`.
- **User Benefit:** Deterministic tests mean failing cases are reproducible.
- **Technical Implementation:** Extend `TimeProvider`; add `RandomProvider` in `:core`; audit direct `Random`/`System.nanoTime` usage in components under test.
- **Dependencies:** R01-F15.
- **Resource Impact:** None.
- **Privacy and Security:** Deterministic replay of a decision chain improves auditability.
- **Testing Requirements:** Test that a component produces identical output for identical clock and seed.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F46 — Error ownership: which errors may cross a boundary

- **Purpose:** Components throw internal exceptions outward, so callers must know implementation details to interpret failures.
- **Functionality:** Each component maps internal failures to its declared error set; anything else is mapped to `Internal` with a correlation id.
- **User Benefit:** Callers handle a small, stable set of outcomes; unexpected failures are visible and traceable.
- **Technical Implementation:** Per-component `sealed interface …Error`; boundary mapping functions tested; leak test asserting no foreign exception type crosses.
- **Dependencies:** R01-F22.
- **Resource Impact:** None.
- **Privacy and Security:** Internal messages never surface; correlation ids allow support without exposing details.
- **Testing Requirements:** Per-component boundary test with injected failures.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F47 — Component ownership map

- **Purpose:** With components decoupled, it must be clear which area owns each package, so reviews and future rounds route correctly.
- **Functionality:** `docs/architecture/OWNERSHIP.md` mapping package/component → responsibility → reviewer role.
- **User Benefit:** Changes reach the right review, which is how the invariants (DNS, privacy) survive.
- **Technical Implementation:** Document + PR template reference (R01-F49).
- **Dependencies:** R03-F01.
- **Resource Impact:** None.
- **Privacy and Security:** DNS and privacy-critical paths have a named owner by default.
- **Testing Requirements:** Documentation review; every package appears exactly once.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F48 — Independent diagnostics data source

- **Purpose:** Diagnostics would otherwise gather data by reaching into every component, re-coupling them.
- **Functionality:** Components *publish* diagnostics into a registry; the diagnostics surface only reads the registry.
- **User Benefit:** Diagnostics can grow without touching component internals.
- **Technical Implementation:** `DiagnosticsRegistry` with typed entries (`health`, `counters`, `flags`), bounded; UI reads only.
- **Dependencies:** R03-F26.
- **Resource Impact:** Negligible, bounded.
- **Privacy and Security:** Entries are declared and reviewed; no free-text dumping of user data.
- **Testing Requirements:** Test that registry entries are bounded and typed; test that no entry can contain a raw domain (type-level restriction to counters/enums).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F49 — Kill-switch per network gateway

- **Purpose:** If a list-sync endpoint misbehaves, there is no way to stop just that gateway without disabling protection.
- **Functionality:** Each gateway has an independent switch that stops its work and reports `Disabled`; DNS upstream is excluded (it is the product).
- **User Benefit:** A misbehaving sync or update cannot degrade DNS filtering.
- **Technical Implementation:** Gateway switches from `RuntimeFlags`; work cancelled; last-known-good data retained.
- **Dependencies:** R03-F09, R03-F40.
- **Resource Impact:** Positive.
- **Privacy and Security:** Last-known-good list keeps protecting; no silent fallback to "allow everything".
- **Testing Requirements:** Test that disabling sync keeps filtering with the current list; test that DNS upstream cannot be disabled by this switch.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R03-F50 — Component independence scorecard

- **Purpose:** Independence is invisible today, so regressions in coupling go unnoticed.
- **Functionality:** A generated table: per component — dependencies, cycles, contract tests, fakes, budgets, lifecycle states, diagnostics.
- **User Benefit:** The architecture's health is visible in one place, per round.
- **Technical Implementation:** `tools/independence-report.sh` producing `docs/architecture/INDEPENDENCE.md`; CI fails when a component loses a capability (e.g. its fake disappears).
- **Dependencies:** R03-F01, R03-F32, R03-F34.
- **Resource Impact:** CI only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Deterministic output; diff on unchanged tree is empty.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 03 gate self-check

| Gate | Result |
|---|---|
| Exactly 50 unique records | ✅ R03-F01 … R03-F50 |
| Duplicate check vs R01/R02 | ✅ R01 created modules and seams; R03 makes components independent *inside* them. Overlaps are scoped explicitly: R03-F14/F24 consume R01-F42/R02-F24 rather than replacing them; R03-F32 adds cycle detection that R01-F10's boundary rules do not perform |
| Claims about "today" verified | ✅ DI module count, `object` singletons, agent isolation pattern, two workers and the absence of contract tests were read from the tree |
| DNS protection | ✅ nothing changes wire behaviour; F25 hardens the codec suite, F36/F49 preserve protection across reboot and gateway failure |
| New dependencies | ✅ none (grep/reflection based tooling only) |
| Security / privacy reviewed | ✅ F40 is a structural privacy guarantee; F13, F28, F36, F43, F49 each name a failure mode |
| Resource impact evaluated | ✅ F09, F10, F13, F28, F42 are net-positive; two items are debug-only |
| Testing criteria defined | ✅ every item names an executable check, mostly JVM-runnable |
| Implementation status honest | ✅ 49 Proposed, **1 Implemented (F36)** — code plus 11 passing unit tests; not wired into `BootCompletedReceiver` yet |

**Round 03 verdict:** complete as a plan, with F36 implemented and verified. The two remaining
high-value/low-risk items (F13 bounded hot-path sink, F40 network egress allowlist) are scheduled
first in the next block, after the Round 02 refactors they depend on.
