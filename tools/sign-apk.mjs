#!/usr/bin/env node
/**
 * Sign an APK with the operator's release key: JAR v1 + APK Signature Scheme v2 + v3,
 * in one pass, using the pure-JS apk_sign_ts library (no Android SDK needed).
 *
 * Usage:
 *   node tools/sign-apk.mjs <unsigned.apk> <signed.apk> <keystore.jks> <storepass> <keypass> <alias>
 *
 * The keystore is produced once per release channel with keytool (see
 * docs/BUILD_AND_SIGNING_GUIDE.md) and must be backed up: every future release has to
 * be signed with the SAME key or Android will refuse to update the installed app.
 *
 * Verification is delegated to apksigtool/apksigner afterwards; this script only signs.
 */
import { readFileSync, writeFileSync } from "node:fs";
import { ApkSigner, SigningKey, parseKeystore } from "apk_sign_ts";

const [inPath, outPath, ksPath, storePass, keyPass, alias] = process.argv.slice(2);
if (!inPath || !outPath || !ksPath || !storePass || !keyPass || !alias) {
  console.error("usage: sign-apk.mjs <in.apk> <out.apk> <keystore.jks> <storepass> <keypass> <alias>");
  process.exit(2);
}

const keystore = new Uint8Array(readFileSync(ksPath));
const entry = await parseKeystore(keystore, storePass, alias);

const signer = new ApkSigner({
  signingKey: SigningKey.fromPEM(entry.privateKey, entry.certificate, keyPass),
});

const apk = new Uint8Array(readFileSync(inPath));
const { signedApk } = await signer.sign(apk);
writeFileSync(outPath, signedApk);
console.log(`signed ${inPath} -> ${outPath} (${signedApk.length} bytes)`);
