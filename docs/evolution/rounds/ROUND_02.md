# Round 02 — Advanced code quality and refactoring

**Round purpose:** pay down the measured debt that makes every future change risky. Round 01 fixed
*structure* (modules, boundaries, state ownership); this round fixes *code inside the structure*:
the god files, the duplicated helpers, the swallowed errors, the untestable service configuration,
and the cosmetic inconsistency that hides real defects.

**Measurements taken from the repository on 2026-12-09** (these, not impressions, define the work):

| Metric | Value |
|---|---|
| Largest files | `OptimizerScreen` 1,680 · `HomeScreen` 1,214 · `AdShieldRepository` 1,212 · `AdShieldViewModel` 1,108 · `AdShieldVpnService` 1,099 · `UpstreamDnsResolver` 1,099 · `SystemOptimizerEngine` 1,003 · `SettingsScreen` 948 |
| Data-as-source | `core/intel/PublicSuffixData.kt` = 10,696 lines of literals |
| `!!` in production code | 2 |
| Blanket `catch (e: Exception)` / `catch (t: Throwable)` | 25 (1 empty body) |
| `runCatching` call sites | 100 |
| `ensureActive()` | 0 · `withTimeout(` 0 |
| Locking styles | `synchronized` 64 · `Mutex` 4 |
| `@VisibleForTesting` | 0 |
| Inline `Color(0x…)` literals | 36 · raw `.dp` literals 563 |
| Dead "premium" concept | 17 references incl. a Room column |
| Design-system duplication | `FuturisticKit` 694 + `V5Kit` 153 lines |
| `TODO`/`FIXME` | 0 (good — nothing hidden, nothing excused) |

**Constraints:** no behaviour change to DNS, no visual change, no new permission, every refactor
atomic and reversible. Each item states its own regression test, because a refactor without a test is
a rewrite.

---

### R02-F01 — Decompose `OptimizerScreen` (1,680 lines) into section composables

- **Purpose:** One file holds the whole optimiser screen: storage, battery, thermal cards, dialogs and formatting, so any change risks the others and the file cannot be reviewed.
- **Functionality:** Splits it into `OptimizerScreen` (layout + state) plus `StorageCard`, `BatteryCard`, `ThermalCard`, `OptimizerDialogs`, `OptimizerFormatting` in `ui/components/optimizer/`.
- **User Benefit:** Optimiser cards become independently fixable — fewer regressions on the screen users touch to reclaim space and battery.
- **Technical Implementation:** Pure extraction: move composables, hoist parameters instead of state, keep the existing colour/spacing/typography values untouched; the screen keeps its current structure and order.
- **Dependencies:** Screenshot tests (R01-F30) to prove visual parity are desirable; not blocking.
- **Resource Impact:** None (composition count unchanged).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Screenshot comparison before/after at the same device config; manual scan of each card; no string changes.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F02 — Decompose `HomeScreen` (1,214 lines) into a dashboard of small composables

- **Purpose:** The dashboard mixes hero header, gauges, statistics, chart, quick actions and empty states in one file, so the most-visited screen is also the least reviewable.
- **Functionality:** Extracts `ProtectionHero`, `QueryGauge`, `QuickStatsRow`, `ActivitySparkline`, `EmptyStateCard` into `ui/components/dashboard/`, driven by an immutable `HomeUiState`.
- **User Benefit:** Dashboard changes stop risking the whole screen; the layout and colours stay exactly as they are.
- **Technical Implementation:** Keep the existing `HomeScreen` file as the composition root; move leaf composables out; parameters only, no new state holders inside leaves.
- **Dependencies:** R01-F07 (`HomeUiState`).
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Screenshot parity for idle/active/error states; recompose-count check that leaves do not recompose on unrelated state.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F03 — Split per-protocol exchange code out of `UpstreamDnsResolver` (1,099 lines)

- **Purpose:** Four protocols, retry policy, EDNS handling, statistics and error mapping live in one class; the plaintext/encrypted distinction — the app's most safety-critical behaviour — is tangled with transport details.
- **Functionality:** Extracts `UdpExchange`, `TcpExchange`, `DotExchange`, `DohExchange` behind the transport seam from R01-F41, plus a shared `RetryPolicy`, leaving a thin `UpstreamDnsResolver` that orchestrates.
- **User Benefit:** A change to one protocol cannot break another, and the fail-closed rule becomes a single visible decision instead of a property of a 1,099-line file.
- **Technical Implementation:** Move per-protocol socket/HTTP code verbatim into classes with an `exchange(query): Response` method; keep timeouts, retry counts and error categories bit-identical (`DnsTimings` from R02-F11); resolver keeps the fail-closed branch.
- **Dependencies:** R01-F41.
- **Resource Impact:** None (same sockets, same timeouts).
- **Privacy and Security:** **Highest-risk item of this round.** Must preserve: no plaintext fallback after DoH/DoT failure, `protect()` on every socket, no query content in logs. A dedicated test asserts each property against the new structure.
- **Testing Requirements:** Byte-identical request fixtures per protocol; fail-closed test (DoT error → SERVFAIL, no UDP packet emitted); tunnel loop guard test still green; existing DNS wire suite unchanged.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Conditional — compile/runtime verification of OkHttp/Cronet paths needs the Android build.

### R02-F04 — Split `AdShieldVpnService` (1,099 lines) into three collaborating components

- **Purpose:** Tunnel configuration, the DNS packet loop, notification management and lifecycle live in one service class, so the packet loop cannot be read without reading UI-facing notification code.
- **Functionality:** Extracts `TunnelConfigurator` (builds the plan from settings), `DnsPacketLoop` (read/parse/dispatch/write) and `ServiceNotifier` (channels, notification text), with the service owning lifecycle only.
- **User Benefit:** Fewer "protection stops after update" class defects, and the loop becomes reviewable in isolation.
- **Technical Implementation:** Move code, not logic; the loop keeps its exact framing, caching and SERVFAIL behaviour; `TunnelConfigurator` consumes the pure `TunnelPlan` (R02-F48) so configuration is testable without a device.
- **Dependencies:** R01-F12 (state machine), R02-F48.
- **Resource Impact:** None; one allocation per tunnel setup.
- **Privacy and Security:** Notification must never name a blocked domain (continues to be a count); loop must not log payloads.
- **Testing Requirements:** Instrumented start/stop test; JVM test for `TunnelPlan` construction; notification content assertion (no domain text present).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (instrumentation); the `TunnelPlan` half is Verified.

### R02-F05 — Split `SystemOptimizerEngine` (1,003 lines) by capability

- **Purpose:** Storage, battery, thermal, memory advice and their copy live together, mixing measurement with recommendation text.
- **Functionality:** Splits into `StorageAdvisor`, `BatteryAdvisor`, `ThermalAdvisor`, `MemoryAdvisor` sharing a `Recommendation` model, each capability detected by the APIs it actually uses.
- **User Benefit:** Advice that is truthful per capability — an unsupported API yields "not available on this device", not a fabricated number.
- **Technical Implementation:** Capability detection returns `Unsupported | Available`, advice carries `evidence` fields, and the screen renders absence explicitly; existing recommendations preserved where already honest.
- **Dependencies:** None new (uses `BatteryManager`, `StorageStatsManager`, `PowerManager`).
- **Resource Impact:** Lower CPU: each advisor only queries when its card is visible.
- **Privacy and Security:** Advisory only; no root, no killing apps, no claim it cannot support.
- **Testing Requirements:** JVM tests for advice composition with fake capability sets; device check that unsupported paths show the explicit notice.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified (composition); Conditional (device verification).

### R02-F06 — Move `PublicSuffixData` out of source into a compact indexed resource

- **Purpose:** 10,696 lines of literals are compiled into the APK and into every incremental build; the data is also unordered for lookup.
- **Functionality:** Ships a packed suffix list as an asset, loads it lazily into a sorted structure, and keeps the exact same public-suffix semantics.
- **User Benefit:** Smaller APK, faster builds, and same-origin detection keeps working without change.
- **Technical Implementation:** Generate the asset from the current literals with a script kept in `tools/`; parse once into a byte-array trie built at first use (<10 ms), memoised; `PublicSuffixData` keeps its API so call sites do not change.
- **Dependencies:** None (no new library).
- **Resource Impact:** APK −~600 KB of source text → smaller DEX/asset; runtime memory a few hundred KB for the trie.
- **Privacy and Security:** No network fetch; the list stays bundled and frozen at build time (no silent updates).
- **Testing Requirements:** Exhaustive equivalence test: for a sampled 20,000 domains (including edge cases: single-label, multi-part TLDs, IDN, uppercase, trailing dot), the new implementation returns exactly what the old literals returned.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F07 — Remove the last `!!` non-null assertions from production code

- **Purpose:** Two `!!` remain; each is a potential `NullPointerException` in the field that no test covers.
- **Functionality:** Replaces each with an explicit branch that produces a defined outcome (fallback value or typed error) instead of crashing.
- **User Benefit:** Two fewer crash paths on malformed input or unexpected platform state.
- **Technical Implementation:** Locate with `grep -rn '!!'`, replace with `?: return`/`?: error("…")` where the invariant is real and documented, or a graceful default where it is not; keep the invariant statement in a comment.
- **Dependencies:** R01-F22 for the typed-error case.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** A test per replaced site exercising the null case; a CI grep gate that fails on new `!!` in `app/src/main`.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F08 — Replace blanket exception handling with typed, documented mapping

- **Purpose:** 25 catch sites catch `Exception`/`Throwable` broadly; one swallows the error entirely, which is how a failure becomes invisible.
- **Functionality:** Each site is classified: recovery (retry/fallback), degradation (feature off with a notice), or boundary (report and continue). Empty bodies are eliminated.
- **User Benefit:** Failures become visible and actionable instead of silently degrading protection.
- **Technical Implementation:** Map to `DomainError` (R01-F22); the one empty catch becomes an explicit degraded state with a logged, redacted diagnostic; agent isolation keeps `Throwable` deliberately, with a comment stating why.
- **Dependencies:** R01-F22.
- **Resource Impact:** None.
- **Privacy and Security:** A swallowed failure in the filtering path can mean unfiltered traffic; explicit degradation makes that state visible to the user.
- **Testing Requirements:** Table test that every mapped site produces a `DomainError` subtype; a gate forbidding new empty catch bodies.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F09 — Stop `runCatching` from swallowing coroutine cancellation

- **Purpose:** 100 `runCatching` sites exist. `runCatching` catches `CancellationException`, so a cancelled coroutine can continue as if it succeeded — a classic source of work that outlives its owner.
- **Functionality:** Introduces `runCatchingCancellable` (rethrows `CancellationException`) and migrates every site that wraps a suspend call; keeps plain `runCatching` only where no suspension is involved.
- **User Benefit:** The service stops doing work for a request that was cancelled, which shows up as lower CPU and battery use.
- **Technical Implementation:** Helper in `core/util`; detekt custom rule or a review checklist marker; mechanical migration in three commits (core, engine, data/UI).
- **Dependencies:** R02-F08.
- **Resource Impact:** Positive (less wasted work).
- **Privacy and Security:** A cancelled query must not later write a log row that misrepresents what happened.
- **Testing Requirements:** Test that cancelling a scope inside the helper propagates; grep gate that no `runCatching` wraps a `suspend` call without the cancellable variant.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F10 — Add cooperative cancellation and bounded timeouts to loops

- **Purpose:** The repository contains zero `ensureActive()` and zero `withTimeout(` calls; long loops and upstream exchanges rely on callers never cancelling.
- **Functionality:** Adds `ensureActive()` to the packet/update loops and a bounded `withTimeout` around each upstream exchange (derived from the existing 2.5/3.0/3.5 s socket timeouts, not a new number).
- **User Benefit:** Toggling protection off or switching networks stops work immediately instead of waiting.
- **Technical Implementation:** `ensureActive()` at loop heads; `withTimeout(timeoutMs) { transport.exchange(...) }` where `timeoutMs` comes from `DnsTimings` (R02-F11) so the value matches the socket timeout it replaced.
- **Dependencies:** R02-F11.
- **Resource Impact:** Positive (no orphaned waits).
- **Privacy and Security:** Fast cancellation reduces the window where an old upstream configuration is still in use after the user changes it.
- **Testing Requirements:** Test that a cancelled scope aborts the loop within one iteration; test that a timeout produces the same fail-closed outcome as a socket timeout today.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F11 — Centralise DNS timing constants

- **Purpose:** Timeouts and retry budgets are literals scattered across resolver code, so a change in one place silently desynchronises the others.
- **Functionality:** One `DnsTimings` object holding each timeout, retry count and connection-idle limit with a stated rationale.
- **User Benefit:** Consistent, auditable behaviour when the network is slow — no configuration where DoH waits longer than DoT without a reason.
- **Technical Implementation:** `core/dns/DnsTimings.kt`; values moved unchanged (no behaviour change in this item); tests assert the resolver uses them by construction.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** A timeout that is too long delays fail-closed SERVFAIL, extending the period of failed lookups; a single source makes that trade-off reviewable.
- **Testing Requirements:** Test asserting the values equal today's literals; a grep gate forbidding raw timeout literals in `engine/dns`.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F12 — Replace 36 inline colour literals with theme tokens

- **Purpose:** Colours are written as `Color(0x…)` in 36 places, so the palette cannot be changed consistently and dark/contrast work is impossible.
- **Functionality:** Adds the exact values as named tokens in the existing theme, then replaces each literal with its token — identical pixels, single source.
- **User Benefit:** No visual change now; future contrast and accessibility fixes become possible (R13 depends on this).
- **Technical Implementation:** Tokens in `ui/theme` with the current ARGB values; replace usages one screen per commit; screenshot tests prove parity.
- **Dependencies:** R01-F30 (screenshots) desirable.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Screenshot diff must be empty for every screen; a grep gate forbidding `Color(0x` in `ui/screens` and `ui/components`.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F13 — Replace raw `.dp` literals with spacing tokens, in stages

- **Purpose:** 563 raw dimension literals make the layout inconsistent and block any responsive or large-font work.
- **Functionality:** Introduces a spacing scale matching the values already in use (4/8/12/16/24/32) and migrates screen by screen; non-scale values are tokenised individually, not rounded (no visual change).
- **User Benefit:** Consistent spacing now; the app can then respect larger font scales without layout breakage (R13).
- **Technical Implementation:** `ui/theme/Dimens.kt`; migrate one screen per commit with screenshot parity; leave intentionally off-scale values as named exceptions.
- **Dependencies:** R02-F12.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Screenshot parity per migrated screen; count of raw `.dp` in `ui/` must monotonically decrease (enforced by a small script in CI).
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F14 — Remove the dead "premium" concept, preserving data

- **Purpose:** 17 references to a premium flag remain (`isPremiumOnly` in the filter-source model and its Room column) although billing was removed; dead concepts mislead readers and future features.
- **Functionality:** Drops the field from the domain model, removes UI checks, and migrates the database schema without losing rows.
- **User Benefit:** No hidden "premium" behaviour can resurrect in a future update; the list of sources is described honestly.
- **Technical Implementation:** Room migration (`version+1`) that copies all rows into the new table; `@Deprecated` shim for one release is *not* used — the field has no user meaning; update `BundledFilterCatalog` and UI together.
- **Dependencies:** R01-F19 (migration test).
- **Resource Impact:** Smaller row (1 byte/row) — negligible; migration runs once.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Migration test with populated table asserting all rows and values survive; grep gate that `premium` no longer appears in source.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F15 — Consolidate the design system (`FuturisticKit` + `V5Kit`)

- **Purpose:** Two component kits (694 + 153 lines) define overlapping cards/buttons, so the same visual element can drift in two places.
- **Functionality:** Audits both kits, keeps one implementation per component role, and splits the result into role-based files (`Cards.kt`, `Buttons.kt`, `Gauges.kt`, `Charts.kt`).
- **User Benefit:** The interface stays visually consistent as features are added.
- **Technical Implementation:** Inventory components, compare call sites, keep the variant with visible usage; delete the duplicate only after all call sites move; screenshot parity per component.
- **Dependencies:** R01-F30.
- **Resource Impact:** Smaller DEX; fewer composables.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Screenshot parity per component; grep gate that no screen references a deleted composable.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F16 — Introduce `@VisibleForTesting` and stop exposing internals as public

- **Purpose:** There are zero `@VisibleForTesting` annotations, so test-only members are plain `public` and become de-facto API.
- **Functionality:** Marks test seams explicitly and uses `internal` elsewhere; the compiler then prevents production code from reaching into test-only surface.
- **User Benefit:** Smaller public surface means fewer accidental coupling points and easier future module extraction.
- **Technical Implementation:** Apply to `core` first (friend-path tests already compile with `-Xfriend-paths`); then `:app` where tests share the module.
- **Dependencies:** R01-F01.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** `assembleDebug` + full suite green; a review checklist item for new public members.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F17 — One documented locking policy (`Mutex` vs `synchronized`)

- **Purpose:** 64 `synchronized` blocks and 4 `Mutex` instances coexist with no rule for which to use, so it is unclear whether a given section may suspend.
- **Functionality:** Policy: `Mutex` in suspend paths, `synchronized` only for short, non-suspending critical sections; pilot migration on one class, documented in an ADR.
- **User Benefit:** Removes the risk of blocking a thread while holding a lock in a suspend path — a deadlock and jank source.
- **Technical Implementation:** Audit each `synchronized` for suspension inside the block (a violation); migrate violations; keep hot-path `synchronized` where it is provably non-blocking.
- **Dependencies:** R01-F39 (ADR), R01-F14.
- **Resource Impact:** Fewer blocked threads under load.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Static audit script listing `synchronized` blocks containing suspend calls (must be zero afterwards); concurrency stress test on the migrated class.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F18 — Stop exposing mutable state through public APIs

- **Purpose:** Several components expose `MutableStateFlow`/mutable maps, so anyone holding a reference can emit state they do not own.
- **Functionality:** Every public property becomes a read-only `StateFlow`/`Flow` or an immutable snapshot; writers are internal.
- **User Benefit:** Removes a whole class of "impossible state" bugs where a screen overwrites service state.
- **Technical Implementation:** `private val _x = MutableStateFlow(...)`, `val x: StateFlow<…> = _x.asStateFlow()`; audit `= MutableStateFlow` declarations; enforce via detekt rule `MutableStateFlowPublic`.
- **Dependencies:** R01-F26.
- **Resource Impact:** None.
- **Privacy and Security:** State that gates protection can only be changed by its owner.
- **Testing Requirements:** Compile-time proof (no public mutables remain); detekt rule passes.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F19 — Typed domain identity at boundaries (`DomainName`, `PackageName`)

- **Purpose:** Domains and package names are plain `String`s everywhere, so a package can be passed where a domain is expected — a mistake the type system cannot catch.
- **Functionality:** `@JvmInline value class DomainName(val value: String)` and `PackageName` in `:domain`, used at use-case and engine boundaries with normalisation in the constructor.
- **User Benefit:** Impossible-by-construction mix-ups in code that decides what to block.
- **Technical Implementation:** Room entities keep `String` (no schema change); conversion at the data boundary; normalisation uses the existing `DomainUtils` semantics so behaviour is identical.
- **Dependencies:** R01-F03.
- **Resource Impact:** Zero at runtime (inline classes erase to `String`).
- **Privacy and Security:** Normalisation is applied once, at the boundary, instead of at each call site — fewer chances for a hostile name to bypass matching.
- **Testing Requirements:** Unit tests for the wrapper constructors (lowercasing, trailing dot, IDN handling identical to `DomainUtils`); all existing engine tests green.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F20 — Replace boolean-blind counter APIs with explicit types

- **Purpose:** Statistics are updated through `merge(..., blocked: Boolean)`, and call sites can swap arguments without a compile error.
- **Functionality:** Introduces `QueryOutcome` (`BLOCKED`, `ALLOWED`, `CACHED`) and uses it in tally and policy APIs.
- **User Benefit:** Statistics cannot silently invert blocked and allowed counts — a defect that would misreport protection.
- **Technical Implementation:** Enum replaces the boolean in `AppBlockTally.merge` and `LogWritePolicy.decide` (keep the old overloads `@Deprecated` for one release or update all call sites); tests updated to the new API with identical assertions.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Existing tally policy tests re-run against the enum API; a test asserting the three outcomes map to the same numbers as before.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F21 — One number-formatting path

- **Purpose:** Formatting exists in `NumFormat` and in ad-hoc `String.format`/`"%.1f"` calls inside UI code, so locale independence is guaranteed in one place and assumed in others.
- **Functionality:** All user-visible numbers and sizes go through `NumFormat` (or a UI-layer localisation wrapper); no `String.format` remains in screens.
- **User Benefit:** Correct decimals on every locale, including comma-decimal locales where an unformatted value produces invalid JSON in evidence export.
- **Technical Implementation:** Replace call sites; keep `Locale.ROOT` for evidence and use `stringResource` formatting for display where localisation is desired.
- **Dependencies:** R01-F05 (strings), R02-F14.
- **Resource Impact:** None.
- **Privacy and Security:** Evidence JSON stays valid under any device locale (already asserted for the core; this extends the guarantee to UI-generated text).
- **Testing Requirements:** Test under `tr-TR` and `de-DE` locales; grep gate forbidding `String.format` in `ui/`.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified (the standalone harness already pins `LC_ALL`).

### R02-F22 — Zero-baseline unused resources

- **Purpose:** Resources accumulate as screens change; unused strings, drawables and layouts inflate the APK and confuse translation work.
- **Functionality:** Enables `UnusedResources`/`UnusedIds` lint as errors, clears current findings, and blocks new ones.
- **User Benefit:** Smaller APK and a trustworthy resource inventory before the localisation round.
- **Technical Implementation:** `lintOptions { warningsAsErrors += "UnusedResources" }`; remove dead resources in one commit; keep a documented allowlist only where reflection uses a resource.
- **Dependencies:** None.
- **Resource Impact:** Positive (smaller APK).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Lint passes with zero findings; resource count comparison recorded.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F23 — One canonical domain-normalisation contract

- **Purpose:** `DomainUtils` is referenced 75 times; some call sites pre-normalise, some do not, and a few do their own trimming — so "same domain" can mean different strings.
- **Functionality:** Documents and tests the single normalisation contract (lowercase, ASCII folding, trailing dot, leading dot for adblock rules, IDN) and makes engine entry points normalise exactly once.
- **User Benefit:** Blocking decisions become consistent — no domain that "looks blocked" escapes because a second code path normalised differently.
- **Technical Implementation:** Contract doc + property tests on `DomainUtils`; `RuleMatcher` and the DNS path take already-normalised input; redundant trimming removed.
- **Dependencies:** R02-F19.
- **Resource Impact:** Slightly fewer string operations per query.
- **Privacy and Security:** A normalisation mismatch is a bypass; the contract closes it by construction.
- **Testing Requirements:** Property test over generated names (case, trailing dots, Unicode, length limits); differential test that every call site produces the same key for the same input.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F24 — Extract rule parsing from `FilterRuleEngine` (733 lines)

- **Purpose:** Parsing (hosts/adblock syntaxes), matching and precedence resolution share one class, so parsing cannot be reused for import/export or tested independently.
- **Functionality:** Extracts `RuleParser` (text → rule) and `RuleFormatRegistry` (detect format, comment/exception syntaxes), leaving matching and precedence in the engine.
- **User Benefit:** Import of a new list format stops being a change to the matcher — the riskiest file in the app.
- **Technical Implementation:** Move parsing code verbatim; keep `validateAndParseRuleInput` behaviour identical; parser returns typed results with the same validation messages.
- **Dependencies:** R01-F42 (matcher interface) recommended.
- **Resource Impact:** None.
- **Privacy and Security:** Parser hardening (line length, comment handling) becomes reviewable in isolation.
- **Testing Requirements:** Existing rule/filter tests pass unchanged; new parser tests for hostile input (10k-char line, NUL bytes, mixed syntaxes).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F25 — Extract precedence resolution into a testable component

- **Purpose:** The order in which whitelist, wildcard, regex and list entries win is embedded in matching code, so precedence changes are invisible in review.
- **Functionality:** `RulePrecedence` produces a total order over candidate matches with an explicit table (exact-allow > exact-block > wildcard > list > regex, per current behaviour).
- **User Benefit:** No silent precedence change can unblock a domain a user blocked.
- **Technical Implementation:** Table-driven comparator with the current behaviour encoded and asserted; matching returns candidates, precedence picks one.
- **Dependencies:** R02-F24.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Precedence is a security decision: user allow-rules must remain the final word exactly as documented.
- **Testing Requirements:** Exhaustive test over candidate-type pairs asserting the winner; regression test using the bundled profiles (AI Reels, Social Video, Playback Guard) with unchanged verdicts.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F26 — Model rule matches as a sealed type instead of nullable strings

- **Purpose:** `DnsLogEntity.matchedRule`/`category` are nullable strings, so the UI re-parses them and cannot distinguish "no rule" from "unknown rule".
- **Functionality:** `RuleMatch` sealed type (`None`, `Custom(ruleId, type)`, `ListEntry(listId, category)`) at the domain boundary, with string columns kept for storage compatibility.
- **User Benefit:** The activity screen shows exactly which rule fired, without guesswork.
- **Technical Implementation:** Mapping at the repository boundary; UI renders typed data; storage unchanged so no migration risk.
- **Dependencies:** R01-F03.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Round-trip test (entity → domain → entity) for every rule kind; UI test rendering each variant.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F27 — No empty catch blocks, enforced

- **Purpose:** One catch currently discards its exception silently; that is the exact shape of a defect that survives for years.
- **Functionality:** The remaining empty catch becomes an explicit degraded state; a static check forbids new ones.
- **User Benefit:** Failures leave a trace instead of vanishing.
- **Technical Implementation:** Replace with `AppLog` at WARN (redacted) plus a typed state; extend `CodeAuditor` with rule CA-13 (no empty catch body in `app/src/main`).
- **Dependencies:** R02-F08, R01-F24.
- **Resource Impact:** None.
- **Privacy and Security:** Visible degradation beats silent unfiltered traffic.
- **Testing Requirements:** Fixture-driven auditor self-test; current tree passes.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F28 — Complexity budget with a ratchet

- **Purpose:** Nothing prevents a file or function from growing into the next `OptimizerScreen`.
- **Functionality:** detekt complexity thresholds per function/class with a baseline covering today's six god files; the baseline may only shrink.
- **User Benefit:** The codebase cannot silently regress toward unreviewable files again.
- **Technical Implementation:** `detekt` config with `CyclomaticComplexMethod`, `LongMethod`, `LargeClass`, `TooManyFunctions`; baseline XML committed; CI fails when a new entry appears.
- **Dependencies:** R01-F36.
- **Resource Impact:** CI only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Add a 200-line function in a scratch branch; CI fails; revert.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F29 — Extract the twenty longest functions

- **Purpose:** Long functions hide branching and make the packet path hard to verify; length is measurable, so the work can be finished rather than debated.
- **Functionality:** Identifies the 20 longest functions, extracts cohesive blocks into named functions/classes, and records before/after length in the refactor log (R02-F49).
- **User Benefit:** Each extracted block is separately testable and reviewable — a direct reduction in regression risk.
- **Technical Implementation:** Measure with a script; refactor one function per commit; no logic change; tests run per commit.
- **Dependencies:** R02-F28.
- **Resource Impact:** None.
- **Privacy and Security:** No effect if extraction is pure; any function touching DNS is reviewed by the byte-identical test.
- **Testing Requirements:** Suite green after each extraction; lengths recorded; screenshot parity for UI extractions.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F30 — Explicit API mode for `:core`

- **Purpose:** Without `explicitApi()`, Kotlin infers public visibility, so the module's API surface grows by accident.
- **Functionality:** Enables explicit API mode for `:core` (and later `:domain`), forcing visibility and return types to be stated.
- **User Benefit:** A deliberate, documented core API instead of an accidental one.
- **Technical Implementation:** `kotlin { explicitApi() }` in the module build file; fix modifiers compiler-by-compiler; the standalone harness compiles the same sources unchanged.
- **Dependencies:** R01-F01.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Module compiles in both Gradle and the standalone harness.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F31 — Remove ad-hoc singletons in favour of Hilt scope

- **Purpose:** Several `object` singletons hold runtime state (in-memory maps, counters), which makes tests order-dependent and hides lifecycle.
- **Functionality:** Stateful singletons become `@Singleton` classes with injected scope; genuinely stateless helpers stay `object`.
- **User Benefit:** Test isolation improves and state lifetime becomes explicit — fewer "works after restart" defects.
- **Technical Implementation:** Classify each `object` as stateless/stateful; migrate stateful ones; call sites unchanged via DI.
- **Dependencies:** R01-F11.
- **Resource Impact:** None.
- **Privacy and Security:** In-memory statistics that were silently shared across service restarts become explicit and resettable.
- **Testing Requirements:** Two-instance test proving no cross-test leakage; full suite green.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F32 — Standardise coroutine exception handling

- **Purpose:** Coroutine failures are handled differently in service, workers and ViewModels, so a failure can crash the app in one path and be invisible in another.
- **Functionality:** A single policy: supervisors for independent children, `CoroutineExceptionHandler` at scope roots that maps to `DomainError`, and no handler that swallows cancellation.
- **User Benefit:** Background failures surface as a status or a notice, never as an unexplained stop in protection.
- **Technical Implementation:** Scope factory in `:core`/`:app` providing supervisor + handler; replace `CoroutineScope(...)` construction sites; workers keep WorkManager retry semantics.
- **Dependencies:** R02-F09.
- **Resource Impact:** None.
- **Privacy and Security:** Prevents a silently dead monitoring coroutine from being reported as healthy.
- **Testing Requirements:** Test that a throwing child does not cancel siblings; test that cancellation is not reported as an error.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F33 — Batch database writes for statistics

- **Purpose:** Rows are inserted one at a time; on a busy device that is thousands of transactions per hour.
- **Functionality:** A `StatsWriter` buffers rows briefly and inserts in small batches inside one transaction, flushing on size, time or lifecycle stop.
- **User Benefit:** Lower battery use and less storage churn, with the same visible statistics.
- **Technical Implementation:** `@Insert` list DAO method; buffer bounded (e.g. 32 rows / 1 s); flush on `onPause`/service stop; crash-safe by accepting only full-batch atomicity.
- **Dependencies:** R01-F21, FX-02.
- **Resource Impact:** Positive: fewer transactions, less journal churn.
- **Privacy and Security:** Bounded buffer means no unbounded in-memory browsing data.
- **Testing Requirements:** Test that a crash between batches loses at most one batch and never corrupts totals; throughput comparison in a synthetic benchmark.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (verification needs an Android runtime).

### R02-F34 — Decompose `SettingsScreen` (948 lines) by section

- **Purpose:** One file renders every settings group, with per-section state mixed into one composable scope.
- **Functionality:** Splits into `ProtectionSection`, `DnsSection`, `PrivacySection`, `UpdatesSection`, `DataSection`, each taking only its state and callbacks.
- **User Benefit:** Settings changes become locally verifiable; a DNS setting change cannot accidentally affect the updates section.
- **Technical Implementation:** Extraction with parameters hoisted; the existing order and grouping preserved; no copy changes.
- **Dependencies:** R01-F06.
- **Resource Impact:** Lower recomposition scope.
- **Privacy and Security:** A privacy toggle's rendering is isolated from unrelated state changes.
- **Testing Requirements:** Screenshot parity; a Compose test per section asserting its controls render from its own state.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F35 — Decompose `IntelligenceScreen` (806 lines)

- **Purpose:** Findings list, evidence detail and filters live in one file, which is where the last-mile integration of the intelligence core would have to happen.
- **Functionality:** Splits into `FindingsList`, `FindingDetail`, `EvidenceRow`, `FilterBar`, driven by `IntelligenceUiState`.
- **User Benefit:** Makes the round-29/30 work (surfacing findings) a matter of wiring, not refactoring a 806-line screen.
- **Technical Implementation:** Extraction only; no new data sources in this item.
- **Dependencies:** R01-F07.
- **Resource Impact:** Lower recomposition scope.
- **Privacy and Security:** Evidence rendering is the place where observed/inferred/hypothesis labels must never be blurred; a small dedicated component makes that reviewable.
- **Testing Requirements:** Screenshot parity; a test asserting each evidence kind renders its own label.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F36 — One protection-mode resolution path

- **Purpose:** The active mode is derived both in the engine and in the UI, so the UI can display a mode the engine is not applying.
- **Functionality:** The engine publishes the applied mode; the UI renders exactly that value.
- **User Benefit:** Never see "Strict" while Standard rules are in force.
- **Technical Implementation:** `FilterRuleEngine` exposes the applied snapshot's mode; `SettingsSnapshot` remains the request; UI shows applied vs requested explicitly when they differ.
- **Dependencies:** R01-F43.
- **Resource Impact:** None.
- **Privacy and Security:** A user choosing the stricter mode must see when it is not in effect.
- **Testing Requirements:** Test where a mode change is applied and the UI state follows; test the transient mismatch rendering.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F37 — One statistics aggregation calculator

- **Purpose:** Session counters, daily stats and per-app tallies are aggregated in three places with slightly different rules, so the dashboard, activity screen and statistics screen can disagree.
- **Functionality:** A pure `StatsAggregator` producing every displayed number from one input set, with explicit definitions (what counts as blocked, how cached queries are counted, how rates handle zero).
- **User Benefit:** Every screen shows numbers that agree with each other.
- **Technical Implementation:** `core/stats/StatsAggregator.kt`; existing `AppBlockTally` becomes an input; UI call sites read the aggregator result.
- **Dependencies:** None.
- **Resource Impact:** None (one calculation instead of three).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Property tests for rate definitions and zero-denominator cases; cross-screen consistency test with a shared fixture.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F38 — Replace brittle message-string assertions with typed assertions

- **Purpose:** Tests compare human-readable messages, so improving the wording breaks unrelated tests and discourages honesty in copy.
- **Functionality:** Assertions target typed errors/reasons; message text is asserted once, in a dedicated presentation test.
- **User Benefit:** Copy can be improved (and localised) without a test avalanche.
- **Technical Implementation:** Audit tests asserting `message.contains(...)`; convert to `assertEquals(DomainError.Timeout, ...)`; keep one text test per user-facing message.
- **Dependencies:** R01-F22.
- **Resource Impact:** Test only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Suite green; count of message assertions in business tests must drop to zero (grep gate).
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F39 — Shared test data builders

- **Purpose:** Entities and snapshots are constructed inline with long argument lists, so adding a field edits dozens of tests.
- **Functionality:** Builders with sensible defaults (`dnsLog(blocked = true)`, `settings(mode = STRICT)`) in `:test-fixtures`.
- **User Benefit:** New tests are cheap to write, which is the precondition for the coverage this program needs.
- **Technical Implementation:** Kotlin DSL builders; migrate the tests that change most often first.
- **Dependencies:** R01-F48.
- **Resource Impact:** None.
- **Privacy and Security:** Builders contain no real user data — documented rule.
- **Testing Requirements:** Three migrated tests keep identical assertions.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F40 — Test-quarantine policy for flaky tests

- **Purpose:** A flaky test that is "known" but still fails CI teaches the team to ignore red builds, which is how real failures get merged.
- **Functionality:** A quarantined-test list with owner, reason and expiry; quarantined tests report separately and cannot be silently deleted.
- **User Benefit:** CI stays trustworthy, so a red build always means something.
- **Technical Implementation:** JUnit `@Tag("quarantine")` (or a Gradle filter) plus a Markdown register; CI fails if an entry expires.
- **Dependencies:** R01-F37.
- **Resource Impact:** CI only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** A deliberately failing quarantined test does not fail the main gate but is reported; an expired entry fails the build.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F41 — Checksum guard for golden fixtures

- **Purpose:** DNS/AXML fixtures can drift silently when regenerated, which would invalidate the evidence they provide.
- **Functionality:** Each fixture directory carries a checksum manifest; changing a fixture requires updating the manifest in the same commit, with the reason in the message.
- **User Benefit:** Test evidence stays meaningful over time.
- **Technical Implementation:** `sha256sum` manifest + a check in `build-standalone.sh`.
- **Dependencies:** None.
- **Resource Impact:** Test only.
- **Privacy and Security:** Prevents a "fix" that quietly relaxes a security fixture.
- **Testing Requirements:** Modify a fixture without the manifest; the suite fails.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F42 — Unit-suffix naming rule (`Ms`, `Bytes`, `Percent`)

- **Purpose:** Names such as `latency`, `timeout`, `size` appear with and without units, inviting millisecond/second mix-ups.
- **Functionality:** Enforce a suffix convention via detekt/ktlint custom rule for numeric fields and parameters; rename outliers.
- **User Benefit:** Time-unit defects (the most common cause of "sometimes waits forever") become reviewable at a glance.
- **Technical Implementation:** Naming rule + mechanical rename; no behaviour change.
- **Dependencies:** R01-F36.
- **Resource Impact:** None.
- **Privacy and Security:** A unit mix-up in the retention window would over- or under-retain private history; the convention makes it visible.
- **Testing Requirements:** Rule fires on a sample violation; codebase passes afterwards.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional — requires a custom detekt rule; the rename half is Verified.

### R02-F43 — Remove inverted boolean parameters

- **Purpose:** Parameters like `isNotBlocked` / `skipX = false` at call sites are readable-wrong and have caused inverted logic in every codebase that keeps them.
- **Functionality:** Replace with named enums or two explicit functions; audit boolean parameters with a misleading name.
- **User Benefit:** Fewer inverted-condition defects in filtering decisions.
- **Technical Implementation:** Grep for `is Not`/`no`/`skip`/`disable` boolean params; refactor one call-site cluster per commit.
- **Dependencies:** R02-F20.
- **Resource Impact:** None.
- **Privacy and Security:** An inverted privacy toggle is a serious defect class; naming and types reduce it.
- **Testing Requirements:** Behaviour identical (suite green); review checklist item.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F44 — Make optimiser copy match actual capabilities in code

- **Purpose:** The optimiser's text and its capability detection live in different places, so copy can promise something the API cannot do.
- **Functionality:** Recommendation objects carry the capability evidence that produced them; the UI renders copy only from an available capability.
- **User Benefit:** No "freed 2 GB" claim the app cannot substantiate.
- **Technical Implementation:** `Recommendation(capability, evidence, action)`; UI maps capability → existing string; unsupported capabilities render an availability notice.
- **Dependencies:** R02-F05.
- **Resource Impact:** None.
- **Privacy and Security:** Honesty about device capabilities is a product-safety requirement in this repository.
- **Testing Requirements:** Test that an unsupported capability never yields actionable copy; device check on a device lacking the API.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device verification).

### R02-F45 — KDoc coverage gate for public core API

- **Purpose:** `core` is well documented in places and undocumented in others; documentation drift is how "implemented" gets confused with "planned".
- **Functionality:** Every public declaration in `:core` carries KDoc stating purpose and, where relevant, what it explicitly does *not* claim.
- **User Benefit:** Readers — including future rounds — can tell guaranteed behaviour from assumption.
- **Technical Implementation:** detekt `UndocumentedPublicClass/Function` with a baseline; ratchet to zero.
- **Dependencies:** R01-F36.
- **Resource Impact:** None.
- **Privacy and Security:** Documented limitations are part of the honesty contract.
- **Testing Requirements:** detekt passes with no suppressions for new code.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F46 — Debug-only source set for inspection tooling

- **Purpose:** Debug utilities (`StrictMode`, inspector, verbose logging) risk leaking into release builds when they live in `main`.
- **Functionality:** Moves them to `src/debug`, with release builds unable to reference them by construction.
- **User Benefit:** No diagnostic surface in shipped builds.
- **Technical Implementation:** `src/debug/java` + a `DebugHooks` interface with a no-op release implementation.
- **Dependencies:** R01-F46, R01-F47.
- **Resource Impact:** Smaller release DEX.
- **Privacy and Security:** Removes a class of accidental information exposure in release.
- **Testing Requirements:** Release build asserts no debug classes (R8 mapping/grep); debug build retains the tools.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F47 — One notification-channel and notification-building path

- **Purpose:** Channel creation and notification construction are duplicated between service and UI, so text and importance can diverge.
- **Functionality:** A `NotificationFactory` owns channels, ids, importance and text templates; everything else requests a notification by kind.
- **User Benefit:** Consistent, correctly-prioritised notifications, and no duplicate channels after reinstall.
- **Technical Implementation:** Factory in `ui/notification` (needs `Context`), channels created idempotently; templates are string resources (R01-F05 dependency).
- **Dependencies:** R01-F05.
- **Resource Impact:** None.
- **Privacy and Security:** Text templates are reviewed once, so a domain name cannot slip into a notification.
- **Testing Requirements:** Test that creating channels twice yields no duplicates; test that notification text never contains a domain (fixture with a long hostile name).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F48 — Pure `TunnelPlan` for VPN configuration (testable without a device)

- **Purpose:** Tunnel addresses, routes, DNS servers, MTU and per-app exclusions are assembled inline inside the service, so the configuration that once carried an invalid IPv6 literal can only be checked by running the app.
- **Functionality:** A pure function builds a validated `TunnelPlan` (IPv4/IPv6 client addresses, /32 and /128 DNS routes, DNS servers, MTU, disallowed packages, own package always excluded) and reports specific errors for invalid inputs.
- **User Benefit:** Tunnel setup defects are caught in unit tests before a device ever runs them — the IPv6 class of bug becomes impossible to ship.
- **Technical Implementation:** `core/service/TunnelPlan.kt` producing plain data (`List<String>` addresses/routes) plus a validator that parses literals with `InetAddress`-free logic (or `java.net.InetAddress` in JVM, which the standalone harness supports); the service maps the plan onto `VpnService.Builder` unchanged.
- **Dependencies:** None; standard library only.
- **Resource Impact:** One small object per tunnel setup.
- **Privacy and Security:** Ensures only the DNS routes are added (never a default route) and that the app itself is always excluded from its own tunnel.
- **Testing Requirements:** Tests for: IPv4-only, dual-stack, IPv6 disabled, invalid literal rejection, duplicate package exclusion, self-exclusion always present, MTU sanity. **This item is implemented in this round — see the ledger.**
- **Priority:** Critical
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R02-F49 — Refactor log with before/after metrics

- **Purpose:** Refactors are currently invisible: no record of what moved, why, or what it improved.
- **Functionality:** `docs/refactors/` entries recording file/line counts, complexity, duplication and test status before and after each refactor.
- **User Benefit:** Reviewers can judge a refactor on evidence, and later rounds can avoid re-litigating settled work.
- **Technical Implementation:** One Markdown file per refactor with the metric commands used (so the numbers are reproducible).
- **Dependencies:** R02-F28, R02-F50.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Documentation review; numbers must be reproducible with the recorded commands.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R02-F50 — Quality metrics ratchet dashboard

- **Purpose:** There is no as-of-now record of size, complexity, warning count or duplication, so "we improved quality" cannot be checked.
- **Functionality:** A generated `docs/quality/METRICS.md` table (lines/file, largest files, warning counts, detekt findings, test count) refreshed by a script and required to improve monotonically for warning counts.
- **User Benefit:** Quality becomes a measured quantity with a direction, not an opinion.
- **Technical Implementation:** `tools/quality-report.sh` (wc/grep based, no new dependency) writing the table; CI step fails if warning counts increase.
- **Dependencies:** R01-F36, R02-F28.
- **Resource Impact:** CI only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Run twice: second run differs only where the code changed.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 02 gate self-check

| Gate | Result |
|---|---|
| Exactly 50 unique records | ✅ R02-F01 … R02-F50 |
| Duplicate check vs R01 and existing code | ✅ R01 fixed *structure* (modules, interfaces, state ownership); R02 fixes *code within* it. Items with partial overlap are explicitly scoped: R02-F03 adds protocol classes on top of R01-F41's seam; R02-F24/F25 separate parsing and precedence rather than proposing the (existing) matcher; R02-F06 extends the existing suffix table rather than replacing its semantics |
| Every claim of "today" verified | ✅ counts in the header table were measured with `grep`/`wc` on this commit; items that would have been fake (`GlobalScope`, `printStackTrace`, `TODO`) were **dropped** after measurement returned zero |
| Existing functionality protected | ✅ no DNS semantics change; R02-F03/F10/F36 carry explicit invariants |
| Dependencies identified | ✅ detekt/ktlint (Apache-2.0) are the only additions, both dev-only |
| Security / privacy reviewed | ✅ F03, F08, F09, F10, F23, F27, F36, F48 each name a concrete failure mode |
| Resource impact evaluated | ✅ F06, F09, F10, F33, F47 are net-positive; none adds a background wakeup |
| Testing criteria defined | ✅ every item names an executable check |
| Implementation status honest | ✅ 49 Proposed, **1 Implemented (F48)** — implemented means code + passing unit tests, not user-visible |

**Round 02 verdict:** complete as a plan, with one item (F48) implemented and verified in this round.
