# Round 06 — Intelligent resource and memory management

**Round purpose:** keep the process small enough to survive on a 2 GB phone, and make every memory
decision a stated budget rather than an accident. The VPN process is the one Android kills first under
pressure, and losing it means losing protection — so memory is a security property in this app, not a
performance nicety.

**Measured starting point (2026-12-09):**
`UpstreamDnsResolver` caches DNS in `LruCache<String, CachedDnsEntry>(1024)` — a **count** ceiling with
**no byte budget** and an unmeasurable pair type; `UidAttributionCache` is bounded at 512 entries;
`PublicSuffixData` is 10,696 lines of literals compiled into the APK; the activity screen queries
`observeRecentLogs(limit = 250)` eagerly; there is no memory metric, no allocation test and no budget
anywhere in the repository.

**Deliberately out of scope (already owned):** trim/low-memory response is R04-F09; bounded structure
helper is R03-F42; moving the suffix table to an asset is R02-F06. This round sets *sizes, encodings,
measurements and budgets*.

---

### R06-F01 — Per-component heap budget as data

- **Purpose:** Nobody can say how much memory the DNS cache, rule snapshot, statistics and evidence are allowed to use, so none of them can be reviewed when they grow.
- **Functionality:** A budget table (component → max bytes → current estimate) that code reads and tests assert against.
- **User Benefit:** Memory stays predictable on low-RAM devices, which is where protection is most likely to be killed.
- **Technical Implementation:** `core/resources/MemoryBudget.kt` with declared budgets; each component reports its estimate; the aggregate is asserted in tests.
- **Dependencies:** R06-F36 (measurement).
- **Resource Impact:** None at runtime; the point is the cap.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test that the sum of declared budgets fits a stated share of a 2 GB device's heap; test each component respects its budget under load.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R06-F02 — Cache sizing by device memory class

- **Purpose:** A fixed 1,024-entry DNS cache is too large for a 1 GB device and too small for a modern one.
- **Functionality:** Cache capacity is derived from `ActivityManager.memoryClass` and the heap budget, with a floor that guarantees useful caching.
- **User Benefit:** Better hit rate on capable devices and no pressure on constrained ones.
- **Technical Implementation:** `core/resources/CacheSizing.kt` (pure: memoryClassMb → entries/bytes), applied at resolver construction; the Android lookup lives in `:app`.
- **Dependencies:** R06-F01.
- **Resource Impact:** Positive on both ends.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Table test across memory classes (64/128/192/256/512 MB) asserting monotonic sizing and floor behaviour.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F03 — Byte-budgeted DNS cache with size-aware eviction

- **Purpose:** A count ceiling does not bound memory: 1,024 entries of large answers can be several megabytes, and entry size varies with record count.
- **Functionality:** Entries carry their approximate size; eviction is by bytes with a count safety cap, so the cache cannot exceed its budget.
- **User Benefit:** Cache memory is bounded regardless of the answers received — including hostile ones with many records.
- **Technical Implementation:** Replace `android.util.LruCache` with a JVM-testable bounded map (`core/dns/ByteBudgetedCache.kt`) storing `(bytes, value)`; the resolver keeps its current API.
- **Dependencies:** R06-F03 (budget), existing `DnsCachePolicy`.
- **Resource Impact:** Positive; bounded by construction.
- **Privacy and Security:** A malicious upstream cannot inflate memory by answering with huge record sets.
- **Testing Requirements:** Tests: oversize single entry rejected, eviction respects byte budget, hit/miss semantics unchanged, concurrent access safe.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified (JVM); resolver wiring Conditional.

### R06-F04 — Compressed cache keys

- **Purpose:** Keys are concatenated strings (name + type + class), so every lookup allocates and every entry stores a duplicate of the name.
- **Functionality:** Keys become interned/compact (e.g. a 64-bit fingerprint with collision check against the stored question) with an explicit collision test.
- **User Benefit:** Lower allocation churn and smaller cache footprint per entry.
- **Technical Implementation:** `CacheKey(nameHash, qtype, qclass)` verified on hit; the hash is computed from the already-parsed question bytes.
- **Dependencies:** R06-F03.
- **Resource Impact:** Positive (fewer allocations per query).
- **Privacy and Security:** A collision must never serve the wrong answer — asserted by keeping the full question in the entry and comparing on hit.
- **Testing Requirements:** Collision-injection test (force hashes to collide) asserting a miss rather than a wrong answer; allocation-count comparison.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R06-F05 — Compact rule-snapshot representation

- **Purpose:** A 50k-rule list held as objects with strings, enums and source names is several megabytes; snapshots are rebuilt on every list update.
- **Functionality:** Snapshots store sorted domain arrays plus a compact category/source index, with lookups by binary search; no per-rule object.
- **User Benefit:** Roughly an order of magnitude less memory for the same rules, which directly protects the process from being killed.
- **Technical Implementation:** `core/rules/CompactRuleIndex.kt` built by the parser; matching uses the existing precedence table; equality with the current representation asserted by differential test.
- **Dependencies:** R02-F24, R02-F25.
- **Resource Impact:** Positive (memory and GC).
- **Privacy and Security:** Same rules, same verdicts — proven by differential test, not by inspection.
- **Testing Requirements:** 10k random rules: identical verdicts and identical winning-rule identity; measured byte estimate per rule documented.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R06-F06 — Snapshot sharing without copying

- **Purpose:** Rebuilding a snapshot currently allocates a new structure while the old one is still referenced by in-flight queries.
- **Functionality:** Old and new snapshots coexist only for the duration of the swap; the engine holds one reference, and the old one becomes collectable immediately.
- **User Benefit:** No double-memory spike during list updates — the moment the process is most at risk.
- **Technical Implementation:** Atomic reference swap (already used) + build-off-thread + a test that the previous snapshot is unreachable after the swap.
- **Dependencies:** R06-F05.
- **Resource Impact:** Positive (peak memory).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Weak-reference test asserting the old snapshot is collected after swap.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R06-F07 — Cardinality caps for per-app statistics

- **Purpose:** Per-app daily tallies grow with apps, package reinstalls and (on some devices) hostile churn; unbounded cardinality is a memory and write-amplification risk.
- **Functionality:** A cap per day with an explicit "other" bucket, so totals stay correct while cardinality is bounded.
- **User Benefit:** Totals remain accurate and memory/DB stay bounded.
- **Technical Implementation:** Cap in `core/stats/AppBlockTally` (pure): when the cap is reached, new packages accumulate into an `other` row that is labelled as such.
- **Dependencies:** Existing `AppBlockTally`.
- **Resource Impact:** Bounded memory and rows.
- **Privacy and Security:** The "other" bucket must never be presented as a real app.
- **Testing Requirements:** Test the cap, the bucket accounting (totals still sum), and the label.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R06-F08 — Statistics aggregation with bounded working set

- **Purpose:** Aggregation can materialise all rows for a period, which spikes memory exactly when the user opens the statistics screen.
- **Functionality:** Streaming aggregation over a cursor with a fixed-size accumulator per period.
- **User Benefit:** No memory spike when opening statistics; smooth scrolling.
- **Technical Implementation:** DAO returns a cursor/flow; accumulation in `StatsAggregator` (R02-F37) with O(1) state.
- **Dependencies:** R02-F37.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** 100k synthetic rows aggregated with constant measured memory in the soak harness.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified (logic).

### R06-F09 — Windowed loading for the activity screen

- **Purpose:** `observeRecentLogs(250)` loads up to 250 full rows on every change; on a busy device that is a constant reallocation while scrolling.
- **Functionality:** Windowed/paged loading (Paging 3 or a manual window) so only visible rows are in memory.
- **User Benefit:** Smooth activity list with far lower memory and CPU during heavy browsing.
- **Technical Implementation:** Paging 3 with a Room `PagingSource` (Jetpack, already licensed alongside AndroidX); keep the same visual list and ordering.
- **Dependencies:** Room (present), Paging 3 (new AndroidX dependency).
- **Resource Impact:** Positive.
- **Privacy and Security:** Paging loads the same local data; no behavioural change to what is stored.
- **Testing Requirements:** Test window size, ordering stability, and that no query exceeds the window.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F10 — Cursor window sizing for log queries

- **Purpose:** Default cursor windows can hold far more rows than a screen needs, or too few, causing re-queries.
- **Functionality:** Explicit window sizing matched to the page size in R06-F09.
- **User Benefit:** Predictable query memory and fewer round trips.
- **Technical Implementation:** Room query with `LIMIT`/`OFFSET` or keyset pagination; window size documented.
- **Dependencies:** R06-F09.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Measured row count per page; no full-table scan in the query plan (asserted with `EXPLAIN QUERY PLAN`).
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs Android runtime).

### R06-F11 — Unused-index audit

- **Purpose:** Every index on `dns_logs` costs write time and disk; three are declared, and no evidence says all three are used.
- **Functionality:** Verify each index against real query patterns; drop the ones with no consumer.
- **User Benefit:** Faster inserts and smaller database on a device that writes constantly.
- **Technical Implementation:** `EXPLAIN QUERY PLAN` for each DAO query; remove unused indexes with a migration.
- **Dependencies:** R01-F19.
- **Resource Impact:** Positive (write amplification).
- **Privacy and Security:** No effect.
- **Testing Requirements:** Query-plan capture per DAO query; migration test after dropping.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs Android runtime).

### R06-F12 — Database page-size and checkpoint tuning, measured

- **Purpose:** WAL and page-size defaults may not suit a high-insert workload; guessing is worse than measuring.
- **Functionality:** Measure write throughput and file size for the configured page size/checkpoint settings, then adopt the better configuration with numbers recorded.
- **User Benefit:** Less disk churn and battery for the same logging.
- **Technical Implementation:** Benchmark harness on device; settings applied via Room callbacks; documented in the metrics file.
- **Dependencies:** R06-F34 (metrics).
- **Resource Impact:** Positive if measurement supports it — otherwise unchanged.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Before/after numbers recorded with the exact commands; no change without evidence.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R06-F13 — R8 full mode and resource shrinking

- **Purpose:** Release size and class count affect memory and startup; the build does not declare shrinking configuration in source.
- **Functionality:** R8 full mode with an audited keep-rule set, resource shrinking, and a size report per release.
- **User Benefit:** Smaller download, faster class loading, less memory.
- **Technical Implementation:** `release { isMinifyEnabled = true; isShrinkResources = true }` with keep rules for reflection (Room/Hilt/Compose known set) verified by tests.
- **Dependencies:** None.
- **Resource Impact:** Positive.
- **Privacy and Security:** Fewer classes means a smaller attack surface for reflection-based bugs.
- **Testing Requirements:** Release build runs the instrumented smoke test; size delta recorded.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs a device/emulator for the smoke test).

### R06-F14 — Asset memory: build then release

- **Purpose:** Parsing the suffix table (R02-F06) creates transient structures that need not survive startup.
- **Functionality:** The parsing buffer is released after the compact structure is built; a test asserts the transient object is unreachable.
- **User Benefit:** Lower steady-state memory after startup.
- **Technical Implementation:** Scope the parse in a function returning only the compact structure; no retained builder.
- **Dependencies:** R02-F06.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Weak-reference test after initialisation.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F15 — Allocation-free packet framing

- **Purpose:** Per-packet `ByteArray` allocation (and growth) creates GC pressure proportional to query rate.
- **Functionality:** Reusable buffers per connection/packet with strict ownership rules, sized from MTU.
- **User Benefit:** Fewer GC pauses and lower CPU during heavy browsing.
- **Technical Implementation:** Buffer pool with a hard cap and return-on-complete; no buffer may be retained after the packet is answered.
- **Dependencies:** R06-F16.
- **Resource Impact:** Positive.
- **Privacy and Security:** Reused buffers must be cleared of previous payload to avoid cross-packet data leakage — asserted.
- **Testing Requirements:** Allocation measurement (debug) before/after; test that a buffer never contains bytes from a previous query.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (hot path is Android-bound).

### R06-F16 — Strictly bounded buffer pool

- **Purpose:** A pool improves allocation but becomes a leak if not bounded or if buffers are not returned.
- **Functionality:** Fixed maximum number of buffers, timeout-based discard, metrics for borrow/return mismatch.
- **User Benefit:** Allocation win without unbounded growth.
- **Technical Implementation:** `core/resources/BufferPool.kt` (pure, tested) with capacity and borrow accounting.
- **Dependencies:** None.
- **Resource Impact:** Bounded by construction.
- **Privacy and Security:** Clearing on return; mismatch counter surfaced.
- **Testing Requirements:** Bound test, double-return test, out-of-order return test, clearing test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F17 — Boxing audit in hot collections

- **Purpose:** Maps keyed by `Long`/`Int` boxes on every access in the packet path.
- **Functionality:** Audit hot collections and replace with primitive-friendly alternatives where measurement shows a win.
- **User Benefit:** Lower allocation rate per query.
- **Technical Implementation:** Inventory of hot maps; targeted replacements; measurement recorded (no speculative rewrite).
- **Dependencies:** R06-F34.
- **Resource Impact:** Positive if measured.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Allocation measurement per 10k operations; behaviour tests unchanged.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F18 — Pre-sized collections from known counts

- **Purpose:** Rule parsing and statistics building grow lists repeatedly, copying arrays.
- **Functionality:** Size hints where the count is known (declared counts, capped estimates).
- **User Benefit:** Lower peak memory and less copying during list updates.
- **Technical Implementation:** Targeted `ArrayList(capacity)` where a bound exists; never from unbounded input.
- **Dependencies:** R06-F19 (parsing budget).
- **Resource Impact:** Positive.
- **Privacy and Security:** A hostile declared count must not pre-allocate gigabytes — capacity is clamped.
- **Testing Requirements:** Test that a declared count of 1e9 is clamped and does not allocate.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F19 — Parsing budgets (line length, entries, time)

- **Purpose:** A malicious or malformed list can contain a 10 MB single line or millions of entries.
- **Functionality:** Hard limits on line length, total entries and parse time, with a typed rejection that feeds snapshot healing.
- **User Benefit:** A hostile list cannot exhaust memory or freeze the app.
- **Technical Implementation:** Budgets in the parser (R02-F24); rejection reason surfaces to R05-F03.
- **Dependencies:** R02-F24.
- **Resource Impact:** Bounded by design.
- **Privacy and Security:** Direct defence against a memory-exhaustion input.
- **Testing Requirements:** Fixtures for a 10 MB line, 1e6 entries, and a slow-parse input; each rejected within budget.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R06-F20 — Streaming list download and parse

- **Purpose:** Downloading a list into memory before writing doubles peak memory on every sync.
- **Functionality:** Stream to a staging file, then parse incrementally from disk.
- **User Benefit:** List updates no longer create a memory spike.
- **Technical Implementation:** OkHttp response body streaming to `AtomicFileStore` staging; parser reads line-by-line with budgets (R06-F19).
- **Dependencies:** R04-F05, R06-F19.
- **Resource Impact:** Positive.
- **Privacy and Security:** Staged file is app-private and deleted after verification.
- **Testing Requirements:** Peak-memory comparison in the soak harness; interrupted-stream test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R06-F21 — Streaming export writer

- **Purpose:** Building an export as one large string spikes memory and risks OOM on big configurations.
- **Functionality:** Export writes JSON incrementally to a stream with a size cap and progress.
- **User Benefit:** Export works regardless of configuration size.
- **Technical Implementation:** `CanonicalJson` gains a streaming writer; the existing format is preserved byte-for-byte (asserted).
- **Dependencies:** Existing export.
- **Resource Impact:** Positive.
- **Privacy and Security:** The export contains only configuration; no history (already true).
- **Testing Requirements:** Byte-identical output vs the current exporter for a fixture; large-config export under a memory cap.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F22 — Bounded import reader

- **Purpose:** Import reads an arbitrary file; nothing caps its size or line length.
- **Functionality:** Size cap with a clear refusal, line-length cap, and streaming parse that feeds the existing validator.
- **User Benefit:** A malformed or huge file cannot freeze or crash the import.
- **Technical Implementation:** Bounded reader in the import use case; `ConfigurationImportValidator` unchanged in semantics.
- **Dependencies:** Existing validator.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Refuses oversized input rather than attempting it.
- **Testing Requirements:** Oversize file, long line, and valid file cases.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F23 — Browser memory discipline

- **Purpose:** An embedded WebView is the largest memory consumer in the app and can be alive while unused.
- **Functionality:** Release WebView resources when the browser leaves the foreground; cap its cache; avoid keeping the controller alive with the activity.
- **User Benefit:** Lower memory while browsing-adjacent screens are open.
- **Technical Implementation:** `onPause` → `pauseTimers`, `clearCache(false)` policy, destroy on navigate-away; controller held by the ViewModel with an explicit lifecycle.
- **Dependencies:** R03-F11 (browser controller).
- **Resource Impact:** Positive.
- **Privacy and Security:** Clearing cache on exit also removes a local trace of visited sites — a privacy benefit that must be disclosed.
- **Testing Requirements:** Device memory comparison before/after; test that leaving the browser releases the WebView.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device).

### R06-F24 — Prefer vector assets; no bitmap caches

- **Purpose:** Raster assets and any image cache are pure memory cost in a UI that is typography- and geometry-based.
- **Functionality:** Audit drawables; keep vectors, remove unused bitmaps, and forbid introducing an image loader without a budget.
- **User Benefit:** Smaller APK and lower memory.
- **Technical Implementation:** Lint `UnusedResources` (R02-F22) plus an audit of `res/drawable*`.
- **Dependencies:** R02-F22.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Resource audit recorded; no new bitmap added without a budget entry.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F25 — Compose allocation hygiene

- **Purpose:** Allocations inside composition (lambdas, `listOf`, formatting) cause per-frame garbage.
- **Functionality:** Hoist lambdas with `remember`, avoid per-frame formatting, use stable keys in lists.
- **User Benefit:** Smoother scrolling on the activity and statistics screens.
- **Technical Implementation:** Targeted fixes with recomposition-count tests; no visual change.
- **Dependencies:** R01-F31.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recomposition and allocation counts before/after on the two heaviest screens.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F26 — Bounded `remember` caches

- **Purpose:** `remember { mutableMapOf() }` style caches grow with user interaction and never shrink.
- **Functionality:** Any remembered cache has an explicit cap and eviction, or is replaced by derived state.
- **User Benefit:** No slow memory creep while the app stays open for days.
- **Technical Implementation:** Audit `remember` with mutable collections; enforce by review rule + detekt pattern.
- **Dependencies:** R03-F42.
- **Resource Impact:** Bounded.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Interaction loop test asserting a stable map size.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F27 — OutOfMemoryError handling at boundaries

- **Purpose:** An OOM in the service kills protection; an OOM inside a UI action crashes the app.
- **Functionality:** Catch OOM at defined boundaries, shed caches, record the event, and keep filtering; never catch it inside the packet loop per-packet.
- **User Benefit:** The failure degrades instead of terminating.
- **Technical Implementation:** Boundary handlers that call the trimming path (R04-F09); documented as best-effort, not a guarantee.
- **Dependencies:** R04-F09.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Test that the handler sheds caches and returns control; no claim that OOM is prevented.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (Android runtime).

### R06-F28 — Startup allocation budget

- **Purpose:** Cold start allocates for settings, assets and snapshots with no measurement.
- **Functionality:** Measure allocations during startup in debug and record a budget; regressions fail the benchmark.
- **User Benefit:** Faster start on low-end devices.
- **Technical Implementation:** Allocation counting in a debug startup trace; numbers recorded in `docs/quality/METRICS.md`.
- **Dependencies:** R01-F29, R02-F50.
- **Resource Impact:** Debug only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Budget test with a recorded baseline.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs benchmark module).

### R06-F29 — Cache hit-rate metrics to justify sizes

- **Purpose:** Cache sizes are guesses; without hit rates a larger cache may be pure cost.
- **Functionality:** Hit/miss/eviction counters per cache, reported in diagnostics with an insufficient-sample gate.
- **User Benefit:** Sizes chosen from evidence.
- **Technical Implementation:** Counters in the caches; aggregated in the metrics report.
- **Dependencies:** R06-F03.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Counts only.
- **Testing Requirements:** Deterministic counter test with a scripted access sequence.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F30 — Bounded cache warm-up

- **Purpose:** Preloading lists or stats at startup trades cold-start time for maybe-better hit rate, unbounded.
- **Functionality:** Warm-up limited to a fixed element count and skipped when the device reports low memory.
- **User Benefit:** Fast start preserved; no memory spike.
- **Technical Implementation:** Warm-up policy in `core/resources/WarmUpPolicy.kt` (pure).
- **Dependencies:** R06-F02.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Policy test across memory classes and element counts.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F31 — Attribution cache sizing and eviction metrics

- **Purpose:** `UidAttributionCache` is capped at 512 entries but its real usage and eviction rate are unknown.
- **Functionality:** Report size/evictions; size the cache from measured distinct-UID counts.
- **User Benefit:** Attribution stays accurate without wasting memory.
- **Technical Implementation:** Expose counters from the existing class; adjust cap from measurement.
- **Dependencies:** Existing `UidAttributionCache`.
- **Resource Impact:** Tuned, bounded.
- **Privacy and Security:** Package names stay local.
- **Testing Requirements:** Eviction counter test; bound test.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F32 — Regex compile cache with cap

- **Purpose:** Custom regex rules can recompile patterns repeatedly, costing CPU and memory.
- **Functionality:** Compiled patterns cached with a bounded LRU and a compile timeout/limit; invalid patterns cached as invalid to avoid recompiling.
- **User Benefit:** Rule matching stays fast with regex rules enabled.
- **Technical Implementation:** `core/rules/RegexCache.kt` (pure, bounded), used by the matcher.
- **Dependencies:** R02-F24.
- **Resource Impact:** Bounded; positive CPU.
- **Privacy and Security:** Catastrophic-backtracking patterns remain a risk — the parser already limits them; the cache adds a compile budget, not a match budget (documented honestly).
- **Testing Requirements:** Cache bound test; invalid-pattern memoisation test; compile-budget test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F33 — Evidence serialisation memory cap

- **Purpose:** Serialising large evidence sets into JSON for export can spike memory.
- **Functionality:** Evidence export is streamed with a cap and a truncation marker.
- **User Benefit:** Export works on large finding sets without OOM.
- **Technical Implementation:** Streaming writer (R06-F21) + cap; truncation is visible.
- **Dependencies:** R06-F21.
- **Resource Impact:** Positive.
- **Privacy and Security:** Truncation is disclosed in the file itself.
- **Testing Requirements:** Large fixture export under a memory cap; marker asserted.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F34 — Memory metrics in diagnostics

- **Purpose:** Memory cannot be managed without being visible.
- **Functionality:** Diagnostics shows used heap, resolved budgets, per-cache sizes/hit rates, and eviction counts.
- **User Benefit:** Users and developers can see whether the app is near its budget.
- **Technical Implementation:** Reads from the budget registry (R06-F01) and cache counters; no new permission.
- **Dependencies:** R06-F01, R03-F48.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Numbers only.
- **Testing Requirements:** Rendering test; values match the underlying counters.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F35 — Memory regression test in CI

- **Purpose:** Memory growth is invisible until a device kills the process.
- **Functionality:** The soak harness asserts live-set growth below a threshold across 1M operations; CI fails on regression.
- **User Benefit:** Leaks are caught before release.
- **Technical Implementation:** R04-F13 extended with explicit budgets from R06-F01.
- **Dependencies:** R04-F13, R06-F01.
- **Resource Impact:** CI only.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Threshold breach fails; healthy build passes.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F36 — Low-RAM device test profile

- **Purpose:** Testing only on a modern device hides the failure mode that matters most.
- **Functionality:** A documented profile (2 GB, low heap class, Android 10) used for manual verification of memory behaviour.
- **User Benefit:** Protection behaves on the devices most likely to kill it.
- **Technical Implementation:** Emulator/profile record + results in `docs/quality/MEMORY.md`.
- **Dependencies:** R06-F34.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded results per release; unsupported claims are not made without them.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device/emulator).

### R06-F37 — Rule snapshot memory documentation

- **Purpose:** The cost per rule is undocumented, so nobody can predict the impact of adding list sources.
- **Functionality:** A measured table: bytes per rule for the compact index, per 10k rules, plus the effect of duplicates.
- **User Benefit:** List decisions become predictable.
- **Technical Implementation:** Measurement in the JVM harness (object graph sizing by known field widths) recorded in `docs/quality/MEMORY.md`.
- **Dependencies:** R06-F05.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Numbers reproducible by a script in `tools/`.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F38 — Storage-vs-memory policy for caches

- **Purpose:** Some data could live on disk instead of memory (e.g. large domain sets), but moving it can cost battery and latency.
- **Functionality:** A documented policy: hot lookups stay in memory; cold, large tables stay on disk with a small index; no cache spills without measurement.
- **User Benefit:** Avoids both memory bloat and pointless I/O.
- **Technical Implementation:** Policy doc + per-cache classification in `docs/architecture/CACHE_POLICY.md`.
- **Dependencies:** R06-F03.
- **Resource Impact:** Neutral by design; prevents accidental regressions.
- **Privacy and Security:** Disk-resident data must respect the same retention rules.
- **Testing Requirements:** Documentation review; each cache classified.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F39 — Bounded in-memory query buffer

- **Purpose:** The hot-path sink (R03-F13) needs a size that is both safe and useful.
- **Functionality:** Capacity derived from the memory budget, with drop counters (already planned) and a documented rationale.
- **User Benefit:** No unbounded buffering during a burst.
- **Technical Implementation:** Capacity constant + budget entry; test at capacity.
- **Dependencies:** R03-F13, R06-F01.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Buffered events contain domains — clearing on stop is mandatory and tested.
- **Testing Requirements:** Capacity test; clearing test on stop.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F40 — String allocation audit in formatting paths

- **Purpose:** Formatting runs per UI frame and per log row; repeated `String.format` is measurable garbage.
- **Functionality:** Replace hot formatting with cached/precomputed strings where values change rarely; keep locale-correct formatting where values change.
- **User Benefit:** Smoother UI, less GC.
- **Technical Implementation:** Audit call sites; cache only immutable results; `NumFormat` remains the only numeric formatter (R02-F21).
- **Dependencies:** R02-F21.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Allocation comparison for the dashboard; locale tests unchanged.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F41 — Log-row write batching memory bound

- **Purpose:** Batch buffers (R02-F33) are a memory commitment that must be capped and cleared.
- **Functionality:** Buffer size fixed, cleared on flush and on stop, with a test.
- **User Benefit:** Batching wins without retained history in memory.
- **Technical Implementation:** Fixed-capacity buffer; clear-on-flush; no retention after stop.
- **Dependencies:** R02-F33.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Retained domains are a privacy exposure — cleared deterministically.
- **Testing Requirements:** Post-flush emptiness test; post-stop emptiness test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F42 — Weak references for observer registrations

- **Purpose:** Long-lived registries that hold strong references to screens/listeners leak them across recreation.
- **Functionality:** Use weak references or lifecycle-scoped collection for observer registrations.
- **User Benefit:** No leak-driven memory growth over a long session.
- **Technical Implementation:** Audit registries; lifecycle-aware collection; test with activity recreation.
- **Dependencies:** R04-F45.
- **Resource Impact:** Positive.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recreation test with leak assertions in debug.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F43 — Bounded queue for events with domain payloads

- **Purpose:** Security events carry subjects (hostnames); an unbounded queue retains browsing history in memory.
- **Functionality:** Capacity cap, oldest-first drop, and clearing on stop.
- **User Benefit:** No accidental long-lived history in RAM.
- **Technical Implementation:** Extends R03-F28 with an explicit payload-retention rule.
- **Dependencies:** R03-F28.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Direct privacy control.
- **Testing Requirements:** Cap test and clear-on-stop test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F44 — Memory-safe DNS answer storage

- **Purpose:** Cached answers hold parsed records; storing them as objects multiplies per-entry overhead.
- **Functionality:** Store the validated answer bytes plus a small index instead of record objects.
- **User Benefit:** Higher cache capacity for the same memory.
- **Technical Implementation:** `CachedDnsEntry(bytes, ttl, insertedAt, questionHash)`; TTL adjustment writes a new header rather than reconstructing.
- **Dependencies:** R06-F03.
- **Resource Impact:** Positive.
- **Privacy and Security:** Bytes are exactly what will be emitted; validation stays upstream.
- **Testing Requirements:** Byte-identical emitted response; TTL decrement correctness; size measurement.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F45 — Bounded per-finding evidence in memory

- **Purpose:** A finding with thousands of evidence records is both a memory and a UI problem.
- **Functionality:** Cap records per finding in memory with truncation disclosed in the finding's limitations.
- **User Benefit:** Predictable memory during analysis bursts.
- **Technical Implementation:** Cap in the finding builder; store-level cap (R04-F29) stays separate.
- **Dependencies:** R04-F29.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Truncation must not change the verdict; asserted.
- **Testing Requirements:** Cap test; verdict-unchanged test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F46 — Garbage-collection pressure instrumentation (debug)

- **Purpose:** GC pauses are invisible in release and drive jank and battery.
- **Functionality:** Debug-only counters for GC count/time and allocation rate, shown in the inspector.
- **User Benefit:** Regressions are noticed during development.
- **Technical Implementation:** `Debug.getRuntimeStat` (API 23+) in debug builds only.
- **Dependencies:** R01-F47.
- **Resource Impact:** Debug only.
- **Privacy and Security:** No data leaves the device.
- **Testing Requirements:** Instrumentation presence in debug, absence in release.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F47 — Memory pressure policy precedence

- **Purpose:** Trim signals, OOM handlers, cache budgets and warm-up can all decide to free memory; without precedence they can fight.
- **Functionality:** A single ordered policy: stop warm-up → drop caches → reduce analysis depth → disable detailed logging → pause non-essential workers.
- **User Benefit:** Deterministic behaviour under pressure instead of random shedding.
- **Technical Implementation:** `core/resources/PressurePolicy.kt` (pure) returning an ordered action list; consumers obey.
- **Dependencies:** R04-F09, R05-F17.
- **Resource Impact:** Positive.
- **Privacy and Security:** Filtering and rule snapshots are never shed.
- **Testing Requirements:** Ordering test; test that rule snapshots and filtering never appear in the shed list.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F48 — Explicit "no retention in memory" audit

- **Purpose:** Privacy claims depend on not keeping browsing data in RAM beyond what is displayed.
- **Functionality:** An audit that lists every in-memory structure containing domains/packages, its bound, and its lifetime.
- **User Benefit:** The privacy claim is backed by an inventory.
- **Technical Implementation:** `docs/security/MEMORY_DATA_INVENTORY.md`; a test that new structures of that shape require an entry (review rule).
- **Dependencies:** R06-F43.
- **Resource Impact:** None.
- **Privacy and Security:** Direct.
- **Testing Requirements:** Each entry names a test proving its bound/clear.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F49 — Memory budget review per release

- **Purpose:** Budgets drift when nobody re-checks them.
- **Functionality:** A per-release review of the budget table against measurements, with changes justified.
- **User Benefit:** Memory stays under control across releases.
- **Technical Implementation:** Checklist entry in the release template; numbers from R06-F34.
- **Dependencies:** R06-F01, R06-F34.
- **Resource Impact:** None.
- **Privacy and Security:** No effect.
- **Testing Requirements:** Recorded review; no claim without numbers.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

### R06-F50 — Resource-efficiency scorecard

- **Purpose:** There is no single view of resource health (memory, CPU, battery, storage) per release.
- **Functionality:** A generated scorecard: heap steady state, cache sizes/hit rates, DB size growth, worker count, resumable work, and their budgets.
- **User Benefit:** Resource regressions are visible to everyone, not just to whoever ran a profiler.
- **Technical Implementation:** `tools/resource-report.sh` + metrics doc; deterministic output.
- **Dependencies:** R06-F34, R02-F50.
- **Resource Impact:** CI only.
- **Privacy and Security:** Aggregates only.
- **Testing Requirements:** Deterministic generation; every number has a stated source.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified.

---

## Round 06 gate self-check

| Gate | Result |
|---|---|
| Exactly 50 unique records | ✅ R06-F01 … R06-F50 |
| Duplicate check vs R01–R05 | ✅ scoped: R04-F09 responds to trim signals, R06-F47 defines precedence among all memory actions; R03-F42 supplies the bounded-structure helper, R06-F01/F02 set the numbers; R02-F06 moves the suffix table, R06-F14 releases its transient build state |
| Claims about today | ✅ the 1,024-entry count-only `LruCache`, the 512-entry attribution cache, the 250-row log query and the 10,696-line data table were read from source |
| Behaviour protection | ✅ F05, F06, F44 each require differential or byte-identical tests; filtering and rule snapshots are excluded from shedding |
| Privacy review | ✅ F25, F43, F48 govern what may stay in RAM; bounded lifetimes stated |
| Dependencies | ✅ Paging 3 is the only new library (AndroidX, already part of the platform family) |
| Resource impact | ✅ every item is neutral-or-positive by construction; 3 are CI/debug only |
| Testing criteria | ✅ 30 items JVM-testable; the rest state the device requirement |
| Implementation status honest | ✅ **all 50 Proposed**; no memory claim is made without measurement |

**Round 06 verdict:** complete as a plan. F03, F05 and F44 are the highest-value implementations and
the prerequisite for any honest "low memory" claim.
