package com.adshield.pro.core

import com.adshield.pro.core.service.RestoreDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R03-F36. The rule under test is a privacy rule in both directions: never
 * start a tunnel the user turned off, and never silently leave protection off when the user left it
 * on.
 */
class RestoreDecisionTest {

    private val modes = setOf("STANDARD", "STRICT", "PRIVACY", "CUSTOM")

    private fun snapshot(
        version: Int = RestoreDecision.SUPPORTED_VERSION,
        enabled: Boolean? = true,
        stoppedByUser: Boolean = false,
        mode: String? = "STRICT",
        known: Set<String> = modes
    ) = RestoreDecision.Snapshot(version, enabled, stoppedByUser, mode, known)

    private fun skip(outcome: RestoreDecision.Outcome): RestoreDecision.Outcome.Skip {
        assertTrue("expected Skip, got $outcome", outcome is RestoreDecision.Outcome.Skip)
        return outcome as RestoreDecision.Outcome.Skip
    }

    @Test
    fun anEnabledProtectionIsRestoredInTheRecordedMode() {
        val outcome = RestoreDecision.decide(snapshot(mode = "PRIVACY"))
        assertTrue("expected Restore, got $outcome", outcome is RestoreDecision.Outcome.Restore)
        assertTrue((outcome as RestoreDecision.Outcome.Restore).reason.contains("PRIVACY"))
    }

    @Test
    fun protectionTurnedOffByTheUserIsNotRestartedAndDoesNotNag() {
        val result = skip(RestoreDecision.decide(snapshot(enabled = false)))
        assertEquals("protection was off before shutdown; not starting it", result.reason)
        assertFalse("a deliberate choice needs no notification", result.notifyUser)
    }

    @Test
    fun anExplicitUserStopWinsEvenIfTheSnapshotSaysEnabled() {
        val result = skip(RestoreDecision.decide(snapshot(enabled = true, stoppedByUser = true)))
        assertTrue(result.reason.contains("stopped by the user"))
        assertFalse(result.notifyUser)
    }

    @Test
    fun anUnknownProtectionStateIsNeverTreatedAsOn() {
        val result = skip(RestoreDecision.decide(snapshot(enabled = null)))
        assertTrue("unknown must not become on: ${result.reason}", result.reason.contains("unknown"))
        assertTrue("but the user must be told why protection is off", result.notifyUser)
    }

    @Test
    fun aMissingSnapshotLeavesProtectionOffAndTellsTheUser() {
        val result = skip(RestoreDecision.decide(null))
        assertTrue(result.reason.contains("no restore snapshot"))
        assertTrue(result.notifyUser)
    }

    @Test
    fun aNewerSnapshotVersionIsRefusedRatherThanGuessed() {
        val result = skip(RestoreDecision.decide(snapshot(version = RestoreDecision.SUPPORTED_VERSION + 1)))
        assertTrue(result.reason.contains("newer than this build supports"))
        assertTrue(result.notifyUser)
    }

    @Test
    fun anInvalidSnapshotVersionIsRefused() {
        val result = skip(RestoreDecision.decide(snapshot(version = 0)))
        assertTrue(result.reason.contains("invalid"))
        assertTrue(result.notifyUser)
    }

    @Test
    fun anUnknownProtectionModeIsNotReplacedByADifferentMode() {
        val result = skip(RestoreDecision.decide(snapshot(mode = "STANDARD_V2")))
        assertTrue(
            "falling back to another mode would silently change what is blocked: ${result.reason}",
            result.reason.contains("not recognised")
        )
        assertTrue(result.notifyUser)
    }

    @Test
    fun aMissingModeIsRefused() {
        assertTrue(skip(RestoreDecision.decide(snapshot(mode = null))).reason.contains("not recognised"))
        assertTrue(skip(RestoreDecision.decide(snapshot(mode = "   "))).reason.contains("not recognised"))
    }

    @Test
    fun aModeKnownOnlyToAnOlderBuildIsStillCheckedAgainstThisBuild() {
        // The snapshot may name a mode this build removed; it must not be restored.
        val result = skip(RestoreDecision.decide(snapshot(mode = "LEGACY_AGGRESSIVE", known = modes)))
        assertTrue(result.reason.contains("LEGACY_AGGRESSIVE"))
    }

    @Test
    fun everySkipCarriesAReasonThatCanBeShown() {
        val cases = listOf(
            null,
            snapshot(version = 99),
            snapshot(version = 0),
            snapshot(enabled = null),
            snapshot(enabled = false),
            snapshot(mode = "NOPE")
        )
        for (case in cases) {
            val outcome = RestoreDecision.decide(case)
            assertTrue(outcome is RestoreDecision.Outcome.Skip)
            val skipOutcome = outcome as RestoreDecision.Outcome.Skip
            assertTrue("reason must be non-empty for $case", skipOutcome.reason.isNotBlank())
        }
    }
}
