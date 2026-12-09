package com.adshield.pro.core

import com.adshield.pro.core.storage.RetentionPlanner
import com.adshield.pro.core.storage.RetentionPlanner.Deletion
import com.adshield.pro.core.storage.RetentionPlanner.Policy
import com.adshield.pro.core.storage.RetentionPlanner.StoreClass
import com.adshield.pro.core.storage.RetentionPlanner.Usage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R09-F02. The defect being prevented: retention by age alone, which cannot
 * bound storage and which deletes the security-relevant history as fast as the routine history.
 */
class RetentionPlannerTest {

    private fun policy(
        cap: Long = 1_000_000L,
        reserve: Long = 0L,
        cutoff: Long = 604_800_000L,
        perClass: Map<StoreClass, Long> = emptyMap(),
        floors: Map<StoreClass, Long> = emptyMap()
    ) = Policy(cap, reserve, cutoff, perClass, floors)

    private fun usage(
        allowedRows: Long = 10_000,
        allowedBytes: Long = 400_000,
        blockedRows: Long = 2_000,
        blockedBytes: Long = 200_000,
        artifactsBytes: Long = 100_000,
        tempBytes: Long = 50_000
    ) = listOf(
        Usage(StoreClass.ALLOWED_LOG, allowedRows, allowedBytes),
        Usage(StoreClass.BLOCKED_LOG, blockedRows, blockedBytes),
        Usage(StoreClass.UPDATE_ARTIFACT, 4, artifactsBytes),
        Usage(StoreClass.TEMP, 3, tempBytes)
    )

    @Test
    fun nothingIsDeletedWhenEverythingIsInsideItsLimit() {
        val plan = RetentionPlanner.plan(usage(), policy())
        assertTrue(plan.isEmpty)
        assertTrue(plan.capSatisfied)
        assertEquals(0L, plan.rowsDeleted())
        assertTrue(plan.notes.any { it.contains("nothing to delete") })
    }

    @Test
    fun theAgePassDeletesOnlyWhatTheUserAskedFor() {
        val plan = RetentionPlanner.plan(
            usage(),
            policy(),
            ageEligibleRows = mapOf(StoreClass.ALLOWED_LOG to 4_000L)
        )
        assertEquals(1, plan.deletions.size)
        val deletion = plan.deletions.single()
        assertEquals(StoreClass.ALLOWED_LOG, deletion.storeClass)
        assertEquals(Deletion.Reason.AGE, deletion.reason)
        assertEquals(4_000L, deletion.rows)
        assertEquals("bytes shrink proportionally", 160_000L, deletion.bytes)
    }

    @Test
    fun anAgeCountLargerThanTheClassIsClamped() {
        val plan = RetentionPlanner.plan(
            usage(allowedRows = 100, allowedBytes = 4_000),
            policy(),
            ageEligibleRows = mapOf(StoreClass.ALLOWED_LOG to 999_999L)
        )
        assertEquals(100L, plan.deletions.single().rows)
        assertEquals(4_000L, plan.deletions.single().bytes)
    }

    @Test
    fun theTotalCapShrinksNonProtectedClassesInPriorityOrder() {
        // 750,000 bytes of usage against a 300,000 cap: temp and artifacts go before statistics.
        val plan = RetentionPlanner.plan(usage(), policy(cap = 300_000L, floors = emptyMap()))
        val order = plan.deletions.map { it.storeClass }
        assertTrue("artifacts must yield before query history: $order", order.first() == StoreClass.UPDATE_ARTIFACT)
        assertTrue(order.contains(StoreClass.TEMP))
        assertTrue(plan.capSatisfied)
        assertTrue("cap must actually be met: ${plan.bytesAfter}", plan.bytesAfter <= 300_000L)
    }

    @Test
    fun protectedHistoryIsNotDeletedWhileTheCapCanBeMetWithoutIt() {
        // A cap large enough that only artifacts and temp must go.
        val plan = RetentionPlanner.plan(usage(), policy(cap = 700_000L))
        val classes = plan.deletions.map { it.storeClass }.toSet()
        assertFalse("blocked history must survive when there is an alternative", classes.contains(StoreClass.BLOCKED_LOG))
        assertTrue(plan.capSatisfied)
    }

    @Test
    fun theReserveLowersTheEffectiveCap() {
        val plan = RetentionPlanner.plan(usage(), policy(cap = 800_000L, reserve = 200_000L))
        assertTrue("effective cap is 600,000 bytes", plan.bytesAfter <= 600_000L)
        assertEquals(600_000L, Policy(800_000L, 200_000L, 0L).effectiveByteCap)
    }

    @Test
    fun perClassCapsAreAppliedBeforeTheTotalCap() {
        val plan = RetentionPlanner.plan(
            usage(),
            policy(cap = 10_000_000L, perClass = mapOf(StoreClass.UPDATE_ARTIFACT to 20_000L))
        )
        val artifact = plan.deletions.single { it.storeClass == StoreClass.UPDATE_ARTIFACT }
        assertEquals(Deletion.Reason.CLASS_CAP, artifact.reason)
        // The cap is 20,000 bytes but a single artefact row is 25,000 bytes, so reaching the cap
        // means losing the whole class (4 rows, 100,000 bytes). Deleting three rows would leave the
        // class at 25,000 bytes, still over the cap it was told to meet.
        assertEquals(100_000L, artifact.bytes)
        assertEquals(4L, artifact.rows)
        assertTrue(plan.capSatisfied)
    }

    @Test
    fun aProtectedClassAboveItsFloorMayYieldAndSaysSo() {
        val plan = RetentionPlanner.plan(
            usage(),
            // Even after every non-protected class is emptied, 200,000 bytes of blocked history
            // remain against a 150,000-byte cap, so the floor-protected class must yield 50,000.
            policy(cap = 150_000L, floors = mapOf(StoreClass.BLOCKED_LOG to 500L))
        )
        val blocked = plan.deletions.firstOrNull { it.storeClass == StoreClass.BLOCKED_LOG }
        assertTrue("blocked history must yield only above its floor", blocked != null)
        assertEquals(Deletion.Reason.FLOOR_EXCEEDED, blocked!!.reason)
        assertTrue(blocked.explanation.contains("protected floor"))
        assertTrue("the floor must not be crossed", blocked.rows <= 2_000L - 500L)
    }

    @Test
    fun whenFloorsMakeTheCapImpossibleThePlanSaysSoInsteadOfPretending() {
        val plan = RetentionPlanner.plan(
            usage(),
            policy(
                cap = 100_000L,
                floors = mapOf(
                    StoreClass.BLOCKED_LOG to 2_000L,
                    StoreClass.EVIDENCE_OPEN to 0L
                )
            )
        )
        assertFalse("the cap cannot be met while keeping the blocked-history floor", plan.capSatisfied)
        assertTrue(plan.shortfallBytes > 0L)
        assertTrue(plan.notes.any { it.contains("cannot be met") })
    }

    @Test
    fun floorsAreNeverCrossed() {
        val plan = RetentionPlanner.plan(
            usage(blockedRows = 100, blockedBytes = 10_000),
            policy(
                cap = 1L,
                floors = mapOf(StoreClass.BLOCKED_LOG to 100L)
            )
        )
        val blockedDeletions = plan.deletions.filter { it.storeClass == StoreClass.BLOCKED_LOG }
        assertEquals("no blocked row may be deleted while the floor equals the row count", 0, blockedDeletions.size)
        assertTrue(plan.bytesAfter >= 10_000L - 0L)
    }

    @Test
    fun applyingThePlanMakesTheNextPlanEmpty() {
        val initial = usage()
        val first = RetentionPlanner.plan(initial, policy(cap = 400_000L, floors = mapOf(StoreClass.BLOCKED_LOG to 500L)))
        assertFalse(first.isEmpty)
        val deletedByClass = first.deletions.groupBy { it.storeClass }
        val after = initial.map { u ->
            val deleted = deletedByClass[u.storeClass].orEmpty()
            u.copy(
                rows = u.rows - deleted.sumOf { it.rows },
                bytes = u.bytes - deleted.sumOf { it.bytes }
            )
        }
        val second = RetentionPlanner.plan(after, policy(cap = 400_000L, floors = mapOf(StoreClass.BLOCKED_LOG to 500L)))
        assertTrue("re-planning after applying the plan must find nothing to do: ${second.deletions}", second.isEmpty)
    }

    @Test
    fun usageNeverGoesNegativeAndBytesStayConsistent() {
        val plan = RetentionPlanner.plan(usage(), policy(cap = 1L))
        assertTrue(plan.deletions.all { it.rows >= 0L && it.bytes >= 0L })
        assertTrue(plan.bytesAfter >= 0L)
        assertEquals(plan.bytesBefore - plan.bytesReclaimed(), plan.bytesAfter)
    }

    @Test
    fun missingClassesAreTreatedAsEmpty() {
        val plan = RetentionPlanner.plan(
            listOf(Usage(StoreClass.ALLOWED_LOG, 10, 1_000)),
            policy(cap = 5_000L)
        )
        assertTrue(plan.capSatisfied)
        assertTrue(plan.isEmpty)
    }

    @Test
    fun everyDeletionExplainsItself() {
        val plan = RetentionPlanner.plan(
            usage(),
            policy(cap = 200_000L, perClass = mapOf(StoreClass.TEMP to 1_000L), floors = mapOf(StoreClass.BLOCKED_LOG to 0L))
        )
        assertFalse(plan.isEmpty)
        assertTrue(plan.deletions.all { it.explanation.isNotBlank() })
        assertTrue(plan.deletions.any { it.reason == Deletion.Reason.CLASS_CAP })
        assertTrue(plan.deletions.any { it.reason == Deletion.Reason.TOTAL_CAP })
    }

    @Test
    fun invalidPoliciesAreRejected() {
        var threw = false
        try {
            Policy(totalByteCap = 0L, ageCutoffMs = 1L)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
