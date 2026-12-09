package com.adshield.pro.core

import com.adshield.pro.core.apk.ApkRiskAssessor
import com.adshield.pro.core.apk.BinaryXmlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for APK static risk assessment.
 *
 * Defect pinned: `permissionRisks` mapped over the permission list without de-duplicating, so a
 * permission declared twice - which manifest merging routinely produces when a library and the
 * app both declare it - emitted two PermissionRisk entries. An app declaring two risky
 * permissions reported three, with the duplicate presented as a separate finding. Counting a
 * capability twice is a fabricated count, however small.
 *
 * The classifier is also pinned for its level assignment, because "NORMAL" versus "SPECIAL" is
 * what decides whether the permission is worth a user's attention.
 */
class ApkRiskAssessorTest {

    private fun levels(vararg perms: String) =
        ApkRiskAssessor.permissionRisks(perms.toList()).map { it.permission to it.level }

    @Test
    fun aDuplicatedPermissionIsCountedOnce() {
        val dup = listOf(
            "android.permission.READ_SMS",
            "android.permission.READ_SMS",
            "android.permission.READ_CONTACTS"
        )
        val risks = ApkRiskAssessor.permissionRisks(dup)
        assertEquals("three declarations of two permissions is two findings", 2, risks.size)
        assertEquals(
            "the duplicate must not appear twice",
            1,
            risks.count { it.permission == "android.permission.READ_SMS" }
        )
    }

    @Test
    fun casingAndWhitespaceCannotHideOrDuplicateAPermission() {
        val risks = ApkRiskAssessor.permissionRisks(listOf(
            " android.permission.READ_SMS ",
            "ANDROID.PERMISSION.READ_SMS",
            "Android.Permission.System_Alert_Window"
        ))
        assertEquals(2, risks.size)
        assertEquals(ApkRiskAssessor.PermissionRisk.Level.DANGEROUS,
            risks.first { it.permission.trim() == "android.permission.READ_SMS" }.level)
        assertEquals(ApkRiskAssessor.PermissionRisk.Level.SPECIAL,
            risks.first { it.permission.contains("System_Alert_Window") }.level)
    }

    @Test
    fun specialPermissionsOutrankTheDangerousTable() {
        // SYSTEM_ALERT_WINDOW is in both tables; SPECIAL is the higher classification.
        val risks = levels("android.permission.SYSTEM_ALERT_WINDOW")
        assertEquals(ApkRiskAssessor.PermissionRisk.Level.SPECIAL, risks.single().second)
        assertEquals(
            ApkRiskAssessor.PermissionRisk.Level.SPECIAL,
            levels("android.permission.BIND_VPN_SERVICE").single().second
        )
    }

    @Test
    fun aDangerousPermissionIsLabelledDangerousWithACapability() {
        val risk = ApkRiskAssessor.permissionRisks(listOf("android.permission.RECEIVE_SMS")).single()
        assertEquals(ApkRiskAssessor.PermissionRisk.Level.DANGEROUS, risk.level)
        assertEquals("SMS", risk.capability)
        assertTrue("the reason must be specific, was: ${risk.note}", risk.note.contains("OTP"))
    }

    @Test
    fun aNormalPlatformPermissionIsNotDangerous() {
        assertEquals(
            ApkRiskAssessor.PermissionRisk.Level.NORMAL,
            levels("android.permission.INTERNET").single().second
        )
    }

    @Test
    fun aCustomPermissionIsFlaggedAsSignatureLevelByUnknownDeclarer() {
        assertEquals(
            ApkRiskAssessor.PermissionRisk.Level.SIGNATURE,
            levels("com.example.CUSTOM").single().second
        )
    }

    @Test
    fun capabilityCombinationsAreDetectedFromDeclaredPermissions() {
        // SMS + Location is the OTP-interception-plus-tracking pattern.
        val manifest = BinaryXmlParser.Manifest(
            packageName = "com.test.app", versionName = "1.0", versionCode = 1L,
            minSdk = 24, targetSdk = 34,
            permissions = listOf(
                "android.permission.READ_SMS",
                "android.permission.ACCESS_FINE_LOCATION"
            ),
            components = emptyList(),
            usesCleartextTraffic = false, allowBackup = false, debuggable = false,
            networkSecurityConfig = null, customApplicationClass = null
        )
        val report = ApkRiskAssessor.assess(manifest, nowMs = 1_000L)
        assertTrue(
            "SMS+Location must be named as a combination",
            report.evidence.any { it.summary.contains("combination", ignoreCase = true) }
        )
    }

    @Test
    fun theLimitationsSayPresenceIsNotMisuse() {
        val manifest = BinaryXmlParser.Manifest(
            packageName = "com.test.app", versionName = "1.0", versionCode = 1L,
            minSdk = 24, targetSdk = 34,
            permissions = listOf("android.permission.BIND_ACCESSIBILITY_SERVICE"),
            components = emptyList(),
            usesCleartextTraffic = null, allowBackup = null, debuggable = null,
            networkSecurityConfig = null, customApplicationClass = null
        )
        val report = ApkRiskAssessor.assess(manifest, nowMs = 1_000L)
        val text = (report.evidence.map { it.detail } + report.limitations).joinToString(" ")
        assertTrue(
            "the report must never imply that a declared permission is proof of misuse",
            text.contains("not evidence of misuse", ignoreCase = true) ||
                text.contains("does not by itself", ignoreCase = true) ||
                text.contains("verify", ignoreCase = true) ||
                text.contains("static", ignoreCase = true)
        )
    }

    @Test
    fun scoreAndInterpretationStayInRange() {
        val manifest = BinaryXmlParser.Manifest(
            packageName = "com.test.app", versionName = "1.0", versionCode = 1L,
            minSdk = 24, targetSdk = 34,
            permissions = listOf(
                "android.permission.READ_SMS", "android.permission.RECEIVE_SMS",
                "android.permission.ACCESS_FINE_LOCATION", "android.permission.BIND_ACCESSIBILITY_SERVICE",
                "android.permission.SYSTEM_ALERT_WINDOW", "android.permission.REQUEST_INSTALL_PACKAGES"
            ),
            components = emptyList(),
            usesCleartextTraffic = true, allowBackup = true, debuggable = true,
            networkSecurityConfig = null, customApplicationClass = null
        )
        val report = ApkRiskAssessor.assess(manifest, nowMs = 1_000L)
        assertTrue("score must be 0..100, was ${report.riskScore}", report.riskScore in 0..100)
        assertTrue("a heavily permissioned app must not score zero", report.riskScore > 0)
        assertTrue("interpretation must be non-empty", ApkRiskAssessor.interpret(report.riskScore).isNotEmpty())
    }

    @Test
    fun aCleanManifestDoesNotScoreHigh() {
        val manifest = BinaryXmlParser.Manifest(
            packageName = "com.clean.app", versionName = "1.0", versionCode = 1L,
            minSdk = 24, targetSdk = 34,
            permissions = listOf("android.permission.INTERNET"),
            components = emptyList(),
            usesCleartextTraffic = false, allowBackup = false, debuggable = false,
            networkSecurityConfig = null, customApplicationClass = null
        )
        val report = ApkRiskAssessor.assess(manifest, nowMs = 1_000L)
        assertFalse(
            "an ordinary app with one normal permission must not be reported as dangerous",
            report.riskScore >= 50
        )
    }
}
