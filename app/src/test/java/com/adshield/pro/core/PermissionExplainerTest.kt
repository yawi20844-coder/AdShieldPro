package com.adshield.pro.core

import com.adshield.pro.core.audit.PermissionExplainer
import com.adshield.pro.core.audit.PermissionExplainer.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-20 / EV-033 - every manifest permission must have a sentence a user can understand. */
class PermissionExplainerTest {

    @Test
    fun internetPermissionIsExplainedPlainly() {
        val entry = PermissionExplainer.explain("android.permission.INTERNET")
        assertEquals(Risk.LOW, entry.risk)
        assertTrue(entry.purpose.contains("filter lists"))
        assertFalse(entry.purpose.contains("No explanation"))
    }

    @Test
    fun installerPermissionIsHighRiskAndJustified() {
        val entry = PermissionExplainer.explain("android.permission.REQUEST_INSTALL_PACKAGES")
        assertEquals(Risk.HIGH, entry.risk)
        assertTrue(entry.purpose.contains("installer"))
        assertEquals("Update flow", entry.usedBy)
    }

    @Test
    fun unknownPermissionDemandsReview() {
        val entry = PermissionExplainer.explain("android.permission.READ_SMS")
        assertEquals(Risk.HIGH, entry.risk)
        assertTrue(entry.purpose.startsWith("No explanation recorded"))
        assertFalse(PermissionExplainer.isKnown("android.permission.READ_SMS"))
    }

    @Test
    fun auditSeparatesExplainedFromUnexplained() {
        val report = PermissionExplainer.audit(
            listOf(
                "android.permission.INTERNET",
                "android.permission.INTERNET",
                "android.permission.REQUEST_INSTALL_PACKAGES",
                "android.permission.READ_SMS",
            ),
        )
        assertEquals(2, report.explained.size)
        assertEquals(listOf("android.permission.READ_SMS"), report.unexplained)
        assertEquals(Risk.HIGH, report.highestRisk)
        assertTrue(report.summary.contains("without an explanation"))
    }

    @Test
    fun cleanManifestSummarisesLowRisk() {
        val report = PermissionExplainer.audit(
            listOf("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"),
        )
        assertEquals(Risk.LOW, report.highestRisk)
        assertTrue(report.summary.startsWith("2 permission(s), all explained"))
        assertTrue(report.unexplained.isEmpty())
    }

    @Test
    fun legacyBillingIsFlaggedForRemoval() {
        val declared = listOf("com.android.vending.BILLING", "android.permission.INTERNET")
        assertEquals(listOf("com.android.vending.BILLING"), PermissionExplainer.deprecatedInFreeBuild(declared))
    }

    @Test
    fun everyTableEntryHasAPurposeAndOwner() {
        val declared = listOf(
            "android.permission.INTERNET",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.QUERY_ALL_PACKAGES",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.WAKE_LOCK",
            "android.permission.USE_BIOMETRIC",
            "com.android.vending.BILLING",
        )
        val report = PermissionExplainer.audit(declared)
        assertTrue(report.unexplained.isEmpty())
        assertTrue(report.explained.all { it.purpose.isNotBlank() && it.usedBy.isNotBlank() && it.purpose.length > 20 })
    }
}
