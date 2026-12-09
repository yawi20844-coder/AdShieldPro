package com.adshield.pro.core.browser

import java.util.Locale

/**
 * Decides what a tapped or typed address may do before WebView sees it (R6-02, Round 6).
 *
 * Two real problems: a plain `http://` page silently downgrades an otherwise private session, and
 * `javascript:`, `data:` and `intent:` addresses can execute in the page's origin or hand the link
 * to another app. The rule is simple and stated to the user rather than applied silently.
 */
object UrlSchemePolicy {

    enum class Action { NAVIGATE, UPGRADE_TO_HTTPS, BLOCK }

    data class Decision(
        val action: Action,
        val url: String,
        val reason: String,
    ) {
        val allowed: Boolean get() = action != Action.BLOCK
        val upgraded: Boolean get() = action == Action.UPGRADE_TO_HTTPS
    }

    private val BLOCKED_SCHEMES = setOf(
        "javascript", "data", "file", "content", "blob", "intent", "about", "chrome",
    )

    /** Schemes this app hands to Android when the user taps a link. */
    private val EXTERNAL_SCHEMES = setOf("mailto", "tel", "sms", "market")

    fun decide(rawUrl: String): Decision {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return Decision(Action.BLOCK, "", "Empty address.")

        val schemeEnd = trimmed.indexOf("://").takeIf { it > 0 } ?: trimmed.indexOf(':').takeIf { it > 0 }
        val scheme = schemeEnd?.let { trimmed.substring(0, it).lowercase(Locale.ROOT) }

        if (scheme == null) {
            // No scheme: treat as a host and require TLS.
            return Decision(Action.UPGRADE_TO_HTTPS, "https://$trimmed", "Address upgraded to HTTPS.")
        }
        if (scheme in BLOCKED_SCHEMES) {
            return Decision(Action.BLOCK, trimmed, "$scheme: links are blocked in the private browser.")
        }
        if (scheme in EXTERNAL_SCHEMES) {
            return Decision(Action.BLOCK, trimmed, "$scheme: links open in another app, so they are not loaded here.")
        }
        if (scheme == "https") {
            return Decision(Action.NAVIGATE, trimmed, "")
        }
        if (scheme == "http") {
            return Decision(
                Action.UPGRADE_TO_HTTPS,
                "https://" + trimmed.substringAfter("://"),
                "Upgraded to HTTPS before loading.",
            )
        }
        return Decision(Action.BLOCK, trimmed, "Unsupported scheme: $scheme.")
    }

    /** Host of an already-accepted URL, for the homograph check. */
    fun hostOf(url: String): String {
        val afterScheme = url.substringAfter("://", url)
        val hostPort = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        return hostPort.substringBefore(':').lowercase(Locale.ROOT)
    }
}
