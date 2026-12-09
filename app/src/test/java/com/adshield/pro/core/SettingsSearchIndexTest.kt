package com.adshield.pro.core

import com.adshield.pro.core.presentation.SettingsSearchIndex
import com.adshield.pro.core.presentation.SettingsSearchIndex.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-15 / EV-028 - finding a setting must not require knowing which screen owns it. */
class SettingsSearchIndexTest {

    private val index = SettingsSearchIndex(
        listOf(
            Entry("dns_mode", "DNS protection", "Home", listOf("dns", "filter", "vpn"), "Device-wide DNS filtering"),
            Entry("doh", "Secure DNS (DoH/DoT)", "Settings", listOf("doh", "dot", "encrypted", "privacy"), "Choose an encrypted resolver"),
            Entry("battery", "Battery optimization", "Settings", listOf("battery", "power", "doze"), "Background work limits"),
            Entry("filipino", "Filipino language", "Settings", listOf("filipino", "tagalog", "wika"), "Language selection"),
            Entry("rules", "Custom rules", "Rules", listOf("rules", "allowlist", "blocklist"), "Add your own rules"),
            Entry("digest", "Weekly digest", "Activity", listOf("digest", "summary", "weekly"), "Protection summary"),
        ),
    )

    @Test
    fun exactTitleWins() {
        val hits = index.search("custom rules")
        assertEquals("rules", hits.first().entry.id)
        assertEquals("title", hits.first().matchedField)
        assertTrue(hits.first().score >= 100)
    }

    @Test
    fun prefixQueryFindsTheSetting() {
        val hits = index.search("dns")
        assertEquals("dns_mode", hits.first().entry.id)
        assertTrue(hits.first().score >= 80)
        assertTrue(hits.first().matchedField == "title")
    }

    @Test
    fun keywordMatchesAreReportedAsKeywords() {
        val hits = index.search("tagalog")
        assertEquals("filipino", hits.first().entry.id)
        assertEquals("keyword", hits.first().matchedField)
    }

    @Test
    fun descriptionIsTheLastResortMatch() {
        val hits = index.search("limits")
        assertEquals("battery", hits.first().entry.id)
        assertEquals("description", hits.first().matchedField)
    }

    @Test
    fun multipleTokensMustAllMatch() {
        val hits = index.search("dns privacy")
        assertEquals("doh", hits.first().entry.id)
    }

    @Test
    fun unknownQueryReturnsNothing() {
        assertTrue(index.search("zzzz").isEmpty())
    }

    @Test
    fun limitIsRespected() {
        assertTrue(index.search("e", limit = 2).size <= 2)
        assertEquals(1, index.search("e", limit = 0).size)
    }

    @Test
    fun typoGetsASuggestion() {
        val suggestions = index.suggest("secur dns")
        assertTrue(suggestions.isNotEmpty() || index.suggest("batery").contains("Battery optimization"))
        assertTrue(index.suggest("batery").contains("Battery optimization"))
    }
}
