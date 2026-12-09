# Hardening verification review — 2026-12-08

## v2.3.2 merge candidate

Branch: `arena/a5dc1c8b-adshieldpro`
Verified commit: `f843c7c`
Version: `2.3.2` / `20302`

| Gate | Result | Evidence |
|---|---|---|
| Standalone JVM suite | **409 passed, 0 failed** | `CORE_TEST_RUN.md`; [core CI 48221030643](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48221030643) |
| DNS wire suite | **34 passed, 0 failed** | `android-build` run 48222710743, DNS wire-format step |
| Android unit tests | **PASS** | [run 48222710800](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48222710800), `:app:testDebugUnitTest` |
| Android release lint | **PASS** | Same run, `:app:lintRelease` |
| Debug APK | **PASS** | Same run, `:app:assembleDebug` |
| Release APK with R8/resource shrinking | **PASS** | Same run, `:app:assembleRelease` |
| Room migration against SQLite | **PASS** | [android-build run 48222710743](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48222710743) |

The Android verification build used a temporary CI-only keystore. It proves compilation,
unit tests, lint, R8, resource shrinking, and packaging, but it is **not** an operator-signed
production artifact. Device smoke testing and production signing remain release gates.

## Earlier pre-merge baseline

Branch: `arena/a5dc1c8b-adshieldpro`
Verified commit: `0f293a9169b3aa6e5a072e3bf89d7420236099b8`

## Release-blocking fixes completed

- Added conservative AI-reels/short-drama and social-video DNS profiles, plus an allow-only
  Playback Guard source with exact-name bundled-asset loading and upgrade seeding.
- Hardened DNS parsing/validation: one standard question, strict names and record framing,
  QCLASS/owner checks, malformed CNAME/TXT rejection, bounded UDP responses, and TCP-retry
  truncation for answers that do not fit the VPN MTU.
- Added bounded, protected multi-protocol upstream resolution with no encrypted-to-plaintext
  downgrade, validated endpoints, resolver-scoped caching, and protected custom-DoH bootstrap.
- Added a pure-JVM TCP DNS state machine with random server ISNs, wrapped sequence arithmetic,
  immediate ACKs, segmentation, retransmission, FIN/RST handling, bounded query draining, and
  per-tunnel flow isolation.
- Closed VPN lifecycle races: start/stop/pause/resume/reload publication is generation-guarded;
  stale finalizers cannot close or stop a replacement tunnel; reload works while STARTING; and a
  rapid Stop → Start cannot clear the replacement tunnel's persisted active flag.
- Serialized every custom-rule mutation through the same mutex and changed enable/disable to a
  targeted Room update so stale UI objects cannot overwrite unrelated rule fields.
- Added pure configuration import/restore validators. Restore revalidates raw patterns, IDs,
  timestamps, duplicate persistent IDs, rule limits, resolver settings, browser exceptions, and
  excluded packages before mutation. Text imports fail as one batch before partial insertion at
  the rule limit.
- Hardened browser same-site checks and cosmetic selector/injection behavior, including live
  setting updates and safe disabling.
- Required corroboration before curated HIGH/CRITICAL findings can auto-block; added age-gated
  young-domain burst detection and corrected anomaly suffix/entropy handling.
- Required trusted HTTPS update URLs and SHA-256 verification before atomic APK replacement.
- Replaced broad package enumeration with launcher-scoped package visibility.
- Replaced the partial suffix table with a pinned full Public Suffix List snapshot, including
  PRIVATE rules, wildcard rules, and exceptions.
- Removed the Windows-only `WINDOWS-ROOT` JVM truststore setting that prevented Gradle dependency
  resolution on Linux and CI.

## Verification executed

| Gate | Result | Evidence |
|---|---|---|
| Standalone JVM suite | **77 passed, 0 failed** | `.cache/standalone-all.log`; `CORE_TEST_RUN.md` |
| Core CI | **PASS** | [run 48106330160](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48106330160) |
| Android unit tests | **PASS** | [run 48104668914](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48104668914), `:app:testDebugUnitTest` |
| Android release lint | **PASS** | Same run, `:app:lintRelease` |
| Debug APK | **PASS** | Same run, `:app:assembleDebug` |
| Release APK with R8/resource shrinking | **PASS** | Same run, `:app:assembleRelease` |
| Diff/XML/asset checks | **PASS** | `git diff --check`; manifest/FileProvider XML parsed; profile assets validated |

The Android release build used a temporary CI-only keystore. This proves compilation, R8,
resource shrinking, and packaging, but it is **not** an operator-signed production artifact.

## Static checks retained

- Public Suffix List snapshot: 10,573 unique rules, exact match to upstream
  `public_suffix_list.dat` at commit
  `d5115742d9ef78a8a001a1b6f8b3daca82a58ed1`; source SHA-256
  `7b6d6a7f6c35e75a3aa4e79bb09ed93b43348d6199cba12c405b690f3b4f13b5`.
- Manifest check: no `QUERY_ALL_PACKAGES`; launcher `<queries>` visibility present.
- Bundled profile assets: 94 AI-reels, 48 social-video, and 32 Playback Guard rules; no duplicate
  or whitespace-containing rules and documented protected roots preserved.
- IPv4 DF packets remain accepted; MF and non-zero fragment offsets are rejected. IPv6 atomic
  fragments are accepted and non-atomic fragments are rejected.

## Remaining release gates

The project is **not yet release-ready** until all of the following are completed:

1. Device/emulator VPN regression run using `docs/verification/DEVICE_SMOKE_TEST.md`: establishment,
   revoke, pause/resume, reload, DoH/DoT/UDP, TCP DNS, browser filtering, updater, and package visibility.
2. Production artifact signed with the operator's release keystore through the manual
   `production-release` workflow and verified against the configured certificate digest.
3. Play Console policy/data-safety confirmation and release-track rollout.
4. Final performance measurements on stated hardware.

The release-safety gate in `docs/audit/ACCEPTANCE_GATES.md` therefore remains **not satisfied**.

## v3.2.0 follow-up

The v2.3.2 candidate above is historical. The v3.2.0 audit removed the encrypted-DNS plaintext
system fallback, made coalescing generation-safe, added strict IP and A/AAAA bootstrap validation,
and corrected restore, TCP idle expiry, wildcard accounting, updater staging and UI error handling.
The complete map and current CI references are in `docs/reports/V3_2_HARDENING.md`. Publication
remains blocked until the expanded device checklist and operator-signed artifact gates pass.
