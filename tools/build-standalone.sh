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

echo "[1/4] Compiling JUnit shim"
"$KOTLINC" -nowarn -d "$OUT/classes" "$ROOT/tools/standalone/junit-shim/org/junit/JUnitShim.kt" \
  "$ROOT/tools/standalone/inject-shim/javax/inject/InjectShim.kt" \
  "$ROOT/tools/standalone/serialization-shim/kotlinx/serialization/SerializationShim.kt"

echo "[2/4] Compiling intelligence core"
# kotlinx-coroutines ships inside the Kotlin compiler distribution. SettingsMemo is a suspend-using
# cache on the DNS hot path, so the suite needs it to compile and run.
KOTLIN_LIB="$(dirname "$(command -v "$KOTLINC")")/../lib"
COROUTINES="$KOTLIN_LIB/kotlinx-coroutines-core-jvm.jar"
CP_EXTRA=""
if [ -f "$COROUTINES" ]; then CP_EXTRA="$COROUTINES"; else echo "WARNING: coroutines jar not found; SettingsMemo tests will not compile" >&2; fi
"$KOTLINC" -nowarn -classpath "$OUT/classes${CP_EXTRA:+:$CP_EXTRA}" -d "$OUT/classes" "$ROOT/app/src/main/java/com/adshield/pro/core" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/filter/FilterRuleEngine.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/domain/model/RuleAndVpnModels.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/domain/model/ProtectionModels.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/domain/model/StatsAndBillingModels.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/domain/model/ResolverConfigValidator.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/data/repository/BundledFilterCatalog.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/data/repository/ConfigurationImportValidator.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/data/local/preferences/ConfigurationSettingsValidator.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/DnsPacketCodec.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/Edns0.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/IpPacketFraming.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/TcpDnsConnectionState.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/engine/dns/TcpDnsFlowTracker.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/update/UpdateSecurity.kt" \
  "$ROOT/app/src/main/java/com/adshield/pro/update/UpdateFileStore.kt"

echo "[3/4] Compiling verification suite + runner"
"$KOTLINC" -nowarn -Xfriend-paths="$OUT/classes" -cp "$OUT/classes:$CP_EXTRA" -d "$OUT/classes" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/CoreIntelligenceTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/DnsCachePolicyTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/QnameCaseRestorationTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/QueryDispatcherTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/InFlightCoalescerTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/CodeAuditorDowngradeRuleTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/TunnelLoopGuardTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/UidAttributionCacheTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/RestorePlannerTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/SettingsMemoTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/AppBlockTallyTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/FilterRuleEngineTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ExtendedRcodeTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/DomainUtilsTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/HomoglyphTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/TyposquatEngineTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/UrlInspectorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/DnsAnomalyDetectorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ThreatEngineActionTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/CnameAnalyzerTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/AetherPlaybookTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/DeterministicActionGateTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/CanonicalJsonNumberTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/EvidenceFreshnessTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/SbomEngineTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/CryptoInventoryTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ApkRiskAssessorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/BinaryXmlParserTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/DetectionMetricsTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/AdaptiveRuleEngineTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ListDeltaTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/AppPrivacySummaryTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/UpdateDriftDetectorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/UpdateFileStoreTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/BypassVisibilityTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ThreatPackTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ShareGateTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/BatteryBudgetPlannerTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/BreakageTriageTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/CaptivePortalDetectorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/CounterJournalTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/DomainRiskGraderTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ExportRedactorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/FilterSourceValidatorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ListHealthScorecardTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/LocalizationGlossaryTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/NotificationDigestThrottleTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/PermissionExplainerTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ProtectionDigestTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/QueryBudgetGovernorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/QuickTileStateModelTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/QuietHoursPolicyTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/RuleLinterTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/SettingsSearchIndexTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/TtlAdvisorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/UpstreamFallbackLadderTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/VpnCoexistenceAdvisorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/SettingsSearchCatalogTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/DigestPresenterTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/FilterSourceHealthPresenterTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ProtectionBannerModelTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/DnsOutcomeLedgerTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/CacheKeyCompositionTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/CacheCapacityPolicyTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ResolverConfigLintTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ResolverProbePolicyTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/DnsDiagnosticsSnapshotTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ProbeQueryTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ListPipelineTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/BrowserPrivacyPolicyTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/OptimizerPoliciesTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/BackgroundWorkPolicyTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/AlertRoutingTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/AccessibilityPolicyTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/LocalizationPolicyTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/ThreatIntelPolicyTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/core/RulesCiReplayTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/engine/dns/DnsProtocolHardeningTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/AiReelsFilterProfileTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/SocialVideoFilterProfileTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/VideoPlaybackGuardTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/FilterRuleEnginePrecedenceTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/data/repository/ConfigurationImportValidatorTest.kt" \
  "$ROOT/app/src/test/java/com/adshield/pro/data/local/preferences/ConfigurationSettingsValidatorTest.kt" \
  "$ROOT/tools/standalone/TestSuiteRunner.kt"

echo "[4/4] Running verification suite"
# The Kotlin runtime ships with the compiler distribution; add it so the suite runs on a
# bare JRE (no Gradle-provided stdlib).
STDLIB="$(dirname "$(command -v "$KOTLINC")")/../lib/kotlin-stdlib.jar"
if [ -f "$STDLIB" ]; then CP="$OUT/classes:$STDLIB${CP_EXTRA:+:$CP_EXTRA}"; else CP="$OUT/classes"; fi
# Pinned locale + timezone: the suite asserts that human-readable numbers are
# locale-independent (Turkish locale maps "i" to a dotless "ı" and would break naive
# lowercase(), and a comma-decimal locale would break number formatting). Pinning them here
# makes that guarantee testable by exporting I18N_STRICT=1 INTEGRITY_STRICT=1.
export LC_ALL=C.UTF-8 LANG=C.UTF-8 TZ=UTC
"$JAVA" -DI18N_STRICT="${I18N_STRICT:-0}" -DINTEGRITY_STRICT="${INTEGRITY_STRICT:-0}" \
  -cp "$CP" com.adshield.pro.core.TestSuiteRunnerKt "$@"
