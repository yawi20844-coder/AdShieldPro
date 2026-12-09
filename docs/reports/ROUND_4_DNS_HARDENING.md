# Round 4 — DNS engine hardening

**Commit:** `f589756` · **Verified:** core-verification 666 passing / 0 failing · android-build success · android-verification success (unit tests + `lintRelease` + debug/release APKs)

Ten additions. Six are new tested policies in `core/dns/`; four are changes inside the code that
actually serves DNS on the device. The split matters, so it is stated per item.

| # | Addition | Kind | Backing |
|---|---|---|---|
| R4-01 | `DnsOutcomeLedger` — outcome counters (accepted, cached, rejected, upstream-fail, config-error, budget-pressure) | core + tests | `DnsOutcomeLedgerTest` |
| R4-02 | Ledger wired into the resolver at every return point | **live code** | `UpstreamDnsResolver` |
| R4-03 | `CacheKeyComposition` — length-prefixed key that encodes the validation/EDNS guarantee | core + tests, **used by the resolver** | `CacheKeyCompositionTest` |
| R4-04 | Cache build-key now includes `validationArmed` and `ednsRequested` | **live code** | `UpstreamDnsResolver.resolve` |
| R4-05 | `CacheCapacityPolicy` — cache sized from the real heap, bounded 256…4096 | core + tests, **used at construction** | `CacheCapacityPolicyTest` |
| R4-06 | Per-app budget governor consulted on the VPN path, reset on release | **live code** | `QueryBudgetGovernor` (Round 1) |
| R4-07 | `ResolverConfigLint` — "will this actually resolve?", with real IPv4 octet range | core + tests (not yet called by the start path) | `ResolverConfigLintTest` |
| R4-08 | `ResolverProbePolicy` — cold-start READY / DEGRADED / FAILED before claiming protection | core + tests (not yet called) | `ResolverProbePolicyTest` |
| R4-09 | `DnsDiagnosticsSnapshot` — redacted engine block for support | core + tests (not yet surfaced) | `DnsDiagnosticsSnapshotTest` |
| R4-10 | Outcome snapshot + cache occupancy exposed from the resolver for the surfaces above | **live code** | `UpstreamDnsResolver.outcomeSnapshot()` / `cacheOccupancy()` |

## What changed in behaviour, precisely

- **Cache keys are stricter.** An answer fetched with validation off can no longer be served after
  validation is turned on, and an EDNS0 answer no longer mixes with a 512-byte-constrained one.
  Field values are length-prefixed, so a value containing `|` cannot collide with a different
  field combination.
- **Cache size is no longer a magic number.** A 512 MB device keeps fewer entries; a large-heap
  device keeps more, hard-bounded at 4096 so it cannot outweigh the app.
- **The resolver now counts what it did.** Accepted, cached, rejected, upstream-failed,
  config-error and budget-pressure are counted separately — "rejected" is never folded into
  "failed".
- **The VPN path consults the per-app budget.** It records pressure per UID and feeds diagnostics.

## Deliberate restraint: the budget is observed, not enforced

The governor can return `COALESCE` or `SUPPRESS`. Wiring `SUPPRESS` into a hard SERVFAIL would make
an app's burst look like a DNS outage, and this app's whole promise is that it does not break
things. So the VPN path records the verdict and lets the existing dispatcher/coalescer bound
concurrency. That is a smaller change than the roadmap line implied and is reported as such rather
than described as enforcement.

## Not wired yet, and labelled that way

`ResolverConfigLint`, `ResolverProbePolicy` and `DnsDiagnosticsSnapshot` have tests but no caller
in this round. Wiring the probe into the connection state machine is Round 5 work because it
changes when the app is allowed to say "protected" — that deserves its own verified change, not a
line slipped into a hardening commit.

## Verification and what it caught

- `core-verification`: **666 passed, 0 failed**.
- `android-build`: unit tests + debug/release APKs — success.
- `android-verification`: unit tests + **`lintRelease`** + debug/release APKs — success.

Three failures were real and fixed at the source, not by weakening assertions:

1. `ResolverConfigLint` accepted `1.1.1.999` as an IPv4 address: the regex checked shape, not
   range. Now each octet is parsed and must be 0–255.
2. `CacheCapacityPolicy` test assumed a 40 MB heap floors the cache; 2% of 40 MB is ~599 entries.
   The code was right, the expectation was wrong — corrected to a heap that genuinely floors.
3. The mid-range test used a heap that hits the 4096 ceiling; corrected to a heap that lands
   between the bounds.

**Still not proven:** no device run. The resolver changes are compile-, lint- and unit-test-verified
and the pure policies are covered, but real traffic on a phone (DoH failover timing, cache hit rate
under load, budget pressure during an app update storm) has not been measured.
