package com.adshield.pro.core

import com.adshield.pro.core.backup.ExportRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-13 / EV-026 - a settings export must be safe to paste into a support ticket. */
class ExportRedactorTest {

    @Test
    fun historyAndIdentifiersAreRemoved() {
        val export = mapOf(
            "version" to "3.2.0",
            "history" to listOf(mapOf("domain" to "news.example.com")),
            "deviceId" to "abc-123",
            "settings" to mapOf("strictMode" to true, "perAppStats" to mapOf("com.game" to 12)),
        )
        val result = ExportRedactor.redact(export)
        assertEquals(setOf("history", "deviceId", "settings.perAppStats"), result.removedKeys.toSet())
        assertEquals("3.2.0", result.data["version"])
        assertTrue(result.changed)
        assertTrue(result.summary.contains("removed"))
    }

    @Test
    fun urlQueryStringsAndCredentialsAreScrubbed() {
        val export = mapOf(
            "dohUrl" to "https://user:pass@dns.example.com/dns-query?token=secret",
            "note" to "kept",
        )
        val result = ExportRedactor.redact(export)
        assertEquals("https://dns.example.com/dns-query", result.data["dohUrl"])
        assertEquals(1, result.scrubbedValues)
        assertEquals("kept", result.data["note"])
    }

    @Test
    fun cleanExportIsUnchanged() {
        val export = mapOf("version" to "3.2.0", "mode" to "strict", "rules" to listOf("||ads.example.com^"))
        val result = ExportRedactor.redact(export)
        assertFalse(result.changed)
        assertEquals("Nothing sensitive was found in this export.", result.summary)
        assertEquals(export, result.data)
    }

    @Test
    fun sensitiveKeysAreMatchedCaseInsensitivelyAndNested() {
        val export = mapOf(
            "Root" to mapOf(
                "AccessToken" to "xyz",
                "Child" to listOf(mapOf("SSID" to "HomeWiFi", "name" to "ok")),
            ),
        )
        val result = ExportRedactor.redact(export)
        assertEquals(listOf("Root.AccessToken", "Root.Child[].SSID"), result.removedKeys)
    }

    @Test
    fun numbersAndBooleansSurvive() {
        val export = mapOf("blocked" to 1200L, "enabled" to true, "ratio" to 0.5)
        val result = ExportRedactor.redact(export)
        assertEquals(1200L, result.data["blocked"])
        assertEquals(true, result.data["enabled"])
        assertEquals(0.5, result.data["ratio"])
    }

    @Test
    fun ipAddressKeysAreRemoved() {
        val result = ExportRedactor.redact(mapOf("network" to mapOf("ipAddress" to "192.168.1.2", "ssid" to "Cafe")))
        assertEquals(2, result.removedKeys.size)
        assertEquals(emptyMap<String, Any?>(), result.data["network"])
    }
}
