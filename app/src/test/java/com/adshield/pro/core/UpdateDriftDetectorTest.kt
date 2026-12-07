package com.adshield.pro.core

import com.adshield.pro.core.stats.UpdateDriftDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** EV-009 — drift detection: new endpoints are leads, known-parent churn is not noise. */
class UpdateDriftDetectorTest {

    @Test
    fun brandNewEndpointIsDrift() {
        val r = UpdateDriftDetector.detect(
            baseline = setOf("api.gcash.com", "cdn.gcash.com"),
            observed = setOf("api.gcash.com", "ads.brand-new-tracker.example")
        )
        assertEquals(setOf("ads.brand-new-tracker.example"), r.newDomains)
        assertTrue(r.hasDrift)
    }

    @Test
    fun newSubdomainOfAKnownParentIsChurnNotDrift() {
        val r = UpdateDriftDetector.detect(
            baseline = setOf("a.cdn.example.com"),
            observed = setOf("b.cdn.example.com", "x.unknown-cdn.example")
        )
        assertTrue("same registrable parent is churn", "b.cdn.example.com" in r.suppressedSharedParent)
        assertEquals(setOf("x.unknown-cdn.example"), r.newDomains)
    }

    @Test
    fun emptyBaselineProducesNoLeads() {
        val r = UpdateDriftDetector.detect(baseline = emptySet(), observed = setOf("a.example", "b.example"))
        assertFalse("the first window is not drift", r.hasDrift)
    }

    @Test
    fun describeIsHonest() {
        val empty = UpdateDriftDetector.describe("GCash", UpdateDriftDetector.detect(setOf("a.example"), setOf("a.example")))
        assertTrue(empty.contains("no new endpoints"))
        val drift = UpdateDriftDetector.detect(setOf("a.example"), setOf("a.example", "t.evil.example"))
        assertTrue(UpdateDriftDetector.describe("GCash", drift).contains("t.evil.example"))
    }
}
