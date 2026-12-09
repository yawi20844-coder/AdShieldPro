# Round 5 — Probe, live diagnostics and the list pipeline

**Commit:** `63881b4` · **Verified:** core-verification 684 passing / 0 failing (`b4d021e`) · android-verification success · android-build success

The plan for this round came from Round 4's own honesty note: three tested policies had no caller.
Two of them now do, and the list pipeline gained the rule that makes "atomic swap with automatic
rollback" a checked property instead of a UI caption.

| # | Addition | Kind | Backing |
|---|---|---|---|
| R5-01 | `ProbeQuery` — minimal, privacy-neutral DNS probe packet | core + tests, **used by the service** | `ProbeQueryTest` |
| R5-02 | Cold-start probe wired into the VPN start path | **live code** | `AdShieldVpnService.runColdStartProbe` |
| R5-03 | Probe verdict stops the app claiming protection it does not have | **live code** | `ResolverProbePolicy` (Round 4) |
| R5-04 | `DnsDiagnosticsSnapshot` surfaced through the ViewModel | **live code** | `AdShieldViewModel.dnsDiagnosticsText()` |
| R5-05 | DNS engine panel on About with a copy action | **UI** | `DnsDiagnosticsPanel` |
| R5-06 | `ListParseReport` — what one parse actually produced | core + tests | `ListPipelineTest` |
| R5-07 | `SwapDecision` — refuse a collapsed or error-page snapshot | core + tests, **used by the sync path** | `AdShieldRepository` |
| R5-08 | `AutoUpdateSchedule` — affordable sync interval | core + tests (not yet wired to WorkManager) | `ListPipelineTest` |
| R5-09 | `SourceParseBudget` — per-source entry cap from the heap | core + tests (not yet used by the parser) | `ListPipelineTest` |
| R5-10 | `ListConflictReport` — user rule vs bundled list, classified | core + tests (not yet surfaced) | `ListPipelineTest` |

## Behaviour that changed on a device

1. **"Protected" is now earned.** After the tunnel is established, the service resolves the
   *resolver's own host name* through the configured protocol. If nothing answers, the state
   becomes `ERROR` with the reason, which the Round 3 Home banner already renders, and the DNS path
   stays up in case the resolver recovers. The probe name is the provider's own host, so the probe
   discloses nothing about what the user browses.
2. **A bad list download can no longer shrink protection silently.** If an update parses to zero
   usable entries, to under 20% usable entries, or loses more than 70% of its entries (or collapses
   below 10 entries when it previously had more), the swap is refused. The existing rollback path
   then keeps the previous cache active and the source's status message shows the reason.
3. **Support gets counters, not history.** About gains a DNS engine panel (and a copy button) fed
   by the outcome ledger and cache occupancy: queries, cache hits, rejections, upstream failures,
   config errors, budget events, and cache use. It is assembled by `DnsDiagnosticsSnapshot`, whose
   own test asserts the block contains no domain-like token.

## Not wired, and labelled as such

`AutoUpdateSchedule`, `SourceParseBudget` and `ListConflictReport` have tests and no caller yet.
Each needs a decision outside this round's scope: the worker needs live constraints at schedule
time, the parser needs a cap parameter threaded through `FilterRuleEngine`, and the conflict report
needs a Rules-screen surface. Folding them in silently would have been the easy way to inflate the
count; they are carried over instead.

## Verification

- `core-verification`: **684 passed, 0 failed**.
- `android-verification`: unit tests + `lintRelease` + debug/release APKs — success.
- `android-build`: unit tests + debug/release APKs — success.

**Still not proven:** no device run. The probe's latency on a real network, the error banner
appearing correctly after a blocked resolver, and the swap refusal under a genuinely broken
upstream list have not been observed on hardware. The probe also adds one DNS round-trip to tunnel
start-up, which is expected to be 50–300 ms but is unmeasured.
