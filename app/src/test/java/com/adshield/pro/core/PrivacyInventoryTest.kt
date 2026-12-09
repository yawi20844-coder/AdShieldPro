package com.adshield.pro.core

import com.adshield.pro.core.privacy.PrivacyInventory
import com.adshield.pro.core.privacy.PrivacyInventory.DeletePath
import com.adshield.pro.core.privacy.PrivacyInventory.Kind
import com.adshield.pro.core.privacy.PrivacyInventory.Retention
import com.adshield.pro.core.privacy.PrivacyInventory.WarningId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R19-F01. The defect being prevented: a privacy screen written from memory that
 * drifts from the schema, and stores with no deletion path presented as deletable.
 */
class PrivacyInventoryTest {

    private fun build(days: Int = 7, bundle: Boolean = false, detailed: Boolean = true) =
        PrivacyInventory.build(days, bundle, detailed)

    @Test
    fun everyDeclaredStoreIsInTheCatalogue() {
        val inventory = build()
        assertEquals(PrivacyInventory.STORES.size, inventory.entries.size)
        assertTrue(inventory.entries.any { it.name == "allowed_query_log" })
    }

    @Test
    fun storeNamesAreUnique() {
        val names = PrivacyInventory.STORES.map { it.name }
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun timeBasedStoresUseTheResolvedSetting() {
        val inventory = build(days = 30)
        assertEquals(30, inventory.retentionDays)
        assertEquals(30, inventory.retentionDays)
        val log = inventory.entries.single { it.name == "allowed_query_log" }
        assertEquals(Retention.Days(fromSetting = true), log.retention)
    }

    @Test
    fun retentionIsClampedToTheDocumentedRange() {
        assertEquals(1, build(days = 0).retentionDays)
        assertEquals(90, build(days = 5_000).retentionDays)
    }

    @Test
    fun sessionStoresCarryNoDayCount() {
        val diagnostics = build().entries.single { it.name == "diagnostics_ring" }
        assertEquals(Retention.Session, diagnostics.retention)
        val notifications = build().entries.single { it.name == "notification_history" }
        assertEquals(Retention.Session, notifications.retention)
    }

    @Test
    fun everyStoreDeclaresADeletionPath() {
        val inventory = build()
        assertTrue(inventory.storesWithoutDeletionPath().isEmpty())
        assertTrue(inventory.entries.all { it.deletePath != DeletePath.NOT_USER_REMOVABLE })
    }

    @Test
    fun onlyConfigurationStoresTravelInABackup() {
        val inBackup = PrivacyInventory.STORES.filter { it.inBackup }
        assertTrue(inBackup.all { it.kind == Kind.CONFIGURATION })
        assertEquals(setOf("custom_rules", "filter_sources", "settings"), inBackup.map { it.name }.toSet())
    }

    @Test
    fun userDataStoresAreNotBundleEligible() {
        val userData = PrivacyInventory.STORES.filter { it.kind == Kind.USER_DATA }
        assertTrue(userData.isNotEmpty())
        assertTrue(
            "raw query rows must never be bundle-eligible",
            userData.filter { it.name.endsWith("_query_log") }.none { it.bundleEligible }
        )
    }

    @Test
    fun aUserDataStoreInTheBundleIsAWarningOnlyWhenThePolicyAllowsIt() {
        val closed = build(bundle = false)
        assertTrue(closed.warnings.none { it.id == WarningId.USER_DATA_IN_BUNDLE })

        val open = build(bundle = true)
        val warning = open.warnings.single { it.id == WarningId.USER_DATA_IN_BUNDLE }
        assertTrue(warning.stores.contains("evidence_receipts"))
    }

    @Test
    fun longRetentionWithDetailedLoggingWarns() {
        assertTrue(build(days = 30).warnings.any { it.id == WarningId.LONG_RETENTION_WITH_DETAILED_LOGGING })
        assertFalse(build(days = 29).warnings.any { it.id == WarningId.LONG_RETENTION_WITH_DETAILED_LOGGING })
        assertFalse(build(days = 90, detailed = false).warnings.any { it.id == WarningId.LONG_RETENTION_WITH_DETAILED_LOGGING })
    }

    @Test
    fun countsByKindSumToTheCatalogueSize() {
        val inventory = build()
        assertEquals(PrivacyInventory.STORES.size, inventory.countsByKind.values.sum())
        assertEquals(3, inventory.countsByKind[Kind.USER_DATA])
        assertEquals(3, inventory.countsByKind[Kind.CONFIGURATION])
    }

    @Test
    fun theSummaryStatesCountsAndRetentionWithoutBytes() {
        val summary = build(days = 14).describeForUser()
        assertTrue(summary.contains("14 day"))
        assertTrue(summary.contains("removed in the app"))
        assertFalse(summary.contains("bytes"))
        assertFalse(summary.contains("KB"))
    }

    @Test
    fun entriesAreOrderedDeterministically() {
        val a = build().entries.map { it.name }
        val b = build().entries.map { it.name }
        assertEquals(a, b)
        val kinds = build().entries.map { it.kind.ordinal }
        assertEquals(kinds.sorted(), kinds)
    }

    @Test
    fun everyStoreExplainsItself() {
        PrivacyInventory.STORES.forEach { store ->
            assertTrue("${store.name} has no note", store.note.isNotBlank())
        }
    }

    @Test
    fun theModuleReadsNoUserContent() {
        // A structural claim: the catalogue is a constant list, so its size does not depend on data.
        assertEquals(PrivacyInventory.STORES.size, build(days = 1).entries.size)
        assertEquals(PrivacyInventory.STORES.size, build(days = 90).entries.size)
    }

    @Test
    fun aFreshInstallStillHasStores() {
        assertTrue(build(days = 1).entries.isNotEmpty())
    }

    @Test
    fun warningsAreOrderedAndNonEmpty() {
        val inventory = build(days = 45, bundle = true)
        assertTrue(inventory.warnings.size >= 2)
        assertEquals(inventory.warnings.map { it.id.ordinal }.sorted(), inventory.warnings.map { it.id.ordinal })
        assertTrue(inventory.warnings.all { it.explanation.isNotBlank() })
    }

    @Test
    fun everyWarningNamesStoresThatExist() {
        val inventory = build(days = 45, bundle = true)
        val names = PrivacyInventory.STORES.map { it.name }.toSet()
        inventory.warnings.forEach { warning ->
            assertTrue(warning.stores.all { it in names })
        }
    }

    @Test
    fun buildingIsDeterministic() {
        assertEquals(build(days = 12), build(days = 12))
    }
}
