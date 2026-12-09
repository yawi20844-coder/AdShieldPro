# AdShield Pro bug-hunt and hardening phases 1–15

Date: 2026-12-08 (UTC)  
Branch: `arena/a5dc1c8b-adshieldpro`  
Baseline: `445fdc511d47c1e09d0105702a5510317e72825e`

## Scope and evidence boundary

The reported problems were (1) the website **not loading**, (2) VPN/DNS behavior that was
not described precisely, and (3) a request for a larger 15-phase bug-hunting/hardening pass.
These are fifteen audit and hardening phases, not a claim that fifteen unrelated features
were added. A phase that found no defect is recorded as **pass**, rather than inventing a fix.

**Reproduction limits:** the deployed website returned HTTP content to the fetch tool, and the
checked-in source ran in jsdom before these changes. No browser trace or Android device
reproduction was supplied. Therefore the website work fixes a confirmed parser-blocking load
trap and adds recovery/verification; it does not claim a device-specific outage was observed.
Likewise, the VPN changes address concrete exception paths in code, not an unobserved OEM bug.
Device smoke testing and production signing remain mandatory release gates.

## Phase results

| Phase | Area | Result and concrete work | Verification |
|---|---|---|---|
| 1 | Website load-path reproduction | **Confirmed load trap.** The parser-blocking Google Fonts stylesheet could delay the inline UI script while CSS hid the header and hero. Source runtime otherwise passed in jsdom. | `node tools/website-smoke.mjs`; baseline HTML/script inspection. |
| 2 | Website progressive enhancement | **Fixed.** Fonts now load non-blockingly; an independent watchdog restores content if the UI script stalls; no-JS CSS exposes header/hero/reveals and hides the loader. | jsdom normal, reduced-motion, no-script, and forced-watchdog tests pass. |
| 3 | Website content/link integrity | **Fixed and gated.** Smoke test checks unique IDs, fragments, title, year, canonical repository links, and interactive demo scenario state. | `npm --prefix tools run test:website` passes; inline scripts pass `node --check`. |
| 4 | Website deployment/security | **Hardened.** Added root `vercel.json` selecting `docs/` as the static output and adding CSP, nosniff, frame, referrer, and permissions policies. Added website CI. | JSON parsed; smoke suite passes. Vercel deployment still requires the hosting project to pick up this branch. |
| 5 | VPN consent lifecycle | **Fixed.** Consent callback now safely re-checks `VpnService.prepare()` instead of allowing an OEM exception to escape the Activity callback. | Code audit; Android unit/lint/build gate required. |
| 6 | Foreground-service launch failures | **Fixed.** Start/stop/pause/resume/reload commands catch Android runtime launch-policy exceptions. Failed starts set `VpnStatus.ERROR` with recovery advice; service foreground promotion failures return without crashing. | `VpnStartFailureTest` covers background-start denial, permission denial, wrapped causes, and safe unknown errors. |
| 7 | Boot restoration resilience | **Fixed.** Boot/package-replacement receiver catches preference and foreground-start failures, logs non-sensitive exception types, finishes its `PendingResult`, and preserves the user's restoration preference. | Code audit; boot/device behavior remains a device-test item. |
| 8 | DNS provider privacy boundary | **Fixed.** Cross-provider encrypted fallback is now explicit opt-in (default false). Previously preset queries could be sent concurrently to Google/Quad9/AdGuard without that consent. Same-provider encrypted failover remains. | Model/default review; settings toggle and diagnostic copy reviewed. Device network behavior requires verification. |
| 9 | DNS failure observability | **Added.** Settings shows the last DNS outcome with categorized timeout/network/DNS/TLS/configuration failures and actionable advice. Raw exception messages are never displayed. | `DnsFailureDiagnosticsTest` covers classification, redaction, advice, and success formatting. |
| 10 | DNS retry/cache accuracy | **Fixed.** EDNS plain retry follows the transport that actually answered; cached entries record the real transport rather than the initial preference; validation failures retain a SERVFAIL-prefixed diagnostic instead of being labeled as healthy DoH/DoT. | Code audit and existing DNS protocol suite; Android resolver tests required. |
| 11 | DNS persistence and restore | **Fixed.** New fallback preference is written/read in DataStore and included by resolver backup serialization. Changing settings clears the DNS cache and stale diagnostic. | Backup round-trip fixture now sets the new field to true; Android unit tests required. |
| 12 | DNS packet/protocol regression audit | **Pass with existing coverage retained.** UDP/TCP framing, truncation, TCP flow lifecycle, query validation, and fail-closed behavior were not rewritten in this pass. | Existing core DNS suite; new diagnostics tests registered in the standalone runner. |
| 13 | Verification automation | **Hardened and passed.** Website checks are reproducible through `npm ci` and a dedicated workflow. Core diagnostics/start-failure tests are registered in the offline standalone suite. The auditor false positive found by CI was corrected with a regression test. | Website PASS; core 436/436 PASS; Android unit/lint/debug/release verification PASS. |
| 14 | Cross-component consistency | **Fixed.** About links use `yawi20844-coder/AdShieldPro`; README no longer mixes repositories or labels an old APK as current. README distinguishes source v3.2.0 from public v2.3.1. | Repository-wide stale-owner search; GitHub latest-release metadata checked (`v2.3.1`, `AdShieldPro-2.3.1.apk`). |
| 15 | Release and device acceptance | **CI gates passed; device/release acceptance remains pending.** Test-only APKs were built, but device/emulator smoke tests, operator signing, tag, and public release remain required. | CI run IDs/artifact IDs below; every item in the device matrix is still pending. |

## Local evidence

- `node tools/website-smoke.mjs`: **PASS** — 127,146-byte source document; unique IDs,
  fragments, runtime, demo interactions, reduced motion, no-script class, and watchdog recovery.
- `npm --prefix tools run test:website`: **PASS** (same suite through the documented command).
- `git diff --check`: **PASS**.
- Extracted inline scripts: `node --check` **PASS**.
- Latest public release metadata: `v2.3.1`, asset `AdShieldPro-2.3.1.apk`.

## CI evidence

- Website verification [`48279413900`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48279413900):
  **PASS**, including `npm ci` and the loading/link/interaction suite.
- Core verification [`48279846005`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48279846005):
  **PASS — 436 passed, 0 failed** at `0651c01758b43d9ab146b4877a9baf26c1e099f4`.
- Initial core run `48279413694` found one auditor false positive: CA-5 treated
  `import java.net.SocketTimeoutException` as a live `Socket`. The rule now matches exact class
  names and has a regression test proving exception imports are allowed while real socket/OkHttp
  imports are still rejected. The other 434 tests in that run passed.
- Android verification [`48279845991`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48279845991):
  **PASS** — JVM unit tests, release lint, debug assembly, and release R8 assembly at
  `0651c01758b43d9ab146b4877a9baf26c1e099f4`.
- Android build [`48279846048`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48279846048):
  **PASS** — DNS wire-format suite, Room migration check, debug/release APK assembly, APK inspection,
  and artifact upload. Test-only debug APK artifact: `adshield-pro-debug-apk`, ID `16272915058`
  (31,270,360 bytes). Verification bundle: `android-verification-35`, ID `16272381243`.
  These CI artifacts are **not** an operator-signed production release.
- A report-artifact download failed with the sandbox's known GitHub results EOF error; the workflow
  step conclusions and artifact metadata above are the evidence used. No device was attached.

## Device acceptance matrix (required before operator-signed release)

| Test | Expected result | Status |
|---|---|---|
| Cold-open website in a browser with Google Fonts blocked | Page content/header/hero visible; loader disappears | Pending browser/device |
| Cold-open website with JavaScript disabled | Content and download links readable | Pending browser/device |
| Toggle VPN on, approve consent, deny notification permission | VPN reaches CONNECTED; switch remains on; no crash | Pending Android device |
| Revoke/replace VPN, then try to start again | Actionable error/help; no crash; consent can be regained | Pending Android device |
| Force background-start denial | Error explains opening the app; no process crash | Pending Android device |
| Reboot with restoration enabled | Protection restores where Android permits, or defers without crashing | Pending Android device |
| Block configured DoH/DoT endpoint | Cross-provider traffic remains off by default; categorized diagnostic appears | Pending Android device/network |
| Opt into cross-provider fallback and block selected provider | Encrypted fallback works; UI identifies actual provider | Pending Android device/network |
| Change resolver, restart app, export/import backup | Preference and privacy opt-in survive; cache/diagnostic reset | Pending Android device |
| Large DNS answers, TCP DNS, Wi-Fi/mobile transition | No new resolution regressions | Pending Android device |

## Deployment note

`vercel.json` fixes the source/output contract and security headers, but this workspace cannot
change the Vercel project's Git-branch/deployment settings. The website fix becomes publicly
visible only after the configured Vercel project deploys the commit containing these changes.
Run `node tools/website-smoke.mjs --url https://adshieldpro-docs.vercel.app/` after deployment
to verify the live document.
