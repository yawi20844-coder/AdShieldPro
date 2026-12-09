# Round 7 — Cleanup budgets, bounded scans and readable history

**Commit:** `2bb4922` · **Verified:** core-verification 709 passing / 0 failing · android-verification success (unit tests + `lintRelease` + debug/release APKs) · android-build success

The junk cleaner could already refuse protected paths and stay inside cleanable roots. What it could
not do was bound *itself*: an unbounded directory walk, a background run with no ceiling, a list
sorted only by size, and a history that was a list of numbers with no summary.

| # | Addition | Kind | Backing |
|---|---|---|---|
| R7-01 | `CleanupBudgetGuard` — soft budget for background runs, hard ceiling for any run | core + tests | `OptimizerPoliciesTest` |
| R7-02 | Guard wired into `executeJunkClean`, result reported in the record | **live code** | `SystemOptimizerEngine` |
| R7-03 | `CleanupValueScore` — size, age and safety, with confirmation penalised | core + tests | `OptimizerPoliciesTest` |
| R7-04 | Candidates ordered by value instead of by size | **live code** | `scanJunkFiles` |
| R7-05 | `RamPressureAdvice` — graded, honest memory guidance | core + tests | `OptimizerPoliciesTest` |
| R7-06 | Advice appended to the RAM boost result | **live code** | `optimizeRam` |
| R7-07 | `CleanHistoryDigest` — runs, days, totals, best run | core + tests | `OptimizerPoliciesTest` |
| R7-08 | Digest shown above the recent-cleaning list | **UI** | `OptimizerScreen` |
| R7-09 | `ScanBudget` (20 000 files / 4 000 folders) bounds both walks | core + tests | `OptimizerPoliciesTest` |
| R7-10 | `scanTruncated` on the report, with a spoken reason in the UI | **live code** | `JunkScanReport`, ViewModel |

## Behaviour that changed

- A scheduled clean that would touch more than 2 000 files or 2 GB stops at the budget and says so
  in the record's summary; a run over 5 000 files / 5 GB is refused outright, interactively or not.
- Deep scan stops walking after 20 000 files, marks the report truncated, and the UI says the
  totals are a lower bound — rather than appearing to have scanned everything.
- The list is ordered by what removal is worth: a 400 MB video that needs confirmation no longer
  sits above a hundred safe cache files.
- The boost result now carries graded advice ("memory is getting tight", what to close, and the
  explicit statement that AdShield will not kill other apps), plus a two-line digest of cleaning
  history ("4 clean-ups on 3 days recovered 812.4 MB across 96 files. Best run: 402.1 MB.").

## Correctness note

An earlier draft of this round planned a "keeper policy" for duplicate files. Inspecting
`findDuplicateFilesBySha256` showed it already returns only the second-and-later copies of each
hash, so a keeper policy would have been a duplicate feature with a risk of changing which copy
survives. It was dropped and replaced with `ScanBudget`, which the code genuinely lacked.

## Honest limits

- `RamPressureAdvice` reports Android's own numbers; it does not measure per-app memory and does not
  attempt to reclaim memory owned by other processes.
- The scan budget is a fixed constant, not scaled to device size. On a 4 GB phone with a very large
  Downloads folder, Deep Scan will still stop early and say so.
- No device run: the truncated-scan notice, the budget refusal and the ordering change are
  compile-, lint- and unit-test-verified, not observed on hardware.
