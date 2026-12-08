# Core verification run

**Date:** 2026-12-08
**Commit:** `b9c406615c7255ed5ab67bcff331f14c65219b1b`
**Command:** `tools/build-standalone.sh`
**Environment:** JDK 17 runtime, Kotlin compiler 2.0.21, no Gradle, no Android SDK, no network.

```text
SUMMARY passed=74 failed=0 elapsedMs=1181
```

The same commit passed the `core-verification` GitHub Actions workflow as run
[48100577427](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48100577427).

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

## What this proves

- The platform-free production sources compile with the project-matching Kotlin version.
- All 74 labelled, adversarial, and boundary regression tests pass.
- Configuration restore revalidates raw rule patterns before any Room/DataStore mutation.
- Text imports ignore comments/malformed lines and fail as one batch before partial insertion when
  the 10,000-rule limit would be exceeded.

## What this does not prove

- Android runtime behaviour such as VPN establishment, socket protection, TUN packet flow,
  WorkManager, UI behaviour, or device performance.
- Production signing, Play Console policy approval, or release publication.
- General real-world detection accuracy; the bundled calibration sample remains below the
  documented 100-sample reporting threshold.

Android compilation, unit tests, lint, debug packaging, and release/R8 packaging are tracked
separately in `HARDENING_STATIC_REVIEW.md`.
