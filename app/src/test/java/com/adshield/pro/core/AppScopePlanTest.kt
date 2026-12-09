package com.adshield.pro.core

import com.adshield.pro.core.scope.AppScopePlan
import com.adshield.pro.core.scope.AppScopePlan.DropReason
import com.adshield.pro.core.scope.AppScopePlan.Mode
import com.adshield.pro.core.scope.AppScopePlan.Request
import com.adshield.pro.core.scope.AppScopePlan.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R15-F01. The defects being prevented: an exclusion list that is never checked
 * against the device, no way to protect only chosen apps, and protection that reports "on" while
 * covering nothing.
 */
class AppScopePlanTest {

    private val own = "com.adshield.pro"
    private val installed = setOf(
        own,
        "com.example.browser",
        "com.example.chat",
        "com.example.game",
        "com.android.systemui"
    )

    private fun exclude(
        configured: Set<String> = emptySet(),
        installedPackages: Set<String> = installed,
        max: Int = AppScopePlan.MAX_PACKAGES
    ) = AppScopePlan.plan(Request(Mode.EXCLUDE_ONLY, own, configured, installedPackages, maxPackages = max))

    private fun include(
        configured: Set<String>,
        installedPackages: Set<String> = installed,
        max: Int = AppScopePlan.MAX_PACKAGES
    ) = AppScopePlan.plan(Request(Mode.INCLUDE_ONLY, own, configured, installedPackages, maxPackages = max))

    private fun plan(result: Result): Result.Plan {
        assertTrue("expected a plan but got $result", result is Result.Plan)
        return result as Result.Plan
    }

    @Test
    fun exclusionModeWithNoChoicesFiltersEverythingOnTheDevice() {
        val plan = plan(exclude())
        assertEquals(listOf(own), plan.excluded)
        assertTrue(plan.allowed.isEmpty())
        assertEquals(installed.size - 1, plan.filteredCount)
        assertFalse(plan.coversNothing)
    }

    @Test
    fun anExcludedInstalledAppLeavesTheFilteredSet() {
        val plan = plan(exclude(setOf("com.example.game")))
        assertEquals(listOf(own, "com.example.game"), plan.excluded)
        assertEquals(installed.size - 2, plan.filteredCount)
        assertTrue(plan.dropped.isEmpty())
    }

    @Test
    fun anUninstalledSavedEntryIsDroppedWithAReasonAndKeptInConfiguration() {
        val plan = plan(exclude(setOf("com.example.gone")))
        val drop = plan.dropped.single()
        assertEquals(DropReason.NOT_INSTALLED, drop.reason)
        assertTrue(drop.explanation.contains("kept"))
        assertFalse(plan.excluded.contains("com.example.gone"))
    }

    @Test
    fun aProtectedSystemPackageIsNotExcluded() {
        val plan = plan(exclude(setOf("com.android.systemui")))
        assertEquals(DropReason.SYSTEM_PROTECTED, plan.dropped.single().reason)
        assertEquals(listOf(own), plan.excluded)
        assertTrue(plan.filteredCount >= 1)
    }

    @Test
    fun aSystemPackageMayBeIncludedInAllowListMode() {
        val plan = plan(include(setOf("com.android.systemui")))
        assertTrue(plan.dropped.isEmpty())
        assertEquals(listOf(own, "com.android.systemui"), plan.allowed)
    }

    @Test
    fun inclusionModeProtectsOnlyTheChosenApps() {
        val plan = plan(include(setOf("com.example.browser", "com.example.chat")))
        assertEquals(listOf(own, "com.example.browser", "com.example.chat"), plan.allowed)
        assertTrue(plan.excluded.isEmpty())
        assertEquals(2, plan.filteredCount)
        assertTrue(plan.notes.any { it.contains("unfiltered by this app") })
    }

    @Test
    fun inclusionModeWithoutASelectionIsRefusedRatherThanBuilt() {
        val refused = include(emptySet())
        assertTrue(refused is Result.Refused)
        assertTrue((refused as Result.Refused).reason.contains("protect nothing"))
    }

    @Test
    fun inclusionModeWithOnlyUninstalledChoicesIsRefused() {
        val refused = include(setOf("com.example.gone"))
        assertTrue(refused is Result.Refused)
        assertEquals(1, (refused as Result.Refused).dropped.size)
    }

    @Test
    fun inclusionModeOnADeviceWithNoAppsIsRefused() {
        val refused = AppScopePlan.plan(Request(Mode.INCLUDE_ONLY, own, setOf("com.example.browser"), emptySet()))
        assertTrue(refused is Result.Refused)
        assertTrue((refused as Result.Refused).reason.contains("no apps"))
    }

    @Test
    fun anInvalidPackageNameIsDroppedWithItsReason() {
        val plan = plan(exclude(setOf("not a package!", "com.example.game")))
        assertEquals(DropReason.INVALID_NAME, plan.dropped.single().reason)
        assertEquals(listOf(own, "com.example.game"), plan.excluded)
    }

    @Test
    fun theOwnPackageIsAlwaysPresentAndNeverDuplicated() {
        val plan = plan(exclude(setOf(own), setOf(own, "com.example.chat")))
        assertEquals(own, plan.excluded.first())
        assertEquals(1, plan.excluded.count { it == own })
        assertEquals(DropReason.OWN_PACKAGE, plan.dropped.single().reason)
    }

    @Test
    fun theOwnPackageIsFirstInBothModes() {
        assertEquals(own, plan(exclude()).excluded.first())
        assertEquals(own, plan(include(setOf("com.example.chat"))).allowed.first())
    }

    @Test
    fun caseAndWhitespaceVariantsCollapse() {
        val plan = plan(exclude(setOf("  COM.Example.Game  ")))
        assertEquals(listOf(own, "com.example.game"), plan.excluded)
    }

    @Test
    fun overLimitDropsTheDeterministicTail() {
        val apps = setOf("com.a.one", "com.b.two", "com.c.three")
        val plan = plan(exclude(apps, installed + apps, max = 2))
        assertEquals(2, plan.excluded.size - 1)
        assertTrue(plan.excluded.containsAll(listOf("com.a.one", "com.b.two")))
        assertEquals(DropReason.OVER_LIMIT, plan.dropped.single().reason)
        assertTrue(plan.dropped.single().explanation.contains("limit"))
    }

    @Test
    fun excludingEveryUserAppLeavesTheProtectedSystemAppFiltered() {
        val plan = plan(exclude(setOf("com.example.browser", "com.example.chat", "com.example.game")))
        assertEquals("the protected system package cannot be excluded, so it stays filtered", 1, plan.filteredCount)
        assertFalse(plan.coversNothing)
    }

    @Test
    fun excludingEverythingThatCanBeExcludedIsReportedAsProtectingNothing() {
        val plan = AppScopePlan.plan(
            Request(
                mode = Mode.EXCLUDE_ONLY,
                ownPackage = own,
                configuredPackages = installed - own,
                installedPackages = installed,
                protectedSystemPackages = emptySet()
            )
        )
        val body = plan(plan)
        assertTrue(body.coversNothing)
        assertEquals(0, body.filteredCount)
        assertTrue(body.notes.any { it.contains("protects nothing") })
    }

    @Test
    fun exactlyOneDirectiveSetIsEverProduced() {
        val excludedPlan = plan(exclude(setOf("com.example.chat")))
        val allowedPlan = plan(include(setOf("com.example.chat")))
        assertTrue(excludedPlan.allowed.isEmpty() && excludedPlan.excluded.isNotEmpty())
        assertTrue(allowedPlan.excluded.isEmpty() && allowedPlan.allowed.isNotEmpty())
    }

    @Test
    fun planningIsDeterministicAcrossInputOrder() {
        val configured = setOf("com.example.game", "com.example.chat", "com.example.gone")
        val forward = plan(exclude(configured))
        val backward = plan(exclude(configured.reversed().toSet()))
        assertEquals(forward.excluded, backward.excluded)
        assertEquals(forward.dropped.map { it.packageName }, backward.dropped.map { it.packageName })
        assertEquals(forward.filteredCount, backward.filteredCount)
    }

    @Test
    fun everyDropExplainsItself() {
        val plan = plan(
            exclude(
                setOf("com.example.gone", "bad name", "com.android.systemui", own),
                max = 1
            )
        )
        assertTrue(plan.dropped.isNotEmpty())
        assertTrue(plan.dropped.all { it.explanation.isNotBlank() })
    }

    @Test
    fun anEmptyDeviceStillProducesAnExclusionPlanThatProtectsNothing() {
        val plan = plan(exclude(installedPackages = emptySet()))
        assertEquals(listOf(own), plan.excluded)
        assertEquals(0, plan.filteredCount)
        assertTrue(plan.coversNothing)
    }

    @Test
    fun invalidRequestsAreRejected() {
        var blank = false
        try {
            Request(Mode.EXCLUDE_ONLY, " ")
        } catch (e: IllegalArgumentException) {
            blank = true
        }
        var max = false
        try {
            Request(Mode.EXCLUDE_ONLY, own, maxPackages = 0)
        } catch (e: IllegalArgumentException) {
            max = true
        }
        assertTrue(blank)
        assertTrue(max)
    }
}
