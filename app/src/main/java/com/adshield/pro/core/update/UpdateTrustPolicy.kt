package com.adshield.pro.core.update

import com.adshield.pro.update.UpdateSecurity

/**
 * Decides whether an update may be offered at all (R18-F01).
 *
 * The updater verifies a SHA-256 digest, and that digest comes from the same release metadata that
 * named the download. It is a real check and it is the only one: nothing looks at the package name,
 * the signer, whether the release is an upgrade, how large it is, or whether updates have been
 * failing for an hour. `GitHubUpdate` refuses a non-positive version code and throws on a bad digest;
 * everything else is assumption.
 *
 * This gate makes the decision explicit and auditable. Every check runs in a fixed order and records
 * its outcome, so a refusal names exactly one reason and a support report can show all of them:
 *
 *  - **The signer is never taken from metadata.** A signer field in the release JSON would be exactly
 *    as trustworthy as the JSON, which is the thing in question. It comes from the APK or it is
 *    unknown — and unknown is a warning, never a pass.
 *  - **Version direction is strict.** Equal and older builds are refused with distinct reasons; a
 *    downgrade requires an explicit policy flag and says so.
 *  - **A broken update stops.** Digest failures and repeated failures feed a cooldown instead of a
 *    retry loop on the user's data.
 *
 * Pure and deterministic; no I/O, no clock beyond the timestamps supplied.
 */
object UpdateTrustPolicy {

    enum class Check { PACKAGE, DIGEST, SIGNER, VERSION, FLOOR, SIZE, COOLDOWN }

    enum class Result { PASS, FAIL, SKIPPED }

    data class CheckResult(val check: Check, val result: Result, val explanation: String)

    /** What the release metadata claims. It carries no signer by construction. */
    data class Release(
        val packageName: String,
        val versionCode: Int,
        val sha256: String?,
        val sizeBytes: Long,
        val prerelease: Boolean = false
    )

    /** What the installed app and the local update state know. */
    data class Installed(
        val packageName: String,
        val versionCode: Int,
        val signerSha256: String? = null,
        val consecutiveFailures: Int = 0,
        val lastFailureAtMs: Long? = null,
        val declinedVersionCode: Int? = null
    )

    /** What the APK itself says; only available after something inspected it. */
    data class ApkFacts(
        val packageName: String? = null,
        val versionCode: Int? = null,
        val signerSha256: String? = null
    )

    data class Policy(
        val minimumVersionCode: Int = 1,
        val minimumSizeBytes: Long = 64 * 1024L,
        val maximumSizeBytes: Long = 200L * 1024 * 1024,
        val allowDowngrade: Boolean = false,
        val allowPrerelease: Boolean = false,
        val failureThreshold: Int = 3,
        val cooldownMs: Long = 6 * 60 * 60_000L
    ) {
        init {
            require(minimumVersionCode >= 0) { "minimumVersionCode must not be negative" }
            require(minimumSizeBytes >= 0L) { "minimumSizeBytes must not be negative" }
            require(maximumSizeBytes > minimumSizeBytes) { "maximumSizeBytes must exceed the minimum" }
            require(failureThreshold >= 1) { "failureThreshold must be at least 1" }
            require(cooldownMs >= 0L) { "cooldownMs must not be negative" }
        }
    }

    data class Decision(
        val allowed: Boolean,
        val checks: List<CheckResult>,
        /** True when an unknown signer means a check was skipped rather than passed. */
        val hasSkippedCheck: Boolean,
        /** Non-empty when the offer must not be made. */
        val summary: String
    ) {
        fun failedCheck(): Check? = checks.firstOrNull { it.result == Result.FAIL }?.check
    }

    fun evaluate(
        release: Release,
        installed: Installed,
        apk: ApkFacts = ApkFacts(),
        policy: Policy = Policy(),
        nowMs: Long = 0L
    ): Decision {
        val checks = ArrayList<CheckResult>()

        // 1. Package identity.
        val packageOk = release.packageName == installed.packageName &&
            (apk.packageName == null || apk.packageName == installed.packageName)
        checks.add(
            CheckResult(
                Check.PACKAGE,
                if (packageOk) Result.PASS else Result.FAIL,
                if (packageOk) {
                    "the release names ${installed.packageName}"
                } else {
                    "the release names ${release.packageName}, not ${installed.packageName}"
                }
            )
        )

        // 2. Digest shape, before anyone spends bandwidth.
        val digest = UpdateSecurity.normalizeSha256(release.sha256)
        checks.add(
            CheckResult(
                Check.DIGEST,
                if (digest != null) Result.PASS else Result.FAIL,
                if (digest != null) "a 64-character SHA-256 digest is present" else "the release carries no usable SHA-256 digest"
            )
        )

        // 3. Signer continuity — from the APK, never from metadata.
        val knownSigner = apk.signerSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val installedSigner = installed.signerSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        checks.add(
            when {
                knownSigner == null -> CheckResult(
                    Check.SIGNER,
                    Result.SKIPPED,
                    "the APK has not been inspected yet, so its signer is unknown; the platform will enforce this at install"
                )
                installedSigner == null -> CheckResult(
                    Check.SIGNER,
                    Result.SKIPPED,
                    "the installed app's signer could not be read, so continuity cannot be confirmed here"
                )
                knownSigner == installedSigner -> CheckResult(Check.SIGNER, Result.PASS, "the APK is signed by the installed app's key")
                else -> CheckResult(Check.SIGNER, Result.FAIL, "the APK is signed by a different key than the installed app")
            }
        )

        // 4. Size, before a request is made.
        val sizeOk = release.sizeBytes in policy.minimumSizeBytes..policy.maximumSizeBytes
        checks.add(
            CheckResult(
                Check.SIZE,
                if (sizeOk) Result.PASS else Result.FAIL,
                if (sizeOk) {
                    "${release.sizeBytes} bytes is within the accepted range"
                } else {
                    "${release.sizeBytes} bytes is outside ${policy.minimumSizeBytes}..${policy.maximumSizeBytes}"
                }
            )
        )

        // 5. Version direction.
        val versionCheck = when {
            release.versionCode < policy.minimumVersionCode -> CheckResult(
                Check.VERSION,
                Result.FAIL,
                "version ${release.versionCode} is below the minimum installable version ${policy.minimumVersionCode}"
            )
            release.versionCode == installed.versionCode -> CheckResult(
                Check.VERSION,
                Result.FAIL,
                "version ${release.versionCode} is already installed"
            )
            release.versionCode < installed.versionCode -> CheckResult(
                Check.VERSION,
                if (policy.allowDowngrade) Result.PASS else Result.FAIL,
                if (policy.allowDowngrade) {
                    "version ${release.versionCode} is older than ${installed.versionCode}; allowed only because the downgrade policy is on"
                } else {
                    "version ${release.versionCode} is older than the installed ${installed.versionCode}"
                }
            )
            release.versionCode == installed.declinedVersionCode -> CheckResult(
                Check.VERSION,
                Result.FAIL,
                "this version was declined earlier and no newer one is available"
            )
            release.prerelease && !policy.allowPrerelease -> CheckResult(
                Check.VERSION,
                Result.FAIL,
                "this is a pre-release and pre-releases are not accepted"
            )
            else -> CheckResult(Check.VERSION, Result.PASS, "version ${release.versionCode} is an upgrade over ${installed.versionCode}")
        }
        checks.add(versionCheck)

        // 6. Floor: the pre-release / decline rules are folded into VERSION above; the floor is here so
        //    a mis-ordered descriptor cannot pass by accident.
        checks.add(
            CheckResult(
                Check.FLOOR,
                if (release.versionCode >= policy.minimumVersionCode) Result.PASS else Result.FAIL,
                "the minimum installable version is ${policy.minimumVersionCode}"
            )
        )

        // 7. Cooldown.
        val inCooldown = installed.consecutiveFailures >= policy.failureThreshold &&
            installed.lastFailureAtMs != null &&
            nowMs - installed.lastFailureAtMs < policy.cooldownMs
        checks.add(
            CheckResult(
                Check.COOLDOWN,
                if (inCooldown) Result.FAIL else Result.PASS,
                if (inCooldown) {
                    "updates failed ${installed.consecutiveFailures} time(s); offers are paused for ${policy.cooldownMs}ms"
                } else {
                    "no update failure is currently holding offers back"
                }
            )
        )

        val ordered = checks.sortedBy { it.check.ordinal }
        val failure = ordered.firstOrNull { it.result == Result.FAIL }
        return Decision(
            allowed = failure == null,
            checks = ordered,
            hasSkippedCheck = ordered.any { it.result == Result.SKIPPED },
            summary = failure?.explanation ?: "every check passed"
        )
    }
}
