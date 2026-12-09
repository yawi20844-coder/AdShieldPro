package com.adshield.pro.core

import com.adshield.pro.core.rules.RuleLinter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R20-02 / EV-015 - linting user-authored rules before they are saved.
 *
 * Every case here is a mistake a user can actually paste: a whole TLD, a duplicate block, a
 * block and an allow for the same domain, a rule already covered by its parent, and plain prose.
 */
class RuleLinterTest {

    private fun codes(text: String) = RuleLinter.lint(text).findings.map { it.code }

    @Test
    fun cleanRulesProduceNoFindings() {
        val report = RuleLinter.lint(
            """
            ! my rules
            ||ads.example.com^
            0.0.0.0 metrics.example.net
            @@||login.example.org^
            """.trimIndent(),
        )
        assertFalse(report.hasErrors)
        assertEquals(0, report.findings.size)
        assertEquals(3, report.rules)
    }

    @Test
    fun wholeTopLevelDomainIsRejected() {
        val report = RuleLinter.lint("||com^")
        assertTrue(report.hasErrors)
        assertEquals("TLD_WIDE", report.errors.single().code)
    }

    @Test
    fun malformedDomainIsRejected() {
        val report = RuleLinter.lint("||ads..example.com^")
        assertTrue(report.hasErrors)
        assertEquals("INVALID_DOMAIN", report.errors.single().code)
    }

    @Test
    fun proseIsRejectedAsUnrecognised() {
        val report = RuleLinter.lint("please block all the ads")
        assertTrue(report.hasErrors)
        assertEquals("UNRECOGNISED", report.errors.single().code)
    }

    @Test
    fun duplicateRuleIsAWarning() {
        val report = RuleLinter.lint("||ads.example.com^\n||ads.example.com^")
        assertEquals(listOf("DUPLICATE"), report.warnings.map { it.code })
        assertFalse(report.hasErrors)
        assertEquals(2, report.warnings.single().line)
    }

    @Test
    fun allowAndBlockForTheSameDomainConflicts() {
        val report = RuleLinter.lint("||example.com^\n@@||example.com^")
        assertTrue(report.hasErrors)
        assertTrue(report.errors.any { it.code == "ALLOW_BLOCK_CONFLICT" })
        assertTrue(report.errors.any { it.message.contains("Allow rules win") })
    }

    @Test
    fun subdomainRuleIsMarkedAsShadowed() {
        val report = RuleLinter.lint("||example.com^\n||ads.example.com^")
        val shadow = report.findings.single { it.code == "SHADOWED" }
        assertEquals(RuleLinter.Severity.INFO, shadow.severity)
        assertEquals(2, shadow.line)
        assertFalse(report.hasErrors)
    }

    @Test
    fun hostsLineWithNoDomainIsFlagged() {
        val report = RuleLinter.lint("0.0.0.0")
        assertEquals("HOSTS_MALFORMED", report.warnings.single().code)
    }

    @Test
    fun localhostHostsEntriesAreIgnored() {
        val report = RuleLinter.lint("127.0.0.1 localhost")
        assertEquals(0, report.findings.size)
        assertEquals(0, report.rules)
    }

    @Test
    fun optionsAndPathsAreStrippedBeforeValidation() {
        val report = RuleLinter.lint("||ads.example.com^${'$'}important\n||banner.example.com/path")
        assertEquals(0, report.errors.size)
        assertEquals(2, report.rules)
        assertEquals("PATH_IGNORED", report.warnings.single().code)
    }

    @Test
    fun findingsAreOrderedByLine() {
        val report = RuleLinter.lint("||ads.example.com^\n||ads.example.com^\n||com^")
        assertEquals(report.findings.map { it.line }.sorted(), report.findings.map { it.line })
    }

    @Test
    fun summaryReportsCounts() {
        val report = RuleLinter.lint("||ads.example.com^\n||ads.example.com^")
        assertTrue(report.summary.contains("1 error") || report.summary.contains("0 error"))
        assertTrue(report.summary.contains("warning"))
    }
}
