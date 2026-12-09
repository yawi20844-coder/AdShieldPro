package com.adshield.pro.core

import com.adshield.pro.core.search.RuleQuery
import com.adshield.pro.core.search.RuleQuery.Field
import com.adshield.pro.core.search.RuleQuery.Result
import com.adshield.pro.core.search.RuleQuery.Row
import com.adshield.pro.core.search.RuleQuery.RuleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R22-F01. The defect being prevented: an unvalidated substring filter that can
 * silently ignore what the user typed, and a negation that matches rows which lack the field entirely.
 */
class RuleQueryTest {

    private val now = 1_780_000_000_000L

    private fun ok(text: String) = (RuleQuery.parse(text, now) as Result.Ok).query
    private fun err(text: String) = (RuleQuery.parse(text, now) as Result.Error).message

    private val blockAds = Row(
        RuleType.BLOCK, "||ads.example.com^", "ad network",
        app = "com.chrome", createdAtMs = now - 3_600_000L
    )
    private val allowSite = Row(
        RuleType.ALLOW, "@@||good.example.com^", "exception",
        createdAtMs = now - 7 * 86_400_000L
    )
    private val cosmetic = Row(RuleType.COSMETIC, "example.com##.banner", "banner", source = "easylist")

    @Test
    fun anEmptyQueryMatchesEverything() {
        val q = ok("")
        assertTrue(q.isEmpty)
        assertTrue(RuleQuery.matches(q, blockAds))
        assertEquals("everything", q.describe())
    }

    @Test
    fun bareTextSearchesPatternCommentAndApp() {
        assertTrue(RuleQuery.matches(ok("ads.example"), blockAds))
        assertTrue(RuleQuery.matches(ok("AD NETWORK"), blockAds))
        assertTrue(RuleQuery.matches(ok("chrome"), blockAds))
        assertFalse(RuleQuery.matches(ok("nothing-here"), blockAds))
    }

    @Test
    fun typeFiltersByTheClosedSet() {
        assertTrue(RuleQuery.matches(ok("type:block"), blockAds))
        assertFalse(RuleQuery.matches(ok("type:allow"), blockAds))
        assertTrue(err("type:banana").contains("unknown type"))
    }

    @Test
    fun anUnknownFieldIsAnErrorNotAWord() {
        assertTrue(err("colour:red").contains("unknown field"))
        assertEquals(Field.APP, ok("app:chrome").clauses.single().field)
    }

    @Test
    fun anEmptyValueIsAnError() {
        assertTrue(err("type:").contains("no value"))
        assertTrue(err("app:").contains("no value"))
    }

    @Test
    fun quotedValuesKeepSpaces() {
        val q = ok("app:\"google chrome\"")
        assertEquals("google chrome", q.clauses.single().value)
        assertTrue(err("app:\"unclosed").contains("not closed"))
    }

    @Test
    fun negationDoesNotMatchRowsWithoutTheField() {
        assertFalse("a rule with no app must not satisfy -app:chrome", RuleQuery.matches(ok("-app:chrome"), allowSite))
        assertTrue(RuleQuery.matches(ok("-app:chrome"), Row(RuleType.BLOCK, "x", app = "com.firefox")))
        assertFalse(RuleQuery.matches(ok("-app:chrome"), blockAds))
    }

    @Test
    fun negationAppliesPerClauseNotToTheQuery() {
        // "type:block -app:chrome" must still require type:block.
        assertFalse(RuleQuery.matches(ok("type:block -app:chrome"), blockAds))
        assertTrue(RuleQuery.matches(ok("type:block -app:firefox"), blockAds))
        assertFalse(RuleQuery.matches(ok("type:block -app:firefox"), allowSite))
    }

    @Test
    fun clausesAreAnded() {
        assertTrue(RuleQuery.matches(ok("type:cosmetic source:easylist"), cosmetic))
        assertFalse(RuleQuery.matches(ok("type:cosmetic source:other"), cosmetic))
    }

    @Test
    fun sinceAcceptsHoursDaysAndWeeks() {
        assertEquals(3_600_000L, RuleQuery.duration("1h"))
        assertEquals(7 * 86_400_000L, RuleQuery.duration("7d"))
        assertEquals(14 * 86_400_000L, RuleQuery.duration("2w"))
        listOf("7", "0d", "-3d", "7m", "", "d").forEach {
            assertEquals("\"$it\" must be rejected", null, RuleQuery.duration(it))
        }
    }

    @Test
    fun sinceUsesTheSuppliedClock() {
        assertTrue(RuleQuery.matches(ok("since:7d"), blockAds))
        assertTrue(RuleQuery.matches(ok("since:7d"), allowSite))
        assertFalse(RuleQuery.matches(ok("since:1d"), allowSite))
        assertFalse(RuleQuery.matches(ok("since:1d"), Row(RuleType.BLOCK, "x", createdAtMs = 0L)))
        assertTrue(err("since:").contains("no value"))
        assertTrue(err("since:soon").contains("7d"))
    }

    @Test
    fun domainSearchesPatternAndComment() {
        assertTrue(RuleQuery.matches(ok("domain:banner"), cosmetic))
        assertTrue(RuleQuery.matches(ok("domain:example.com"), cosmetic))
    }

    @Test
    fun sourceIsMatchedWhenPresent() {
        assertTrue(RuleQuery.matches(ok("source:easylist"), cosmetic))
        assertFalse(RuleQuery.matches(ok("source:easylist"), blockAds))
    }

    @Test
    fun wildcardsAreLiteral() {
        assertFalse(RuleQuery.matches(ok("domain:*"), cosmetic))
        assertTrue(RuleQuery.matches(ok("domain:example.com"), cosmetic))
    }

    @Test
    fun inputAndClauseCountsAreBounded() {
        assertTrue(err("a".repeat(600)).contains("longer than"))
        val many = (1..12).joinToString(" ") { "type:block" }
        assertTrue(err(many).contains("clauses"))
        assertTrue(err("app:" + "a".repeat(200)).contains("longer than"))
    }

    @Test
    fun controlCharactersAreRejected() {
        assertTrue(err("app:chr\u0000ome").contains("control character"))
    }

    @Test
    fun describeAndToTextRoundTrip() {
        val q = ok("type:block -app:\"google chrome\" since:7d")
        assertTrue(q.describe().contains("not app:google chrome"))
        assertTrue(q.describe().contains("since 7d"))
        val again = ok(q.toText())
        assertEquals(q.clauses.size, again.clauses.size)
        assertEquals(q.clauses.map { it.field }, again.clauses.map { it.field })
        assertEquals(q.clauses.map { it.value }, again.clauses.map { it.value })
    }

    @Test
    fun tabsAndTrailingSpaceAreForgiving() {
        val q = ok("  type:block\t  ")
        assertEquals(1, q.clauses.size)
        assertEquals(Field.TYPE, q.clauses.single().field)
    }

    @Test
    fun aLoneMinusIsIgnoredRatherThanAClause() {
        assertEquals(0, ok("-").clauses.size)
        assertEquals(0, ok(" - ").clauses.size)
    }

    @Test
    fun parsingIsDeterministic() {
        assertEquals(ok("type:block since:7d"), ok("type:block since:7d"))
        assertEquals(RuleQuery.FIELDS.size, 5)
    }
}
