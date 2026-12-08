#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# Compiles and runs the OMNISHIELD X intelligence-core verification suite with
# nothing but a JDK 17+ and the Kotlin compiler. No Gradle, no Android SDK, no
# network. This is what CI uses to prove the core algorithms work even when the
# Android toolchain is unavailable.
#
# Usage:
#   tools/build-standalone.sh                 # compile + run all tests
#   Kotlin=/path/to/kotlinc tools/build-standalone.sh
#
# Exit code 0 means every test passed.
# ---------------------------------------------------------------------------
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KOTLINC="${Kotlin:-kotlinc}"
JAVA="${JAVA_BIN:-java}"
OUT="${OUT:-/tmp/omnishield-standalone}"

rm -rf "$OUT"
mkdir -p "$OUT/classes"

echo "[1/4] Compiling JUnit and serialization shims"
"$KOTLINC" -nowarn -d "$OUT/classes" \
  "$ROOT/tools/standalone/junit-shim/org/junit/JUnitShim.kt" \
  "$ROOT/tools/standalone/serialization-stub/kotlinx/serialization/Serializable.kt" \
  "$ROOT/tools/standalone/inject-stub/javax/inject/Inject.kt"

echo "[2/4] Compiling intelligence core"
"$KOTLINC" -nowarn -cp "$OUT/classes" -d "$OUT/classes" "$ROOT/app/src/main/java/com/adshield/pro/core"

echo "[3/4] Compiling pure-JVM DNS/update verification suites + runner"
"$KOTLINC" -nowarn -cp "$OUT/classes" -d "$OUT/classes" \
  "$ROOT/app/src/main/java/com/adshield/pro/domain/model/ProtectionModels.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/domain/model/RuleAndVpnModels.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/domain/model/ResolverConfigValidator.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/data/repository/BundledFilterCatalog.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/data/repository/ConfigurationImportValidator.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/data/local/preferences/ConfigurationSettingsValidator.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/filter/FilterRuleEngine.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/DnsPacketCodec.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/IpPacketFraming.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/TcpDnsConnectionState.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/TcpDnsFlowTracker.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/update/UpdateSecurity.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/CoreIntelligenceTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/engine/dns/DnsProtocolHardeningTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/AiReelsFilterProfileTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/SocialVideoFilterProfileTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/VideoPlaybackGuardTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/FilterRuleEnginePrecedenceTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/data/repository/ConfigurationImportValidatorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/data/local/preferences/ConfigurationSettingsValidatorTest.kt" \
  "$ROOT/tools/standalone/TestSuiteRunner.kt"

echo "[4/4] Running verification suites"
# The Kotlin runtime ships with the compiler distribution; add it so the suite runs on a
# bare JRE (no Gradle-provided stdlib).
STDLIB="$(dirname "$(command -v "$KOTLINC")")/../lib/kotlin-stdlib.jar"
if [ -f "$STDLIB" ]; then CP="$OUT/classes:$STDLIB"; else CP="$OUT/classes"; fi
"$JAVA" -cp "$CP" com.adshield.pro.core.TestSuiteRunnerKt "$@"
