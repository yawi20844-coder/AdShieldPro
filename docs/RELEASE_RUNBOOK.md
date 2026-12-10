# Production release runbook

The preferred `production-release` GitHub Actions workflow builds signed APK/AAB artifacts and
verifies them before creating a draft release. If repository secret administration is unavailable,
the APK-only local-signing route below attaches an APK to a draft, then uses the workflow's
`signing_mode: local-apk` path to verify its certificate, package ID, and version with Android's
`apksigner` before making the release public. The manual route does not produce an AAB for Google Play.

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

## 3. APK-only local-signing route when Actions secret administration is unavailable

The `production-release` workflow also supports `signing_mode: local-apk`. This route uses the
locally generated PKCS#12 keystore, so it does not require the private key to be uploaded to GitHub.
The APK is still verified on a GitHub runner with Android `apksigner`; the workflow pins the exact
verified APK SHA-256, signing certificate, package ID, and app version before publishing. The
unsigned APK came from successful build run `48514549146` (source commit
`d139c834b157e3113468334b6ede77a7460dd785`). Merge the workflow change to the default branch
before dispatching it; manual workflows use the default-branch definition.

1. Install the release helper dependencies with `npm ci --prefix tools`.
2. Set the signing values from the private, gitignored `signing/github-actions-secrets.txt` in your
   local shell, then sign the CI-produced unsigned APK:

   ```bash
   set -a
   source signing/github-actions-secrets.txt
   set +a
   node tools/sign-apk.mjs signing/app-release-unsigned.apk signing/AdShield-Pro-v3.2.0.apk \
     signing/adshield-release.p12
   ```

3. Create a draft GitHub release containing exactly that APK, targeting the verified source commit:

   ```bash
   gh release create v3.2.0 signing/AdShield-Pro-v3.2.0.apk \
     --draft --target d139c834b157e3113468334b6ede77a7460dd785 \
     --title "AdShield Pro v3.2.0" \
     --notes "Fresh installation required: this release uses a new signing identity."
   ```

4. Run **Actions → production-release** with `tag=v3.2.0`, the final notes, `signing_mode=local-apk`,
   and `publish=true`. The runner verifies v2/v3 signatures and the certificate before attaching
   `SHA256SUMS` and publishing. This route publishes an APK only; it does not create a Play AAB.

The generated signing bundle and `github-actions-secrets.txt` contain private key material. Keep
both backed up securely and never commit or share them.

## 4. Create a draft release (CI-signed APK/AAB route)

Open **Actions → production-release → Run workflow** and enter:

- `tag`: the exact app version, for example `v3.2.0`
- `notes`: user-facing release notes
- `publish`: leave **false** for the first run

The workflow refuses a tag that does not match `versionName` in `app/build.gradle.kts`. It also
refuses to overwrite an existing GitHub release.

## 5. Verify the draft artifacts

Download the draft release assets and verify:

```bash
sha256sum -c SHA256SUMS
```

This v3.2.0 replacement key does not match the certificate on the currently published APK.
Do not test it as an in-place upgrade: Android will reject that update. To test a fresh install,
remove the old package first (which removes its local app data). Confirm the package ID, version,
update repository, and release notes before publishing.

## 6. Publish and submit to Play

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
