# Hardening static review — 2026-12-08

Branch: `arena/a5dc1c8b-adshieldpro` (uncommitted working tree)

## Scope completed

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
- Hardened browser same-site checks and cosmetic selector/injection behavior, including live
  setting updates and safe disabling.
- Required corroboration before curated HIGH/CRITICAL findings can auto-block; added age-gated
  young-domain burst detection and corrected anomaly suffix/entropy handling.
- Required trusted HTTPS update URLs and SHA-256 verification before atomic APK replacement.
- Replaced broad package enumeration with launcher-scoped package visibility.
- Replaced the partial suffix table with a pinned full Public Suffix List snapshot, including
  PRIVATE rules, wildcard rules, and exceptions.

## Static checks executed

- `git diff --check`: clean.
- Android manifest and update FileProvider XML: parsed successfully as XML.
- Bundled profile assets: 94 AI-reels, 48 social-video, and 32 Playback Guard rules; new assets
  have no duplicate or whitespace-containing rules and preserve the documented protected roots.
- Public Suffix List snapshot: 10,573 unique rules, exact match to upstream
  `public_suffix_list.dat` at commit
  `d5115742d9ef78a8a001a1b6f8b3daca82a58ed1`; source SHA-256
  `7b6d6a7f6c35e75a3aa4e79bb09ed93b43348d6199cba12c405b690f3b4f13b5`.
- Public-suffix algorithm cases checked independently for `github.io`, `co.uk`, `com.ph`,
  wildcard `*.ck`, and exception `city.kawasaki.jp`.
- Manifest check: no `QUERY_ALL_PACKAGES`; launcher `<queries>` visibility present.
- Gradle wrapper executable bit restored.

## Not executed / release blockers

The sandbox has no `java`, `javac`, `kotlinc`, Android SDK, `ANDROID_HOME`, or
`ANDROID_SDK_ROOT`. Therefore none of the following was run, and no passing result is claimed:

- `./gradlew testDebugUnitTest`
- `tools/build-standalone.sh`
- Android lint / assemble / signing
- Device or emulator VPN, DoH/DoT bootstrap, TCP DNS, browser, updater, and package-visibility
  regression runs

The release-safety gate in `docs/audit/ACCEPTANCE_GATES.md` remains **not satisfied** until the
JVM/Android suites and device checks pass and a signed artifact is produced.
