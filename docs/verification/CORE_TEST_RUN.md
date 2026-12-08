# Core verification run

**Date:** 2026-12-08
**Commit:** `0f293a9169b3aa6e5a072e3bf89d7420236099b8`
**Command:** `tools/build-standalone.sh`
**Environment:** JDK 17 runtime, Kotlin compiler 2.0.21, no Gradle, no Android SDK, no network.

```text
SUMMARY passed=77 failed=0 elapsedMs=1183
```

The same commit passed the `core-verification` GitHub Actions workflow as run
[48106330160](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48106330160).

## Suites included

| Area | Suite |
|---|---|
| Intelligence core, adversarial lab, auditor, PSL, typosquatting, APK/SBOM/crypto checks | `CoreIntelligenceTest` |
| DNS codec/validator, IPv4/IPv6 framing, TCP DNS state, resolver validation, updater integrity | `DnsProtocolHardeningTest` |
| AI-reels profile | `AiReelsFilterProfileTest` |
| Social-video profile | `SocialVideoFilterProfileTest` |
| Playback Guard safety profile | `VideoPlaybackGuardTest` |
| Custom allow/block precedence and bounded wildcard matching | `FilterRuleEnginePrecedenceTest` |
| Restore/import validation, identity checks, duplicate IDs, atomic limit failure | `ConfigurationImportValidatorTest` |
| Portable resolver/site/package validation and collection limits before mutation | `ConfigurationSettingsValidatorTest` |

## What this proves

- The platform-free production sources compile with the project-matching Kotlin version.
- All 77 labelled, adversarial, and boundary regression tests pass.
- Configuration restore revalidates raw rule patterns before any Room/DataStore mutation.
- Text imports ignore comments/malformed lines and fail as one batch before partial insertion when
  the 10,000-rule limit would be exceeded. Portable resolver, browser-exception, and app-package
  settings are also validated before any Room mutation.

## What this does not prove

- Android runtime behaviour such as VPN establishment, socket protection, TUN packet flow,
  WorkManager, UI behaviour, or device performance.
- Production signing, Play Console policy approval, or release publication.
- General real-world detection accuracy; the bundled calibration sample remains below the
  documented 100-sample reporting threshold.

Android compilation, unit tests, lint, debug packaging, and release/R8 packaging are tracked
separately in `HARDENING_STATIC_REVIEW.md`.
