package com.adshield.pro.core

import com.adshield.pro.core.supplychain.SbomEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for SBOM advisory matching.
 *
 * Defect pinned: `matchesPattern` used `id.startsWith(advisoryPattern)`, which treats a Maven
 * artifact name as a string prefix. Measured on the old code, a component at
 * `org.apache.logging.log4j:log4j-core-api` 2.10.0 was reported as affected by CVE-2021-44228 -
 * a CRITICAL Log4Shell finding for a library the advisory does not cover, because its coordinate
 * merely starts with the vulnerable one.
 *
 * A false CRITICAL on an untouched dependency trains the operator to ignore the SBOM, which is
 * how a real finding gets missed. Matching is now coordinate-boundary aware: a pattern may name
 * the exact coordinate, a whole group, or a deliberate partial-artifact family ending in '-'.
 */
class SbomEngineTest {

    private val now = 1_700_000_000_000L

    private fun evaluate(coord: String, version: String): List<String> {
        val toml = """
            [versions]
            v = "$version"

            [libraries]
            lib = { module = "$coord", version.ref = "v" }
        """.trimIndent()
        val components = SbomEngine.parseVersionCatalog(toml)
        val sbom = SbomEngine.buildSbom("test", components, now)
        return SbomEngine.evaluate(sbom, nowMs = now).findings.map { it.advisory.id }
    }

    @Test
    fun theVulnerableCoordinateIsStillDetected() {
        assertTrue(
            "log4j-core 2.10.0 is affected by CVE-2021-44228",
            evaluate("org.apache.logging.log4j:log4j-core", "2.10.0").contains("CVE-2021-44228")
        )
    }

    @Test
    fun aDifferentArtifactSharingThePrefixIsNotAffected() {
        // This produced a false CRITICAL before the fix.
        assertEquals(
            "log4j-core-api is a different artifact with a different vulnerability history",
            emptyList<String>(),
            evaluate("org.apache.logging.log4j:log4j-core-api", "2.10.0")
        )
    }

    @Test
    fun aShorterCoordinateIsNotAffected() {
        assertEquals(emptyList<String>(), evaluate("org.apache.logging.log4j:log4j", "2.10.0"))
    }

    @Test
    fun aFixedVersionIsNotReported() {
        assertEquals(
            "2.20.0 is past the fix",
            emptyList<String>(),
            evaluate("org.apache.logging.log4j:log4j-core", "2.20.0")
        )
    }

    @Test
    fun versionRangesAreHalfOpenAndCorrect() {
        assertEquals(true, SbomEngine.versionInRange("2.0.0", ">=2.0.0 <2.15.0"))
        assertEquals(true, SbomEngine.versionInRange("2.10.0", ">=2.0.0 <2.15.0"))
        assertEquals(false, SbomEngine.versionInRange("2.15.0", ">=2.0.0 <2.15.0"))
        assertEquals(false, SbomEngine.versionInRange("2.17.0", ">=2.0.0 <2.15.0"))
        assertEquals(true, SbomEngine.versionInRange("1.9.0", "<2.0.0"))
    }

    @Test
    fun anUnsupportedRangeIsReportedNotGuessed() {
        // Returning null means "cannot check"; the engine must then say so rather than
        // silently treating the component as clean or vulnerable.
        assertNull(SbomEngine.versionInRange("2.10.0", "some-nonsense-range"))
        assertNull(SbomEngine.versionInRange("2.10.0", "JDK-specific"))
    }

    @Test
    fun unparseableVersionsNeverThrow() {
        // Hostile or malformed versions must be handled deterministically.
        assertTrue(SbomEngine.compareVersions("", "1.0") < 0)
        assertTrue(SbomEngine.compareVersions("abc", "1.0") < 0)
        assertEquals(0, SbomEngine.compareVersions("1.0.0", "1.0"))
        assertTrue(SbomEngine.compareVersions("1.0.1", "1.0") > 0)
    }

    @Test
    fun prereleaseSortsBeforeItsRelease() {
        assertTrue(SbomEngine.compareVersions("2.15.0-rc1", "2.15.0") < 0)
        assertTrue(SbomEngine.compareVersions("2.15.0-alpha", "2.15.0-rc1") < 0)
        assertTrue(SbomEngine.compareVersions("2.15.0", "2.15.0-rc1") > 0)
    }

    @Test
    fun anEmptySbomCannotSupportAnyClaim() {
        val sbom = SbomEngine.buildSbom("empty", emptyList(), now)
        val eval = SbomEngine.evaluate(sbom, nowMs = now)
        assertTrue(eval.findings.isEmpty())
        assertTrue(
            "the notes must say the SBOM cannot support a claim",
            eval.notes.any { it.contains("cannot support any vulnerability claim") }
        )
    }

    @Test
    fun aCleanResultIsNeverACleanBillOfHealth() {
        val sbom = SbomEngine.buildSbom(
            "t",
            SbomEngine.parseVersionCatalog(
                """
                [versions]
                v = "2.20.0"
                [libraries]
                lib = { module = "org.apache.logging.log4j:log4j-core", version.ref = "v" }
                """.trimIndent()
            ),
            now
        )
        val eval = SbomEngine.evaluate(sbom, nowMs = now)
        assertTrue(eval.findings.isEmpty())
        assertTrue(
            "absence of a match in a point-in-time snapshot is not a clean bill of health",
            eval.notes.any { it.contains("NOT a clean bill of health") }
        )
    }

    @Test
    fun theSbomHashIsStableAcrossOrdering() {
        val a = SbomEngine.parseVersionCatalog(
            """
            [versions]
            x = "1.0"
            y = "2.0"
            [libraries]
            bb = { module = "g:b", version.ref = "y" }
            aa = { module = "g:a", version.ref = "x" }
            """.trimIndent()
        )
        val b = a.reversed()
        assertEquals(
            "the content hash must not depend on declaration order",
            SbomEngine.buildSbom("p", a, now).contentHash,
            SbomEngine.buildSbom("p", b, now).contentHash
        )
    }

    @Test
    fun licenseClassesAreClassifiedWithoutSurprise() {
        assertEquals(SbomEngine.LicenseClass.PERMISSIVE, SbomEngine.licenseClassOf("Apache-2.0"))
        assertEquals(SbomEngine.LicenseClass.PERMISSIVE, SbomEngine.licenseClassOf("MIT"))
        assertEquals(SbomEngine.LicenseClass.STRONG_COPYLEFT, SbomEngine.licenseClassOf("GPL-3.0"))
        assertEquals(SbomEngine.LicenseClass.UNKNOWN, SbomEngine.licenseClassOf(null))
        assertFalse(
            "an empty license is not permissive",
            SbomEngine.licenseClassOf("") == SbomEngine.LicenseClass.PERMISSIVE
        )
    }
}
