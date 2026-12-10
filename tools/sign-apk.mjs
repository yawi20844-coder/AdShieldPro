#!/usr/bin/env node
/**
 * Sign an APK with the operator's release key: JAR v1 + APK Signature Scheme v2 + v3,
 * in one pass, using the pure-JS apk_sign_ts library (no Android SDK needed).
 *
 * Usage:
 *   node tools/sign-apk.mjs <unsigned.apk> <signed.apk> <keystore.{jks,p12}> <storepass> <keypass> <alias>
 *   Or set ADSHIELD_KEYSTORE_PASSWORD, ADSHIELD_KEY_PASSWORD, and ADSHIELD_KEY_ALIAS in the environment.
 *
 * The keystore is produced once per release channel with keytool (see
 * docs/BUILD_AND_SIGNING_GUIDE.md) and must be backed up: every future release has to
 * be signed with the SAME key or Android will refuse to update the installed app.
 *
 * Verification is delegated to apksigtool/apksigner afterwards; this script only signs.
 */
import { readFileSync, writeFileSync } from "node:fs";
import { ApkSigner, SigningKey, parseKeystore } from "apk_sign_ts";

const [inPath, outPath, ksPath, storePassArg, keyPassArg, aliasArg] = process.argv.slice(2);
const storePass = process.env.ADSHIELD_KEYSTORE_PASSWORD || storePassArg;
const keyPass = process.env.ADSHIELD_KEY_PASSWORD || keyPassArg;
const alias = process.env.ADSHIELD_KEY_ALIAS || aliasArg;
if (!inPath || !outPath || !ksPath || !storePass || !keyPass || !alias) {
  console.error("usage: sign-apk.mjs <in.apk> <signed.apk> <keystore> [storepass] [keypass] [alias]");
  console.error("Alternatively set ADSHIELD_KEYSTORE_PASSWORD, ADSHIELD_KEY_PASSWORD, and ADSHIELD_KEY_ALIAS.");
  process.exit(2);
}

const keystore = new Uint8Array(readFileSync(ksPath));
// jks-js auto-detects JKS and PKCS#12 while converting the selected alias to PEM.
const entry = await parseKeystore(keystore, storePass, alias);
if (entry.alias !== alias) {
  throw new Error(`Key alias mismatch: expected ${alias}, found ${entry.alias}`);
}

const signer = new ApkSigner({
  signingKey: SigningKey.fromPEM(entry.privateKey, entry.certificate, keyPass),
});

const apk = new Uint8Array(readFileSync(inPath));
const { signedApk } = await signer.sign(apk);
writeFileSync(outPath, signedApk);
console.log(`signed ${inPath} -> ${outPath} (${signedApk.length} bytes)`);
