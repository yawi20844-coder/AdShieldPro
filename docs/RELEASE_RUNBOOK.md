# Production release runbook

The `production-release` GitHub Actions workflow is the only supported path for creating an
operator-signed AdShield Pro release. It runs the standalone core gate, Android unit tests,
release lint, APK/AAB packaging, signature verification, certificate pinning, and checksum
creation before opening a draft GitHub release. GitHub exposes `workflow_dispatch` workflows from
the default branch, so merge this branch to `main` before expecting the manual action to appear.

## 1. Complete the device smoke test

Install the debug APK from a successful `android-verification` run and complete
`docs/verification/DEVICE_SMOKE_TEST.md`. Do not start the production release until that checklist
passes on at least one physical device and one emulator or a second device.

## 2. Configure GitHub Actions secrets

The replacement PKCS#12 key in the ignored local `signing/` directory was generated only after
explicit approval. It is a new signing identity: a v3.2.0 APK signed with it will not update the
currently published v2.3.1 APK in place. Users must uninstall the old package before installing
this release, and Play Console may require a key reset or a new app listing. Back up the keystore
securely before publishing; never commit it.

In the repository's **Settings → Secrets and variables → Actions**, add:

| Secret | Value |
|---|---|
| `ADSHIELD_KEYSTORE_BASE64` | Base64-encoded production keystore |
| `ADSHIELD_KEYSTORE_PASSWORD` | Keystore password |
| `ADSHIELD_KEY_ALIAS` | Release key alias |
| `ADSHIELD_KEY_PASSWORD` | Release key password |
| `ADSHIELD_RELEASE_CERT_SHA256` | SHA-256 digest of the release signing certificate |

Generate the values locally without committing the keystore:

```bash
base64 -w0 signing/adshield-release.p12
keytool -list -v -storetype PKCS12 -keystore signing/adshield-release.p12 -alias adshield-release
```

The generated `signing/github-actions-secrets.txt` contains the values (including the Base64 keystore)
needed for the five secrets. It is private and gitignored; copy values directly into GitHub Settings,
never into source files or chat.

Copy the certificate `SHA256` value into `ADSHIELD_RELEASE_CERT_SHA256`. The workflow rejects an
APK signed by any certificate that does not match this digest.

## 3. Create a draft release

Open **Actions → production-release → Run workflow** and enter:

- `tag`: the exact app version, for example `v2.3.2`
- `notes`: user-facing release notes
- `publish`: leave **false** for the first run

The workflow refuses a tag that does not match `versionName` in `app/build.gradle.kts`. It also
refuses to overwrite an existing GitHub release.

## 4. Verify the draft artifacts

Download the draft release assets and verify:

```bash
sha256sum -c SHA256SUMS
```

Confirm the APK installs as an upgrade over the previous production release without uninstalling
it. This proves the production key matches the existing Play signing key. Confirm the version
name/code, update repository, and release notes before publishing the draft.

## 5. Publish and submit to Play

- Publish the reviewed GitHub draft release, or rerun the workflow with `publish: true` only after
  the draft assets have been reviewed.
- Upload `AdShield-Pro-<tag>.aab` to the appropriate Google Play release track.
- Complete the remaining Play Console declarations in `docs/GOOGLE_PLAY_RELEASE_CHECKLIST.md`.
- Roll out to closed testing first, monitor crash-free rate and VPN regressions, then promote to
  production.

## Rollback

If a release regresses, halt the Play rollout and publish the previous known-good AAB/APK from
the release archive. Do not re-sign an older build with a different key; Android and Google Play
require upgrade continuity with the original production certificate.
