package com.adshield.pro.core

/**
 * Standalone runner for the OMNISHIELD X core verification suite.
 *
 * Why this exists: the Android module's unit tests need the full Android Gradle toolchain.
 * The intelligence core is platform-free, so it can be verified anywhere a Kotlin/JVM
 * compiler exists. This runner discovers every public @Test method on the suite classes
 * reflectively (so new tests are picked up automatically), executes them in a stable order,
 * and prints a machine-readable summary.
 *
 * Exit code 0 = every test passed; 1 = at least one failure or error.
 */

private annotation class DiscoveredTest

fun main(args: Array<String>) {
    val displayArgs = args.toList()
    var dumpPath: String? = null
    val classNames = args.filter { a ->
        if (a.startsWith("--dump=")) { dumpPath = a.removePrefix("--dump="); false } else true
    }.ifEmpty {
        listOf(
            "com.adshield.pro.core.CoreIntelligenceTest",
            "com.adshield.pro.core.DnsCachePolicyTest",
            "com.adshield.pro.core.QnameCaseRestorationTest",
            "com.adshield.pro.core.QueryDispatcherTest",
            "com.adshield.pro.core.InFlightCoalescerTest",
            "com.adshield.pro.core.TunnelLoopGuardTest",
            "com.adshield.pro.core.UidAttributionCacheTest",
            "com.adshield.pro.core.RestorePlannerTest",
            "com.adshield.pro.core.SettingsMemoTest",
            "com.adshield.pro.core.AppBlockTallyTest",
            "com.adshield.pro.core.FilterRuleEngineTest",
            "com.adshield.pro.core.CodeAuditorDowngradeRuleTest",
            "com.adshield.pro.core.ExtendedRcodeTest",
            "com.adshield.pro.core.DomainUtilsTest",
            "com.adshield.pro.core.HomoglyphTest",
            "com.adshield.pro.core.TyposquatEngineTest",
            "com.adshield.pro.core.UrlInspectorTest",
            "com.adshield.pro.core.DnsAnomalyDetectorTest",
            "com.adshield.pro.core.ThreatEngineActionTest",
            "com.adshield.pro.core.CnameAnalyzerTest",
            "com.adshield.pro.core.AetherPlaybookTest",
            "com.adshield.pro.core.DeterministicActionGateTest",
            "com.adshield.pro.core.CanonicalJsonNumberTest",
            "com.adshield.pro.core.EvidenceFreshnessTest",
            "com.adshield.pro.core.SbomEngineTest",
            "com.adshield.pro.core.CryptoInventoryTest",
            "com.adshield.pro.core.ApkRiskAssessorTest",
            "com.adshield.pro.core.BinaryXmlParserTest",
            "com.adshield.pro.core.DetectionMetricsTest",
            "com.adshield.pro.core.AdaptiveRuleEngineTest",
            "com.adshield.pro.core.ListDeltaTest",
            "com.adshield.pro.core.AppPrivacySummaryTest",
            "com.adshield.pro.core.UpdateDriftDetectorTest",
            "com.adshield.pro.core.UpdateFileStoreTest",
            "com.adshield.pro.core.BypassVisibilityTest",
            "com.adshield.pro.core.ThreatPackTest",
            "com.adshield.pro.core.ShareGateTest",
            "com.adshield.pro.core.RulesCiReplayTest",
            "com.adshield.pro.core.VpnStartFailureTest",
            "com.adshield.pro.core.ClientFairnessGuardTest",
            "com.adshield.pro.core.LogWritePolicyTest",
            "com.adshield.pro.core.TunnelPlanTest",
            "com.adshield.pro.core.RestoreDecisionTest",
            "com.adshield.pro.core.UpstreamCircuitBreakerTest",
            "com.adshield.pro.core.SnapshotHealingTest",
            "com.adshield.pro.core.LatencyHistogramTest",
            "com.adshield.pro.core.PowerBudgetPolicyTest",
            "com.adshield.pro.core.RetentionPlannerTest",
            "com.adshield.pro.core.SupportBundlePlannerTest",
            "com.adshield.pro.core.RuleHygieneTest",
            "com.adshield.pro.core.HandoverPolicyTest",
            "com.adshield.pro.core.SettingsResolverTest",
            "com.adshield.pro.core.NotificationPolicyTest",
            "com.adshield.pro.core.AppScopePlanTest",
            "com.adshield.pro.core.CosmeticSelectorPolicyTest",
            "com.adshield.pro.core.SetupPlanTest",
            "com.adshield.pro.core.UpdateTrustPolicyTest",
            "com.adshield.pro.core.PrivacyInventoryTest",
            "com.adshield.pro.core.WorkerSchedulePolicyTest",
            "com.adshield.pro.core.DayWindowResolverTest",
            "com.adshield.pro.core.RuleQueryTest",
            "com.adshield.pro.core.ReleaseNotesTextTest",
            "com.adshield.pro.core.DnsFailureDiagnosticsTest",
            "com.adshield.pro.engine.dns.DnsProtocolHardeningTest",
            "com.adshield.pro.AiReelsFilterProfileTest",
            "com.adshield.pro.SocialVideoFilterProfileTest",
            "com.adshield.pro.VideoPlaybackGuardTest",
            "com.adshield.pro.FilterRuleEnginePrecedenceTest",
            "com.adshield.pro.data.repository.ConfigurationImportValidatorTest",
            "com.adshield.pro.data.local.preferences.ConfigurationSettingsValidatorTest"
        )
    }

    var passed = 0
    val failures = ArrayList<String>()
    val started = System.currentTimeMillis()

    for (className in classNames) {
        val clazz = try {
            Class.forName(className)
        } catch (t: Throwable) {
            failures.add("$className: class not found (${t.message})")
            continue
        }
        val methods = clazz.declaredMethods
            .filter { m -> m.parameterCount == 0 && m.annotations.any { it.annotationClass.java.simpleName == "Test" } }
            .sortedBy { it.name }

        // Support --dump=<file>: write the AXML fixture used by the manifest parser test so
        // it can be cross-checked against independent implementations (androguard/pyaxmlparser).
        if (dumpPath != null) {
            val file = java.io.File(dumpPath!!)
            val instance = clazz.getDeclaredConstructor().newInstance()
            val builder = clazz.getDeclaredMethod("buildMinimalAxm", Boolean::class.javaPrimitiveType)
            builder.isAccessible = true
            val bytes = builder.invoke(instance, false) as ByteArray
            file.writeBytes(bytes)
            println("Dumped AXML fixture to ${file.absolutePath} (${bytes.size} bytes)")
            return
        }

        for (method in methods) {
            val instance = clazz.getDeclaredConstructor().newInstance()
            method.isAccessible = true
            val t0 = System.currentTimeMillis()
            try {
                method.invoke(instance)
                passed++
                println("PASS  ${clazz.simpleName}.${method.name} (${System.currentTimeMillis() - t0} ms)")
            } catch (t: Throwable) {
                val cause = t.cause ?: t
                val msg = "${clazz.simpleName}.${method.name}: ${cause.javaClass.simpleName}: ${cause.message}"
                failures.add(msg)
                println("FAIL  $msg")
                cause.stackTrace.take(6).forEach { println("        at $it") }
            }
        }
        if (methods.isEmpty()) println("WARN  $className has no @Test methods")
    }

    val elapsed = System.currentTimeMillis() - started
    println()
    println("SUMMARY passed=$passed failed=${failures.size} elapsedMs=$elapsed")
    if (failures.isNotEmpty()) {
        println("FAILURES:")
        failures.forEach { println(" - $it") }
        kotlin.system.exitProcess(1)
    }
}
