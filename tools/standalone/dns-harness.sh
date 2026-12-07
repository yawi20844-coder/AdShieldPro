#!/usr/bin/env bash
# Compiles the real DNS wire layer (engine/dns, Android-free parts) plus its tests on a bare JVM.
# IpPacketFraming/DnsPacketCodec have no Android imports, so they can be verified without an SDK.
# UpstreamDnsResolver does import android.util.LruCache and okhttp, so it is excluded here and is
# covered by the Android unit-test task instead.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
KOTLINC="${Kotlin:-kotlinc}"
JAVA="${JAVA_BIN:-java}"
OUT="${OUT:-/tmp/omnishield-dns}"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
"$KOTLINC" -nowarn -d "$OUT/classes" \
  "$ROOT/tools/standalone/junit-shim/org/junit/JUnitShim.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/IpPacketFraming.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/DnsPacketCodec.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/dns/DnsPacketWiringTest.kt" \
  "$ROOT/tools/standalone/DnsTestRunner.kt"
STDLIB="$(dirname "$(command -v "$KOTLINC")")/../lib/kotlin-stdlib.jar"
CP="$OUT/classes"; [ -f "$STDLIB" ] && CP="$OUT/classes:$STDLIB"
"$JAVA" -cp "$CP" com.adshield.pro.dns.DnsTestRunnerKt
