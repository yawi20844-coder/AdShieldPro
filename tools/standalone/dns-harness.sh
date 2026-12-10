#!/usr/bin/env bash
# Compiles the real DNS wire layer (engine/dns, Android-free parts) plus its tests on a bare JVM.
# IpPacketFraming/DnsPacketCodec have no Android imports, so they can be verified without an SDK.
# UpstreamDnsResolver does import android.util.LruCache and okhttp, so it is excluded here and is
# covered by the Android unit-test task instead.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
KOTLINC="${Kotlin:-kotlinc}"
JAVA="${JAVA_BIN:-java}"

# Self-contained toolchain: CI images do not all ship kotlinc. Installing the Kotlin compiler from
# npm is deterministic and needs no Android SDK, so the DNS wire suite can always run.
if ! command -v "$KOTLINC" >/dev/null 2>&1; then
  echo "kotlinc not found - installing kotlin-compiler from npm"
  TOOLDIR="$ROOT/.kotlin-toolchain"
  mkdir -p "$TOOLDIR"
  ( cd "$TOOLDIR" && npm pack kotlin-compiler >/dev/null && tar xzf kotlin-compiler-*.tgz )
  KOTLINC="$TOOLDIR/package/bin/kotlinc"
  export PATH="$TOOLDIR/package/bin:$PATH"
  # kotlinc needs a JDK; if none is on PATH, try the python-packaged runtime used by our own
  # verification environment before giving up.
  if ! command -v "$JAVA" >/dev/null 2>&1; then
    for j in /tmp/venv/lib/python3.11/site-packages/jdk4py/java-runtime /usr/lib/jvm/*/bin; do
      if [ -x "$j/bin/java" ]; then export PATH="$j/bin:$PATH"; JAVA="$j/bin/java"; break; fi
      if [ -x "$j/java" ]; then export PATH="$(dirname "$j"):$PATH"; JAVA="$j/java"; break; fi
    done
  fi
fi
OUT="${OUT:-/tmp/omnishield-dns}"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
"$KOTLINC" -nowarn -d "$OUT/classes" \
  "$ROOT/tools/standalone/junit-shim/org/junit/JUnitShim.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/IpPacketFraming.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/DnsPacketCodec.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/core/intel/CnameAnalyzer.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/CnameChainExtractor.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/Edns0.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/core/intel/DomainUtils.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/core/intel/PublicSuffixList.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/core/intel/PublicSuffixData.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/core/evidence/Evidence.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/core/util/CanonicalJson.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/core/util/ByteFormat.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/dns/DnsPacketWiringTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/dns/CnameChainExtractorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/dns/Edns0Test.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/dns/CachedTtlAgeingTest.kt" \
  "$ROOT/tools/standalone/DnsTestRunner.kt"
# The runner is reflection-based, so the Kotlin runtime is only needed at run time. Find it from
# the compiler installation (kotlinc script -> ../lib) and also probe the common system location,
# because CI installs the compiler somewhere we do not control.
STDLIB=""
for candidate in \
  "$(dirname "$(command -v "$KOTLINC")")/../lib/kotlin-stdlib.jar" \
  "$(dirname "$(command -v "$KOTLINC")")/../../lib/kotlin-stdlib.jar" \
  "$HOME/kotlinc/lib/kotlin-stdlib.jar" \
  "/usr/share/kotlin/lib/kotlin-stdlib.jar" \
  $(find "$(dirname "$(command -v "$KOTLINC")")/.." -name 'kotlin-stdlib.jar' 2>/dev/null | head -1); do
  if [ -n "$candidate" ] && [ -f "$candidate" ]; then STDLIB="$candidate"; break; fi
done
if [ -z "$STDLIB" ]; then
  echo "FATAL: kotlin-stdlib.jar not found next to the Kotlin compiler" >&2
  echo "       (looked in $(dirname "$(command -v "$KOTLINC")")/../lib)" >&2
  exit 2
fi
echo "stdlib: $STDLIB"
CP="$OUT/classes:$STDLIB"
"$JAVA" -cp "$CP" com.adshield.pro.dns.DnsTestRunnerKt
