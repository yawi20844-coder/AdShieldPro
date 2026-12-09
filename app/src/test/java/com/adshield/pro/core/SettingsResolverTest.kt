package com.adshield.pro.core

import com.adshield.pro.core.settings.SettingsResolver
import com.adshield.pro.core.settings.SettingsResolver.AdjustmentKind
import com.adshield.pro.core.settings.SettingsResolver.Raw
import com.adshield.pro.domain.model.DnsProtocol
import com.adshield.pro.domain.model.ProtectionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R13-F01. The defect being prevented: a stored value that cannot be read is
 * silently presented as a choice the user made, and contradictory settings are never mentioned.
 */
class SettingsResolverTest {

    @Test
    fun absentSettingsResolveToTheDocumentedDefaultsWithoutNoise() {
        val resolution = SettingsResolver.resolve(Raw())
        val effective = resolution.effective
        assertEquals(ProtectionMode.STANDARD, effective.protectionMode)
        assertEquals(DnsProtocol.DOH, effective.dnsProtocol)
        assertEquals(SettingsResolver.DEFAULT_RETENTION_DAYS, effective.logRetentionDays)
        assertEquals(SettingsResolver.DEFAULT_UPDATE_INTERVAL_HOURS, effective.updateIntervalHours)
        assertEquals(SettingsResolver.DEFAULT_DETAILED_LOGGING, effective.detailedDnsLogging)
        assertEquals(SettingsResolver.CURRENT_SETTINGS_VERSION, effective.settingsVersion)
        assertTrue("an absent key is not a repair", resolution.adjustments.isEmpty())
    }

    @Test
    fun anUnknownProtectionModeIsReportedNotSwallowed() {
        val resolution = SettingsResolver.resolve(Raw(protectionMode = "TURBO"))
        assertEquals(ProtectionMode.STANDARD, resolution.effective.protectionMode)
        val adjustment = resolution.adjustments.single()
        assertEquals("protectionMode", adjustment.field)
        assertEquals(AdjustmentKind.UNKNOWN_VALUE, adjustment.kind)
        assertEquals("TURBO", adjustment.storedValue)
        assertEquals("STANDARD", adjustment.effectiveValue)
        assertTrue(adjustment.note.contains("documented default"))
    }

    @Test
    fun anUnknownProtocolIsReported() {
        val resolution = SettingsResolver.resolve(Raw(dnsProtocol = "dnscrypt"))
        assertEquals(DnsProtocol.DOH, resolution.effective.dnsProtocol)
        assertEquals("dnsProtocol", resolution.adjustments.single().field)
    }

    @Test
    fun validValuesProduceNoAdjustments() {
        val resolution = SettingsResolver.resolve(
            Raw(
                protectionMode = ProtectionMode.STRICT.name,
                dnsProtocol = DnsProtocol.DOT.name,
                logRetentionDays = 14,
                updateIntervalHours = 48
            )
        )
        assertTrue(resolution.adjustments.isEmpty())
        assertEquals(ProtectionMode.STRICT, resolution.effective.protectionMode)
        assertEquals(DnsProtocol.DOT, resolution.effective.dnsProtocol)
        assertEquals(14, resolution.effective.logRetentionDays)
    }

    @Test
    fun anOutOfRangeRetentionIsClampedAndDisclosed() {
        val high = SettingsResolver.resolve(Raw(logRetentionDays = 500))
        assertEquals(90, high.effective.logRetentionDays)
        val adjustment = high.adjustments.single()
        assertEquals(AdjustmentKind.OUT_OF_RANGE, adjustment.kind)
        assertEquals("500", adjustment.storedValue)
        assertEquals("90", adjustment.effectiveValue)

        val low = SettingsResolver.resolve(Raw(logRetentionDays = 0))
        assertEquals(1, low.effective.logRetentionDays)
    }

    @Test
    fun rangeBoundariesThemselvesAreNotAdjustments() {
        val low = SettingsResolver.resolve(Raw(logRetentionDays = 1, updateIntervalHours = 6))
        val high = SettingsResolver.resolve(Raw(logRetentionDays = 90, updateIntervalHours = 168))
        assertTrue(low.adjustments.isEmpty())
        assertTrue(high.adjustments.isEmpty())
    }

    @Test
    fun anOutOfRangeIntervalIsClampedAndDisclosed() {
        val resolution = SettingsResolver.resolve(Raw(updateIntervalHours = 1))
        assertEquals(6, resolution.effective.updateIntervalHours)
        assertEquals("updateIntervalHours", resolution.adjustments.single().field)
    }

    @Test
    fun anIntervalStoredWhileAutoUpdateIsOffIsReportedButKept() {
        val resolution = SettingsResolver.resolve(
            Raw(autoUpdateFilters = false, updateIntervalHours = 72)
        )
        val conflict = resolution.conflicts.single()
        assertEquals("orphaned_update_interval", conflict.id)
        assertEquals(SettingsResolver.Severity.INFO, conflict.severity)
        assertEquals("the value must survive so re-enabling restores it", 72, resolution.effective.updateIntervalHours)
        assertTrue(conflict.explanation.contains("kept"))
    }

    @Test
    fun noOrphanedConflictWhenNoIntervalWasEverStored() {
        val resolution = SettingsResolver.resolve(Raw(autoUpdateFilters = false))
        assertTrue(resolution.conflicts.none { it.id == "orphaned_update_interval" })
    }

    @Test
    fun detailedLoggingWithALongWindowIsAWarningAtTheBoundary() {
        val atBoundary = SettingsResolver.resolve(
            Raw(detailedDnsLogging = true, logRetentionDays = SettingsResolver.LONG_RETENTION_THRESHOLD_DAYS)
        )
        assertTrue(atBoundary.conflicts.any { it.id == "long_retention_with_detailed_logging" })

        val under = SettingsResolver.resolve(
            Raw(detailedDnsLogging = true, logRetentionDays = SettingsResolver.LONG_RETENTION_THRESHOLD_DAYS - 1)
        )
        assertTrue(under.conflicts.none { it.id == "long_retention_with_detailed_logging" })

        val loggingOff = SettingsResolver.resolve(
            Raw(detailedDnsLogging = false, logRetentionDays = 90)
        )
        assertTrue(loggingOff.conflicts.none { it.id == "long_retention_with_detailed_logging" })
    }

    @Test
    fun bootStartWithNoActivePreferenceIsReported() {
        val resolution = SettingsResolver.resolve(Raw(autoStartOnBoot = true, vpnShouldRemainActive = false))
        val conflict = resolution.conflicts.single { it.id == "boot_start_without_active_preference" }
        assertEquals(SettingsResolver.Severity.WARNING, conflict.severity)
        assertTrue(conflict.explanation.contains("nothing to restore"))
    }

    @Test
    fun bootStartWithAnActivePreferenceIsClean() {
        val resolution = SettingsResolver.resolve(
            Raw(autoStartOnBoot = true, vpnShouldRemainActive = true, logRetentionDays = 7)
        )
        assertTrue(resolution.conflicts.none { it.id == "boot_start_without_active_preference" })
    }

    @Test
    fun aFutureVersionIsReportedAndNothingIsReset() {
        val resolution = SettingsResolver.resolve(
            Raw(settingsVersion = SettingsResolver.CURRENT_SETTINGS_VERSION + 3, logRetentionDays = 45)
        )
        val adjustment = resolution.adjustments.single()
        assertEquals(AdjustmentKind.FUTURE_VERSION, adjustment.kind)
        assertEquals(45, resolution.effective.logRetentionDays)
        assertEquals(SettingsResolver.CURRENT_SETTINGS_VERSION, resolution.effective.settingsVersion)
        assertTrue(adjustment.note.contains("preserved"))
    }

    @Test
    fun anAbsentVersionIsTreatedAsCurrentWithoutAnAdjustment() {
        val resolution = SettingsResolver.resolve(Raw(logRetentionDays = 7))
        assertTrue(resolution.adjustments.none { it.field == "settingsVersion" })
        assertEquals(SettingsResolver.CURRENT_SETTINGS_VERSION, resolution.effective.settingsVersion)
    }

    @Test
    fun resolutionIsIdempotent() {
        val first = SettingsResolver.resolve(
            Raw(logRetentionDays = 500, protectionMode = "NOPE", updateIntervalHours = 12, autoUpdateFilters = false)
        )
        val second = SettingsResolver.resolve(first.effective.asRaw())
        assertEquals(first.effective, second.effective)
        assertTrue("re-resolving a resolved configuration must not invent repairs", second.adjustments.isEmpty())
    }

    @Test
    fun arbitraryStoredTextNeverThrows() {
        val junk = listOf("", " ", "0", "-1", "STANDARD ", "standard", "😀", "x".repeat(500), "NULL", "{}")
        for (value in junk) {
            val resolution = SettingsResolver.resolve(
                Raw(protectionMode = value, dnsProtocol = value)
            )
            assertEquals(ProtectionMode.STANDARD, resolution.effective.protectionMode)
            assertEquals(DnsProtocol.DOH, resolution.effective.dnsProtocol)
        }
    }

    @Test
    fun adjustmentsAreOrderedDeterministically() {
        val raw = Raw(protectionMode = "BAD", dnsProtocol = "WORSE", logRetentionDays = -5, updateIntervalHours = 0)
        val a = SettingsResolver.resolve(raw)
        val b = SettingsResolver.resolve(raw)
        assertEquals(a.adjustments.map { it.field }, b.adjustments.map { it.field })
        assertEquals(
            listOf("dnsProtocol", "logRetentionDays", "protectionMode", "updateIntervalHours"),
            a.adjustments.map { it.field }
        )
    }

    @Test
    fun everyAdjustmentExplainsItself() {
        val resolution = SettingsResolver.resolve(
            Raw(protectionMode = "BAD", logRetentionDays = 12_000, settingsVersion = 99)
        )
        assertEquals(3, resolution.adjustments.size)
        assertTrue(resolution.adjustments.all { it.note.isNotBlank() })
    }

    @Test
    fun aCleanResolutionSaysSoAndADirtyOneDoesNot() {
        val clean = SettingsResolver.resolve(Raw(vpnShouldRemainActive = true))
        assertTrue(clean.isClean)
        assertEquals("Settings resolve cleanly.", clean.describeForUser())

        val repaired = SettingsResolver.resolve(Raw(protectionMode = "BAD"))
        assertFalse(repaired.isClean)
        assertTrue(repaired.describeForUser().contains("replaced"))

        val conflicted = SettingsResolver.resolve(Raw(autoUpdateFilters = false, updateIntervalHours = 24))
        assertTrue(conflicted.describeForUser().contains("need attention"))
    }

    @Test
    fun conflictsAreOrderedAndCarryTheirFields() {
        val resolution = SettingsResolver.resolve(
            Raw(autoUpdateFilters = false, updateIntervalHours = 24, logRetentionDays = 60)
        )
        assertEquals(listOf("long_retention_with_detailed_logging", "orphaned_update_interval"), resolution.conflicts.map { it.id })
        assertTrue(resolution.conflicts.all { it.fields.size >= 2 && it.explanation.isNotBlank() })
    }
}
