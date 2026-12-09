# Round 12 — Intelligence that states what it proves

**Commits:** `11a3dba` (round), `ee9c83d` (fix) · **Verified:** core-verification 760 passing / 0 failing · android-verification success (unit tests + `lintRelease` + debug/release APKs) · android-build success

A security screen that calls an observation a "threat" is lying to its user. This round adds the
machinery to keep the app honest: provenance, decay, calibration, false-positive handling, lookalike
clustering, freshness and source weighting.

| # | Addition | Kind | Backing |
|---|---|---|---|
| R12-01 | `IndicatorProvenance` — distinct-source corroboration, first/last sighting | core + tests | `ThreatIntelPolicyTest` |
| R12-02 | `ReputationDecay` — 45-day half-life with a stated band | core + tests | `ThreatIntelPolicyTest` |
| R12-03 | `ConfidenceCalibration` — four bands; "confirmed" needs corroboration *and* a failure | core + tests | `ThreatIntelPolicyTest` |
| R12-04 | `FalsePositivePolicy` — review → demote → pause, 7-day window, never a silent unblock | core + tests | `ThreatIntelPolicyTest` |
| R12-05 | `LookalikeCluster` — turns separate lookalike warnings into one campaign finding | core + tests | `ThreatIntelPolicyTest` |
| R12-06 | `IntelFreshnessWindow` — per-kind expiry (72h malware, 30 days trackers) | core + tests | `ThreatIntelPolicyTest` |
| R12-07 | `IntelAssessment` — composes the above, lowers the band when evidence is old | core + tests | `ThreatIntelPolicyTest` |
| R12-08 | `SourceReputation` — trust from confirmations, breakage reports and staleness | core + tests | `ThreatIntelPolicyTest` |
| R12-09 | Intelligence screen shows the calibrated band with its wording | **live UI** | `IntelligenceScreen` |
| R12-10 | Every filter source states how much weight its age still deserves | **live UI** | `FiltersScreen` |

## The rules that matter

- **"Confirmed" is not reachable by volume alone.** Two distinct sources *and* a concrete failure
  are required. A user's own breakage report forces the band down to *Observation* — the app
  prefers the user over its own conclusion.
- **Old evidence lowers the verdict.** A corroborated indicator at 50 hours falls from *Confirmed*
  to *Indicative*; past the kind's window it becomes *Observation* with the reason "too old to act
  on without a new sighting".
- **Corroboration counts sources, not sightings.** Four lists that copied one another count once.
- **Trust orders evidence; it never lowers a block.** `SourceReputation` produces a label and a
  reason, and `weightedCorroboration` caps the sum at 5.

## Bug caught by CI

`LookalikeCluster` first keyed buckets on the *whole* host, so `gооgle.com` and `gооgle.net` landed
in two clusters of one member each — the campaign case this feature exists for. Clustering now uses
the brand label before the suffix. The test asserted one cluster with two members and failed
honestly until the code matched.

## Honest limits

- The calibration inputs available on a device are modest: corroborating source count comes from
  the source list, concrete failures from rejected answers, behavioural signals from leads. There is
  no server-side reputation feed, and the report does not pretend there is.
- `FalsePositivePolicy` and `SourceReputation` are tested and **not yet wired** to a report button or
  a persisted counter; wiring them needs storage and a UI action, which is Round 19 territory.
- `LookalikeCluster` clusters only what the user actually visited in the private browser; it is not
  a feed scanner.
- No device run.
