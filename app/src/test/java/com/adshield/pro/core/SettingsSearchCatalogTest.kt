package com.adshield.pro.core

import com.adshield.pro.core.presentation.SettingsSearchCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** R3-04 - the search field may only index settings the app really has. */
class SettingsSearchCatalogTest {

    @Test
    fun catalogIsNotEmptyAndIdsAreUnique() {
        val entries = SettingsSearchCatalog.entries
        assertTrue("catalog should be substantial", entries.size >= 20)
        assertEquals(entries.size, entries.map { it.id }.distinct().size)
        assertTrue(entries.all { it.title.isNotBlank() && it.screen.isNotBlank() })
    }

    @Test
    fun everyEntryHasAKnownScreen() {
        val screens = setOf("Home", "Settings", "Activity", "Filters", "Rules", "Browser", "Optimizer")
        assertTrue(SettingsSearchCatalog.entries.all { it.screen in screens })
    }

    @Test
    fun dnsAndDohAreFindable() {
        val index = SettingsSearchCatalog.index()
        assertTrue(index.search("doh").take(2).any { it.entry.id == "resolver" })
        assertTrue(index.search("doh").take(2).any { it.entry.id == "custom_doh" })
        assertEquals("resolver", index.search("dns resolver").first().entry.id)
    }

    @Test
    fun privacyAndBackupAreFindable() {
        val index = SettingsSearchCatalog.index()
        assertEquals("export_settings", index.search("backup").first().entry.id)
        assertEquals("privacy_policy", index.search("privacy policy").first().entry.id)
    }

    @Test
    fun unimplementedSettingsAreNotPromised() {
        val index = SettingsSearchCatalog.index()
        assertTrue(index.search("quiet hours").isEmpty())
        assertTrue(index.search("per-app budget").isEmpty())
    }

    @Test
    fun locationsNameTheOwningScreen() {
        assertEquals("Filters → Filter list sources", SettingsSearchCatalog.locationFor("filter_sources"))
        assertEquals("Settings", SettingsSearchCatalog.locationFor("does_not_exist"))
    }

    @Test
    fun rulesAndOptimizerAreLinkedToTheirScreens() {
        assertEquals("Rules", SettingsSearchCatalog.entries.first { it.id == "custom_rules" }.screen)
        assertEquals("Optimizer", SettingsSearchCatalog.entries.first { it.id == "optimizer" }.screen)
    }
}
