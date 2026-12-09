# AdShield Pro v3.2.0 correctness hardening

Target: `3.2.0` / versionCode `30200`. This update keeps the v2.3.1 intelligence features and the
v2.3.2 command-center UI, and fixes defects found by the release audit.

## Correctness and security fixes

| Area | Defect | Resolution / regression evidence |
|---|---|---|
| DNS coalescing | A late leader could publish into a replacement lookup; a completed leader could race slot release and create a second unowned leader. | Generation tokens now scope registration, waiting, completion and callbacks. Dispatcher release is token-checked. Tests cover stale leaders, completed-admission joins, idempotent finish, bounded floods, failure retry and callback reentrancy. |
| IP validation | Any colon-containing string was treated as IPv6; `1:2:3` and `::::` reached the platform parser. | Constrained numeric IPv6 syntax plus platform parsing; canonical dotted-quad IPv4 only (no octal/leading-zero ambiguity). Malformed IPv4/IPv6 regressions added. |
| Encrypted DNS | DoH/DoT fell back to the network's plaintext system resolver when encrypted candidates failed. | That fallback is removed. Encrypted failure produces SERVFAIL, as required by the master specification and privacy policy. The downgrade auditor now also detects a system-DNS helper inside an encrypted branch. |
| DoH bootstrap | Custom IPv6-literal endpoints were rejected; AAAA-only hostnames could not be bootstrapped. | Shared HTTPS endpoint validation accepts IPv4/IPv6 literals. Bootstrap queries A and AAAA, validates IDs/question/RCCODE, retries TCP and never performs a system lookup. |
| DNS TCP lifecycle | Idle flows disappeared without FIN/RST or retransmission state. | Idle established flows send FIN and remain tracked until ACK or retransmission exhaustion/RST. Pending or unacknowledged response data is never abandoned. Server-initiated FIN ACKs now close correctly. |
| Restore planning | A missing `customRules` array planned deletion of existing rules; nonpositive versions were accepted. | Missing arrays preserve rules and say so; an explicit empty array remains an intentional replacement. Versions must be in `1..SUPPORTED_VERSION`. |
| Restore persistence | Settings were validated, then the original unnormalized resolver was written to DataStore. | One normalized, validated portable snapshot is used for persistence and rollback inputs. |
| Filter parsing | Duplicate wildcard rules inflated counts and could prematurely hit safety limits. | Wildcards are deduplicated case-insensitively before counting and limit enforcement. A 2,002-line duplicate flood proves the 1,000-unique-wildcard limit is enforced correctly. |
| Updater | Concurrent downloads shared a `.part` file; publication could fall back to a non-atomic replace. | Each download gets a unique staging file. Only a verified file is atomically published; unsupported atomic moves fail closed. |
| Rules import/export UI | Export exceptions could escape a coroutine; import closed the dialog before reporting failure. | Both operations return `Result`, the dialog remains open on error, displays the reason and prevents concurrent submissions. |
| Paused tunnel | Reload briefly advertised STARTING/active protection and network changes skipped paused status/label updates. | Reload and network callbacks preserve PAUSED status; the tunnel retains paused passthrough with the new resolver. |
| Adaptive allowlist | An allowlisted site did not protect its subdomains from adaptive exact-domain rules. | Label-boundary subdomain coverage applies at proposal and decision time; lookalike suffixes remain unaffected. |
| APK assessment | Permission dedup/classification was case-sensitive despite comments claiming normalization. | Android permission names are deduplicated and classified case-insensitively while preserving the declared spelling in evidence. |
| Test quality | Jitter and D2 tests could pass without exercising their detector; suffix test used `.take(0)`. | Jitter uses one host with irregular intervals; D2 requires a report before checking evidence; suffix assertion examines the actual result. |

## Verification

- Standalone core gate: run [`48234138717`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48234138717)
  at `295c0c2` passed (exit 0): `SUMMARY passed=428 failed=0 elapsedMs=1401`.
- Android unit tests, release lint, debug APK and release/R8 APK: run
  [`48232616424`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48232616424) at
  `6f33f70` passed. Artifact `android-verification-27` (ID `16251241505`) contains the CI-key-signed
  packages and reports; it is for testing only, not distribution.
- Device checklist: `docs/verification/DEVICE_SMOKE_TEST.md` (expanded for v3.2.0).

## Release boundary

This report is not a publication approval. The documented release gate still requires device and
emulator/second-device smoke tests, an operator-key-signed APK/AAB, certificate continuity, and Play
Console policy declarations. The Android CI key is ephemeral and must never be distributed as the
production update. See `docs/RELEASE_RUNBOOK.md`.
