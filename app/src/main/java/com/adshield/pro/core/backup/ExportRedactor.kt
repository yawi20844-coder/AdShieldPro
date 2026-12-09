package com.adshield.pro.core.backup

import java.util.Locale

/**
 * Strips personal data out of a settings export before the user shares it (R20-13, EV-026).
 *
 * The JSON export is the support workflow: "send me your settings". That file must not contain
 * browsing history, per-app usage, or a resolver URL carrying an access token. The redactor walks
 * the parsed structure, drops sensitive keys entirely, removes query strings and user-info from
 * URLs, and reports exactly what it took out so the UI can show a preview before sharing.
 *
 * Only the parsed structure is touched - the original file is never rewritten in place.
 */
object ExportRedactor {

    data class Result(
        val data: Map<String, Any?>,
        val removedKeys: List<String>,
        val scrubbedValues: Int,
        val changed: Boolean,
    ) {
        val summary: String
            get() = when {
                !changed -> "Nothing sensitive was found in this export."
                removedKeys.isEmpty() -> "$scrubbedValues value(s) had personal details removed."
                else -> "${removedKeys.size} section(s) removed and $scrubbedValues value(s) scrubbed."
            }
    }

    /** Keys that never leave the device, matched case-insensitively at any depth. */
    private val SENSITIVE_KEYS = setOf(
        "history", "dnshistory", "queryhistory", "perapphistory", "perappstats", "appusage",
        "deviceid", "androidid", "advertisingid", "installid", "ip", "ipaddress", "macaddress",
        "ssid", "bssid", "latitude", "longitude", "location", "email", "accountname",
        "doh_token", "dohtoken", "api_token", "apitoken", "access_token", "accesstoken",
        "refresh_token", "refreshtoken", "password", "secret", "private_key", "privatekey",
        "sessionid", "session_id", "cookie", "cookies", "authorization",
    )

    private val URL_QUERY = Regex("(https?://[^\\s\"?]+)\\?[^\\s\"]*")
    private val URL_USERINFO = Regex("(https?://)[^/@\\s]+@")

    fun redact(export: Map<String, Any?>): Result {
        val removed = LinkedHashSet<String>()
        var scrubbed = 0

        fun walk(value: Any?, path: String): Any? = when (value) {
            is Map<*, *> -> {
                val copy = LinkedHashMap<String, Any?>()
                for ((rawKey, rawValue) in value) {
                    val key = rawKey?.toString() ?: continue
                    val childPath = if (path.isEmpty()) key else "$path.$key"
                    if (isSensitive(key)) {
                        removed += childPath
                        continue
                    }
                    copy[key] = walk(rawValue, childPath)
                }
                copy
            }
            is List<*> -> value.map { walk(it, "$path[]") }
            is String -> {
                val cleaned = cleanString(value)
                if (cleaned != value) scrubbed += 1
                cleaned
            }
            else -> value
        }

        val redacted = LinkedHashMap<String, Any?>()
        for ((key, value) in export) {
            val childPath = key
            if (isSensitive(key)) {
                removed += childPath
                continue
            }
            redacted[key] = walk(value, childPath)
        }

        val removedSorted = removed.sorted()
        return Result(
            data = redacted,
            removedKeys = removedSorted,
            scrubbedValues = scrubbed,
            changed = removedSorted.isNotEmpty() || scrubbed > 0,
        )
    }

    private fun isSensitive(key: String): Boolean {
        val normalised = key.lowercase(Locale.ROOT).replace("-", "_")
        return normalised in SENSITIVE_KEYS
    }

    private fun cleanString(value: String): String {
        var out = URL_USERINFO.replace(value) { match -> match.groupValues[1] }
        out = URL_QUERY.replace(out) { match -> match.groupValues[1] }
        return out
    }
}
