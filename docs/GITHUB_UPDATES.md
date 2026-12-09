# GitHub APK update flow

The app checks the latest published release in the GitHub repository configured as githubUpdateRepository (or environment variable GITHUB_UPDATE_REPOSITORY) when launched and periodically with WorkManager. Use your own public repository; do not point the app at the upstream BlockAds project. Android may delay background checks to save battery.

Configure the repository as OWNER/REPO in your local Gradle user properties or environment. The manual `production-release` workflow sets `githubUpdateRepository` to the repository running the workflow. Keep signing credentials private.

For each release:
1. Increase versionCode and versionName in app/build.gradle.kts.
2. Use a vMAJOR.MINOR.PATCH tag. This app maps that tag to MAJOR * 10000 + MINOR * 100 + PATCH (v2.2.0 is 20200).
3. Run the `production-release` workflow with `publish: false`. It builds a signed release APK with the same keystore used for the installed production app and opens a draft release.
4. Verify the draft APK/AAB checksums and test the APK as an upgrade over the installed production app.
5. Publish the reviewed GitHub Release (not prerelease) in your own configured repository.
6. Attach user-facing notes in the release body. The workflow attaches the APK, AAB, and `SHA256SUMS`; the app verifies the APK SHA-256 when GitHub provides it.
7. User confirms installation in Android's package installer. Android 8+ may ask to allow installs from AdShield Pro.

Older installed app copies must first install an updater-enabled APK manually.
## Release pipeline in this repository

Release APKs are built by the `android-build` GitHub Actions workflow (`:app:assembleRelease`,
which runs R8 + resource shrinking). The repository stores **no signing secrets** (GitHub's
secrets API is not available to this workflow's token), so CI produces an unsigned
`app-release-unsigned.apk` and the operator signs it locally:

```
node tools/sign-apk.mjs <unsigned.apk> <signed.apk> signing/adshield-release.jks <storepass> <keypass> adshield-release
```

`tools/sign-apk.mjs` produces JAR v1 + APK Signature Scheme v2 + v3 in one pass
(`npm install` inside `tools/` first). The keystore lives in `signing/` and is
gitignored: **back it up** — every future release must be signed with the same key or
Android will refuse to update the installed app. The JS keystore reader requires the
store password and key password to be identical.

## Version log

| Tag | versionCode | Date | Notes |
|---|---|---|---|
| v2.3.0 | 20300 | 2026-12-07 | v5 UI generation release: aurora shell, animated tab transitions, Home pull-to-refresh, staggered section entrances, animated list items, gradient nav hairline. Also ships the merged feature branch (Cronet DoH3, DNS hardening, Intelligence/optimizer surfaces) and tunnel stability fixes. Asset `AdShieldPro-2.3.0.apk`, SHA-256 `f13f7f7d3e08f883bd60f1c07c4719ee05dc79ff2139476f298109e4adf7714a`. **Signed with a fresh release key** (v2.2.6 key unrecoverable) — not installable as an in-place update over v2.2.6. |
| v2.2.6 | 20206 | 2026-12-07 | First GitHub Release of AdShield Pro. Asset `AdShieldPro-2.2.6.apk`, SHA-256 `21ebadb9ca48a52d8bcc0c66ba7991e2602ebdcba6e600a132daca4a86d5c06f`. Merged work streams: DNS engine fixes (cache poisoning of good entries, answer-set TTL, QNAME 0x20, DoT hostname verification, lookup coalescing), build repairs (Windows-only truststore killed every non-Windows build), bug-hunt test suites (336 tests), plus four defects that survived both suites (DNS ancestry boundary, anomaly-lead contradiction, coordinator budget/label honesty, brand-in-registrable-label reporting). |
