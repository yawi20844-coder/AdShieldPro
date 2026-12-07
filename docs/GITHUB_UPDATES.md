# GitHub APK update flow

The app checks the latest published release in the GitHub repository configured as githubUpdateRepository (or environment variable GITHUB_UPDATE_REPOSITORY) when launched and periodically with WorkManager. Use your own public repository; do not point the app at the upstream BlockAds project. Android may delay background checks to save battery.

Configure the repository as OWNER/REPO in your local Gradle user properties or environment. Keep signing credentials private.

For each release:
1. Increase versionCode and versionName in app/build.gradle.kts.
2. Use a vMAJOR.MINOR.PATCH tag. This app maps that tag to MAJOR * 10000 + MINOR * 100 + PATCH (v2.2.0 is 20200).
3. Build a signed release APK with the same keystore used for the installed production app.
4. Publish a GitHub Release (not draft or prerelease) in your own configured repository.
5. Attach one release APK asset and add user-facing notes in the release body. The app verifies the APK SHA-256 when GitHub provides it.
6. User confirms installation in Android's package installer. Android 8+ may ask to allow installs from AdShield Pro.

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
| v2.2.6 | 20206 | 2026-12-07 | First GitHub Release of AdShield Pro. Asset `AdShieldPro-2.2.6.apk`, SHA-256 `21ebadb9ca48a52d8bcc0c66ba7991e2602ebdcba6e600a132daca4a86d5c06f`. Merged work streams: DNS engine fixes (cache poisoning of good entries, answer-set TTL, QNAME 0x20, DoT hostname verification, lookup coalescing), build repairs (Windows-only truststore killed every non-Windows build), bug-hunt test suites (336 tests), plus four defects that survived both suites (DNS ancestry boundary, anomaly-lead contradiction, coordinator budget/label honesty, brand-in-registrable-label reporting). |
