package com.adshield.pro.core

import com.adshield.pro.core.presentation.FilterSourceHealthPresenter
import com.adshield.pro.domain.model.FilterListSource
import com.adshield.pro.domain.model.RuleCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R3-02 - the grade shown on a source card must come from the counters that source reports. */
class FilterSourceHealthPresenterTest {

    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun source(
        rules: Int = 5_000,
        duplicates: Int = 10,
        updatedDaysAgo: Long? = 1,
        status: String = "Bundled / Ready",
        enabled: Boolean = true,
    ) = FilterListSource(
        id = "easyList",
        name = "EasyList",
        description = "Ads",
        url = "https://example.com/list.txt",
        licenseName = "CC BY-SA",
        category = RuleCategory.ADS,
        isBuiltIn = true,
        isEnabled = enabled,
        ruleCount = rules,
        duplicateCount = duplicates,
        lastUpdatedEpochMs = updatedDaysAgo?.let { now - it * day } ?: 0L,
        lastStatusMessage = status,
    )

    @Test
    fun healthySourceScoresAnA() {
        val card = FilterSourceHealthPresenter.scorecard(source(), now)
        assertEquals("A", card.grade)
        assertTrue(card.usable)
        assertEquals("A · ${card.score}", FilterSourceHealthPresenter.badge(card))
        assertNull(FilterSourceHealthPresenter.headline(card))
    }

    @Test
    fun failureStatusIsSurfaced() {
        val card = FilterSourceHealthPresenter.scorecard(source(status = "Sync failed: HTTP 503"), now)
        assertNotNull(FilterSourceHealthPresenter.headline(card))
        assertTrue(FilterSourceHealthPresenter.headline(card)!!.contains("503"))
    }

    @Test
    fun plainStatusTextIsNotTreatedAsAnError() {
        val card = FilterSourceHealthPresenter.scorecard(source(status = "Bundled / Ready"), now)
        assertTrue(card.findings.none { it.message.contains("failed") })
    }

    @Test
    fun emptySourceIsUnusable() {
        val card = FilterSourceHealthPresenter.scorecard(source(rules = 0, duplicates = 0), now)
        assertEquals("F", card.grade)
        assertTrue(!card.usable)
        assertNotNull(FilterSourceHealthPresenter.headline(card))
    }

    @Test
    fun staleSourceIsDisclosed() {
        val card = FilterSourceHealthPresenter.scorecard(source(updatedDaysAgo = 60), now)
        assertTrue(FilterSourceHealthPresenter.headline(card)!!.contains("60 days"))
    }

    @Test
    fun neverDownloadedSourceHasNoRefreshDate() {
        val card = FilterSourceHealthPresenter.scorecard(source(updatedDaysAgo = null), now)
        assertTrue(card.findings.any { it.message.contains("freshness cannot be verified") })
    }

    @Test
    fun disabledSourceIsReportedAsOff() {
        val card = FilterSourceHealthPresenter.scorecard(source(enabled = false), now)
        assertEquals("OFF", card.grade)
    }

    @Test
    fun summaryMentionsWeakestSource() {
        val weak = source(rules = 20, duplicates = 10, updatedDaysAgo = 90)
        val summary = FilterSourceHealthPresenter.summary(listOf(source(), weak), now)
        assertTrue(summary.contains("EasyList"))
        assertEquals("No filter sources configured.", FilterSourceHealthPresenter.summary(emptyList(), now))
    }
}
