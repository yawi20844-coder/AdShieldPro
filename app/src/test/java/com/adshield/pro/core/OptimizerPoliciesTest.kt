package com.adshield.pro.core

import com.adshield.pro.core.optimizer.CleanHistoryDigest
import com.adshield.pro.core.optimizer.CleanupBudgetGuard
import com.adshield.pro.core.optimizer.CleanupValueScore
import com.adshield.pro.core.optimizer.RamPressureAdvice
import com.adshield.pro.core.optimizer.ScanBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R7-01 … R7-09 - the storage and memory policies that guard the optimizer. */
class OptimizerPoliciesTest {

    private val gb = 1024L * 1024 * 1024

    @Test
    fun ordinaryRunProceeds() {
        val verdict = CleanupBudgetGuard.review(selectedFiles = 120, selectedBytes = 40L * 1024 * 1024, automatic = true)
        assertEquals(CleanupBudgetGuard.Action.PROCEED, verdict.action)
        assertTrue(verdict.canDeleteAnything)
    }

    @Test
    fun backgroundRunIsCappedAtTheSoftBudget() {
        val verdict = CleanupBudgetGuard.review(selectedFiles = 3_000, selectedBytes = 200L * 1024 * 1024, automatic = true)
        assertEquals(CleanupBudgetGuard.Action.LIMIT_TO_BUDGET, verdict.action)
        assertEquals(CleanupBudgetGuard.SOFT_MAX_FILES, verdict.allowedFiles)
        assertTrue(verdict.reason.contains("Background clean"))
    }

    @Test
    fun absurdRunIsRefusedEvenInteractively() {
        val verdict = CleanupBudgetGuard.review(selectedFiles = 9_000, selectedBytes = 12L * gb, automatic = false)
        assertEquals(CleanupBudgetGuard.Action.REFUSE, verdict.action)
        assertFalse(verdict.canDeleteAnything)
        assertEquals(0, verdict.allowedFiles)
        assertTrue(verdict.reason.contains("batches"))
    }

    @Test
    fun interactiveRunMayPassTheSoftBudget() {
        val verdict = CleanupBudgetGuard.review(selectedFiles = 3_000, selectedBytes = 400L * 1024 * 1024, automatic = false)
        assertEquals(CleanupBudgetGuard.Action.PROCEED, verdict.action)
    }

    @Test
    fun largeOldSafeFilesOutrankSmallNewOnes() {
        val bigOld = CleanupValueScore.score(
            sizeBytes = 5L * 1024 * 1024,
            ageHours = 120,
            requiresConfirmation = false,
            categoryAutoDeleteSafe = true,
        )
        val tinyNew = CleanupValueScore.score(
            sizeBytes = 10L * 1024,
            ageHours = 0,
            requiresConfirmation = false,
            categoryAutoDeleteSafe = true,
        )
        assertTrue(bigOld > tinyNew)
        assertEquals(53, bigOld)
        assertEquals(25, tinyNew)
    }

    @Test
    fun confirmationItemsArePenalisedAndScoresStayInRange() {
        val safe = CleanupValueScore.score(5L * 1024 * 1024, 120, requiresConfirmation = false, categoryAutoDeleteSafe = true)
        val needsConfirm = CleanupValueScore.score(5L * 1024 * 1024, 120, requiresConfirmation = true, categoryAutoDeleteSafe = false)
        assertTrue(needsConfirm < safe)
        assertTrue(needsConfirm >= 0)

        val extreme = CleanupValueScore.score(Long.MAX_VALUE / 2, Long.MAX_VALUE / 2, false, true)
        assertTrue(extreme <= CleanupValueScore.MAX_SCORE)
        assertTrue(CleanupValueScore.reason(80, false).contains("safe to remove"))
    }

    @Test
    fun memoryAdviceGradesUsage() {
        val healthy = RamPressureAdvice.assess(availableBytes = 6L * gb, totalBytes = 8L * gb, isLowMemory = false)
        assertEquals(RamPressureAdvice.Level.HEALTHY, healthy.level)
        assertTrue(healthy.headline.contains("healthy"))

        val tight = RamPressureAdvice.assess(availableBytes = 1500L * 1024 * 1024, totalBytes = 8L * gb, false)
        assertEquals(RamPressureAdvice.Level.TIGHT, tight.level)
        assertTrue(tight.suggestions.isNotEmpty())

        val critical = RamPressureAdvice.assess(availableBytes = 500L * 1024 * 1024, totalBytes = 8L * gb, false)
        assertEquals(RamPressureAdvice.Level.CRITICAL, critical.level)
        assertTrue(critical.suggestions.any { it.contains("will not kill other apps") })

        val lowMemory = RamPressureAdvice.assess(availableBytes = 7L * gb, totalBytes = 8L * gb, isLowMemory = true)
        assertEquals(RamPressureAdvice.Level.CRITICAL, lowMemory.level)
    }

    @Test
    fun cleanHistoryDigestSummarises() {
        val day = 24L * 60 * 60 * 1000
        val digest = CleanHistoryDigest.of(
            listOf(
                CleanHistoryDigest.Entry(timestampEpochMs = 10 * day, bytesRecovered = 5L * 1024 * 1024, filesDeleted = 12),
                CleanHistoryDigest.Entry(timestampEpochMs = 10 * day + 3_600_000, bytesRecovered = 2L * 1024 * 1024, filesDeleted = 4),
                CleanHistoryDigest.Entry(timestampEpochMs = 12 * day, bytesRecovered = 1L * 1024 * 1024, filesDeleted = 2),
            )
        )
        assertEquals(3, digest.runs)
        assertEquals(8L * 1024 * 1024, digest.totalBytes)
        assertEquals(18, digest.totalFiles)
        assertEquals(2, digest.activeDays)
        assertEquals(5L * 1024 * 1024, digest.bestRunBytes)
        assertTrue(CleanHistoryDigest.lines(digest).first().contains("18 file"))
    }

    @Test
    fun emptyHistoryIsStatedOnce() {
        val digest = CleanHistoryDigest.of(emptyList())
        assertTrue(digest.isEmpty)
        assertEquals(listOf("No clean-ups recorded yet."), CleanHistoryDigest.lines(digest))
    }

    @Test
    fun scanBudgetStopsWalking() {
        val budget = ScanBudget(maxFiles = 3, maxDirectories = 10)
        assertTrue(budget.visitFile())
        assertTrue(budget.visitFile())
        assertTrue(budget.visitFile())
        assertFalse(budget.visitFile())
        assertTrue(budget.exhausted)
        assertTrue(budget.summary().contains("stopped after 3 files"))

        val roomy = ScanBudget(maxFiles = 10, maxDirectories = 10)
        roomy.visitFile()
        assertFalse(roomy.exhausted)
        assertTrue(roomy.summary().contains("Scanned 1 files"))
    }
}
