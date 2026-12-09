package com.adshield.pro.core

import com.adshield.pro.core.update.UpdateTrustPolicy
import com.adshield.pro.core.update.UpdateTrustPolicy.ApkFacts
import com.adshield.pro.core.update.UpdateTrustPolicy.Check
import com.adshield.pro.core.update.UpdateTrustPolicy.Installed
import com.adshield.pro.core.update.UpdateTrustPolicy.Policy
import com.adshield.pro.core.update.UpdateTrustPolicy.Release
import com.adshield.pro.core.update.UpdateTrustPolicy.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R18-F01. The defect being prevented: an install prompt driven by a digest that
 * came from the same metadata naming the file, with no signer, version-direction, size or cooldown
 * check anywhere.
 */
class UpdateTrustPolicyTest {

    private val digest = "a".repeat(64)
    private val signer = "b".repeat(64)

    private fun release(
        versionCode: Int = 30201,
        packageName: String = "com.adshield.pro",
        sha: String? = digest,
        size: Long = 5_000_000L,
        prerelease: Boolean = false
    ) = Release(packageName, versionCode, sha, size, prerelease)

    private fun installed(
        versionCode: Int = 30200,
        signerSha: String? = null,
        failures: Int = 0,
        lastFailure: Long? = null,
        declined: Int? = null
    ) = Installed("com.adshield.pro", versionCode, signerSha, failures, lastFailure, declined)

    private fun evaluate(
        release: Release = release(),
        installed: Installed = installed(),
        apk: ApkFacts = ApkFacts(),
        policy: Policy = Policy(),
        nowMs: Long = 0L
    ) = UpdateTrustPolicy.evaluate(release, installed, apk, policy, nowMs)

    @Test
    fun aCleanUpgradeIsAllowedWhenTheSignerIsNotYetKnown() {
        val decision = evaluate()
        assertTrue(decision.allowed)
        assertEquals("every check passed", decision.summary)
        assertTrue("an uninspected APK is a warning, not a pass", decision.hasSkippedCheck)
        assertEquals(Result.SKIPPED, decision.checks.first { it.check == Check.SIGNER }.result)
    }

    @Test
    fun aDifferentPackageIsRefused() {
        val decision = evaluate(release = release(packageName = "com.example.evil"))
        assertFalse(decision.allowed)
        assertEquals(Check.PACKAGE, decision.failedCheck())
        assertTrue(decision.summary.contains("not com.adshield.pro"))
    }

    @Test
    fun aMissingDigestIsRefusedBeforeAnyDownload() {
        val decision = evaluate(release = release(sha = null))
        assertFalse(decision.allowed)
        assertEquals(Check.DIGEST, decision.failedCheck())
    }

    @Test
    fun aMalformedDigestIsRefused() {
        assertFalse(evaluate(release = release(sha = "abc123")).allowed)
    }

    @Test
    fun anUpperCaseDigestIsAccepted() {
        val decision = evaluate(release = release(sha = "A".repeat(64)))
        assertTrue(decision.allowed)
    }

    @Test
    fun aMatchingSignerPassesWithoutAWarning() {
        val decision = evaluate(
            installed = installed(signerSha = signer),
            apk = ApkFacts(signerSha256 = signer.uppercase())
        )
        assertTrue(decision.allowed)
        assertFalse(decision.hasSkippedCheck)
        assertEquals(Result.PASS, decision.checks.first { it.check == Check.SIGNER }.result)
    }

    @Test
    fun aDifferentSignerIsRefused() {
        val decision = evaluate(
            installed = installed(signerSha = signer),
            apk = ApkFacts(signerSha256 = "c".repeat(64))
        )
        assertFalse(decision.allowed)
        assertEquals(Check.SIGNER, decision.failedCheck())
        assertTrue(decision.summary.contains("different key"))
    }

    @Test
    fun anUnknownInstalledSignerIsAlsoASkipRatherThanAPass() {
        val decision = evaluate(apk = ApkFacts(signerSha256 = signer))
        assertTrue(decision.allowed)
        assertEquals(Result.SKIPPED, decision.checks.first { it.check == Check.SIGNER }.result)
    }

    @Test
    fun theSameVersionIsNotAnUpdate() {
        val decision = evaluate(release = release(versionCode = 30200))
        assertFalse(decision.allowed)
        assertEquals(Check.VERSION, decision.failedCheck())
        assertTrue(decision.summary.contains("already installed"))
    }

    @Test
    fun anOlderVersionIsRefusedByDefault() {
        val decision = evaluate(release = release(versionCode = 30199))
        assertFalse(decision.allowed)
        assertTrue(decision.summary.contains("older than"))
    }

    @Test
    fun aDowngradeCanBeExplicitlyAllowed() {
        val decision = evaluate(
            release = release(versionCode = 30199),
            policy = Policy(allowDowngrade = true)
        )
        assertTrue(decision.allowed)
        assertTrue(decision.checks.first { it.check == Check.VERSION }.explanation.contains("policy is on"))
    }

    @Test
    fun aReleaseBelowTheFloorIsRefused() {
        val decision = evaluate(
            release = release(versionCode = 5),
            policy = Policy(minimumVersionCode = 30_000)
        )
        assertFalse(decision.allowed)
        assertEquals(Check.VERSION, decision.failedCheck())
    }

    @Test
    fun aPrereleaseIsRefusedUnlessOptedIn() {
        assertFalse(evaluate(release = release(prerelease = true)).allowed)
        assertTrue(
            evaluate(release = release(prerelease = true), policy = Policy(allowPrerelease = true)).allowed
        )
    }

    @Test
    fun aDeclinedVersionStaysDeclined() {
        val decision = evaluate(installed = installed(declined = 30201))
        assertFalse(decision.allowed)
        assertTrue(decision.summary.contains("declined"))
    }

    @Test
    fun aNewerVersionAfterADeclineIsOfferedAgain() {
        val decision = evaluate(
            release = release(versionCode = 30202),
            installed = installed(declined = 30201)
        )
        assertTrue(decision.allowed)
    }

    @Test
    fun sizeBoundsAreEnforced() {
        assertFalse(evaluate(release = release(size = 0L)).allowed)
        assertFalse(evaluate(release = release(size = 500L * 1024 * 1024)).allowed)
        assertTrue(evaluate(release = release(size = 6_000_000L)).allowed)
    }

    @Test
    fun aFailingUpdateEntersCooldownAndLeavesItWhenTheWindowExpires() {
        val policy = Policy(failureThreshold = 3, cooldownMs = 60_000L)
        val failing = installed(failures = 3, lastFailure = 10_000L)

        val during = evaluate(installed = failing, policy = policy, nowMs = 30_000L)
        assertFalse(during.allowed)
        assertEquals(Check.COOLDOWN, during.failedCheck())

        val after = evaluate(installed = failing, policy = policy, nowMs = 10_000L + 60_000L)
        assertTrue(after.allowed)
    }

    @Test
    fun failuresBelowTheThresholdDoNotTriggerCooldown() {
        val decision = evaluate(
            installed = installed(failures = 2, lastFailure = 10_000L),
            policy = Policy(failureThreshold = 3, cooldownMs = 60_000L),
            nowMs = 20_000L
        )
        assertTrue(decision.allowed)
    }

    @Test
    fun everyCheckIsReportedInAFixedOrder() {
        val decision = evaluate()
        assertEquals(Check.entries, decision.checks.map { it.check })
        assertTrue(decision.checks.all { it.explanation.isNotBlank() })
    }

    @Test
    fun theFirstFailingCheckInOrderIsTheOneReported() {
        val decision = evaluate(
            release = release(packageName = "com.example.other", sha = null, size = 0L, versionCode = 1),
            installed = installed(failures = 9, lastFailure = 0L),
            nowMs = 1L
        )
        assertEquals(Check.PACKAGE, decision.failedCheck())
    }

    @Test
    fun evaluationIsRepeatableAndNeverThrowsOnJunk() {
        val first = evaluate()
        assertEquals(first, evaluate())
        val junk = listOf("", " ", "zz", "sha256:", "sha256:" + "F".repeat(64))
        junk.forEach { value ->
            assertTrue(evaluate(release = release(sha = value)).checks.isNotEmpty())
        }
    }

    @Test
    fun invalidPoliciesAreRejected() {
        var threw = false
        try {
            Policy(minimumSizeBytes = 100L, maximumSizeBytes = 50L)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
