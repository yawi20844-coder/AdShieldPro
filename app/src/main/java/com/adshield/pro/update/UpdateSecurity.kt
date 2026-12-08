package com.adshield.pro.update

import java.net.URI
import java.security.MessageDigest

/** Fail-closed integrity and endpoint checks for the in-app APK updater. */
object UpdateSecurity {
    private val SHA256 = Regex("^[0-9a-fA-F]{64}$")
    private val TRUSTED_DOWNLOAD_HOSTS = setOf(
        "github.com",
        "release-assets.githubusercontent.com",
        "objects.githubusercontent.com"
    )

    fun normalizeSha256(raw: String?): String? {
        val value = raw?.trim() ?: return null
        val hex = if (value.startsWith("sha256:", ignoreCase = true)) {
            value.substringAfter(':')
        } else {
            value
        }
        return hex.takeIf { SHA256.matches(it) }?.lowercase()
    }

    fun isTrustedApkUrl(raw: String?): Boolean {
        val uri = parseHttpsUri(raw) ?: return false
        return uri.host.equals("github.com", ignoreCase = true) &&
            uri.rawUserInfo == null &&
            uri.rawFragment == null &&
            uri.path.contains("/releases/download/")
    }

    fun isTrustedDownloadRedirect(raw: String?): Boolean {
        val uri = parseHttpsUri(raw) ?: return false
        return uri.host.lowercase() in TRUSTED_DOWNLOAD_HOSTS && uri.rawUserInfo == null
    }

    fun verifySha256(bytes: ByteArray, expectedRaw: String?): Boolean {
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        return matchesSha256(actual, expectedRaw)
    }

    /** Constant-time comparison for a digest already computed while streaming a download. */
    fun matchesSha256(actualHex: String, expectedRaw: String?): Boolean {
        val expected = normalizeSha256(expectedRaw) ?: return false
        val actual = actualHex.trim().lowercase()
        if (!SHA256.matches(actual)) return false
        return MessageDigest.isEqual(
            actual.toByteArray(Charsets.US_ASCII),
            expected.toByteArray(Charsets.US_ASCII)
        )
    }

    private fun parseHttpsUri(raw: String?): URI? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            URI(raw).takeIf {
                it.scheme.equals("https", ignoreCase = true) && !it.host.isNullOrBlank()
            }
        }.getOrNull()
    }
}
