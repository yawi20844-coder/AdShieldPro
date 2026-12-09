package com.adshield.pro.core

import com.adshield.pro.core.presentation.DigestPresenter
import com.adshield.pro.domain.model.TimeBucketStat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R3-03 - the digest must be built from the same buckets the chart draws, without double counting. */
class DigestPresenterTest {

    private val day = 86_400_000L
    private val today = 20_000L // epoch day

    private fun bucket(dayOffset: Long, blocked: Long, allowed: Long, total: Long = blocked + allowed) =
        TimeBucketStat(
            label = "d$dayOffset",
            startEpochMs = (today - dayOffset) * day,
            totalQueries = total,
            blockedQueries = blocked,
            allowedQueries = allowed,
        )

    @Test
    fun bucketsAreSummedPerDay() {
        val days = DigestPresenter.toDays(
            listOf(
                bucket(0, blocked = 10, allowed = 20),
                bucket(0, blocked = 5, allowed = 5),
                bucket(1, blocked = 100, allowed = 100),
            ),
        )
        assertEquals(2, days.size)
        assertEquals(15L, days.last().blocked)
        assertEquals(25L, days.last().allowed)
    }

    @Test
    fun invalidBucketsAreDropped() {
        val days = DigestPresenter.toDays(
            listOf(
                TimeBucketStat("bad", 0L, 10, 5, 5),
                TimeBucketStat("neg", (today) * day, -10, -5, -5),
                bucket(0, blocked = 60, allowed = 60),
            ),
        )
        assertEquals(1, days.size)
        assertEquals(60L, days.single().blocked)
    }

    @Test
    fun weeklySplitsPeriodFromThePreviousWeek() {
        val buckets = buildList {
            repeat(7) { add(bucket(it.toLong(), blocked = 50, allowed = 50)) }
            (7L..13L).forEach { add(bucket(it, blocked = 100, allowed = 100)) }
        }
        val digest = DigestPresenter.weekly(buckets, nowMs = today * day)
        assertFalse(digest.insufficientData)
        assertEquals(350L, digest.blocked)
        assertEquals(350L, digest.allowed)
        assertTrue(digest.changeVsPreviousPercent!! < 0.0)
    }

    @Test
    fun emptyDataDoesNotInventAConclusion() {
        val digest = DigestPresenter.weekly(emptyList(), nowMs = today * day)
        assertTrue(digest.insufficientData)
        assertTrue(digest.headline.contains("No DNS activity"))
    }

    @Test
    fun dataOutsideTheWindowFallsBackToEverything() {
        val buckets = listOf(bucket(40, blocked = 200, allowed = 200))
        val digest = DigestPresenter.weekly(buckets, nowMs = today * day)
        assertEquals(200L, digest.blocked)
        assertTrue(digest.insufficientData || digest.changeVsPreviousPercent == null)
    }

    @Test
    fun oneLineIsTheNotificationSentence() {
        val buckets = listOf(bucket(0, blocked = 300, allowed = 700))
        val line = DigestPresenter.oneLine(buckets, nowMs = today * day)
        assertTrue(line.contains("300 blocked"))
    }
}
