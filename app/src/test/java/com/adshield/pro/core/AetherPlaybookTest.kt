package com.adshield.pro.core

import com.adshield.pro.core.intel.AetherPlaybook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for rule-conflict detection.
 *
 * Defect pinned: conflicts were detected only when the SAME normalized domain appeared in both
 * an allowlist and a blocklist. The common and more dangerous shape - a broad block with a
 * narrower allow underneath it, or a broad allow that makes a block unreachable - was reported as
 * no conflict at all, so the operator was told the two lists agreed when they silently disagreed.
 *
 * The three shapes are now distinguished because they need different fixes:
 *   exact       - same domain on both sides (allow wins by documented precedence)
 *   narrower    - block "example.com", allow "ads.example.com" (allow wins for that branch only)
 *   unreachable - allow "example.com", block "ads.example.com" (the block can never take effect)
 */
class AetherPlaybookTest {

    private fun conflicts(allow: Map<String, Set<String>>, block: Map<String, Set<String>>) =
        AetherPlaybook.detectConflicts(allow, block)

    @Test
    fun anIdenticalDomainOnBothSidesIsAConflict() {
        val c = conflicts(mapOf("user" to setOf("example.com")), mapOf("feed" to setOf("example.com")))
        assertEquals(1, c.size)
        assertEquals("user", c.first().allowSource)
        assertEquals("feed", c.first().blockSource)
        assertTrue("must state which rule wins", c.first().resolution.contains("wins"))
    }

    @Test
    fun aNarrowAllowInsideABroadBlockIsAConflict() {
        // This was silently reported as no conflict before the fix.
        val c = conflicts(
            mapOf("user" to setOf("ads.example.com")),
            mapOf("feed" to setOf("example.com"))
        )
        assertEquals("a nested allow must be surfaced", 1, c.size)
        assertEquals("ads.example.com", c.first().domain)
        assertTrue(
            "the resolution must explain that only the branch is allowed",
            c.first().resolution.contains("narrower") || c.first().resolution.contains("branch")
        )
    }

    @Test
    fun aBroadAllowThatMakesABlockUnreachableIsAConflict() {
        val c = conflicts(
            mapOf("user" to setOf("example.com")),
            mapOf("feed" to setOf("ads.example.com"))
        )
        assertEquals("an unreachable block must be surfaced", 1, c.size)
        assertTrue(
            "the resolution must say the block cannot take effect, was: ${c.first().resolution}",
            c.first().resolution.contains("can never take effect") ||
                c.first().resolution.contains("narrow it")
        )
    }

    @Test
    fun unrelatedDomainsAreNotAConflict() {
        val c = conflicts(
            mapOf("user" to setOf("ads.example.com")),
            mapOf("feed" to setOf("tracker.other.net"))
        )
        assertTrue("different namespaces do not conflict", c.isEmpty())
    }

    @Test
    fun lookalikeSuffixesAreNotTreatedAsNested() {
        // "notexample.com" ENDS with "example.com" as a string but is a different registrable
        // domain. A naive endsWith would invent a conflict between two unrelated names.
        val c = conflicts(
            mapOf("user" to setOf("notexample.com")),
            mapOf("feed" to setOf("example.com"))
        )
        assertTrue("a shared suffix is not a nested rule, was $c", c.isEmpty())
    }

    @Test
    fun caseAndTrailingDotsAreNormalisedBeforeComparison() {
        val c = conflicts(
            mapOf("user" to setOf("Example.COM.")),
            mapOf("feed" to setOf("example.com"))
        )
        assertEquals("normalisation must apply to both sides", 1, c.size)
        assertEquals("example.com", c.first().domain)
    }

    @Test
    fun conflictsAreSortedForStableDisplay() {
        val c = conflicts(
            mapOf("user" to setOf("b.example", "a.example")),
            mapOf("feed" to setOf("a.example", "b.example"))
        )
        assertEquals(listOf("a.example", "b.example"), c.map { it.domain })
    }

    @Test
    fun conflictingInputsNeverThrow() {
        // Hostile inputs must not crash the conflict scanner.
        val c = conflicts(
            mapOf("user" to setOf("", ".", "a..b", "EXAMPLE.COM")),
            mapOf("feed" to setOf("", "example.com"))
        )
        assertTrue("only the real pair conflicts", c.all { it.domain.isNotEmpty() })
    }
}
