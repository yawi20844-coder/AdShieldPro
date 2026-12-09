package com.adshield.pro.core.browser

import java.util.Locale

/**
 * Sorts downloads into harmless, risky and never (R6-04, Round 6).
 *
 * A private browser that saves an `.apk` because a page asked it to is a malware delivery path.
 * Nothing here claims to scan files; it refuses the categories that only exist to install software
 * and flags the compressed ones, which is a decision a user can understand.
 */
object DownloadGuard {

    enum class Action { ALLOW, WARN, BLOCK }

    data class Decision(val action: Action, val reason: String) {
        val allowed: Boolean get() = action != Action.BLOCK
    }

    private val BLOCKED_EXTENSIONS = setOf("apk", "apks", "xapk", "exe", "msi", "bat", "cmd", "scr", "jar", "dmg", "pkg", "deb", "sh")
    private val WARN_EXTENSIONS = setOf("zip", "rar", "7z", "tar", "gz", "iso", "docm", "xlsm", "js", "vbs", "hta")

    private val BLOCKED_MIME = setOf(
        "application/vnd.android.package-archive",
        "application/x-msdownload",
        "application/x-msdos-program",
        "application/x-msdownload.exe",
        "application/x-apple-diskimage",
    )
    private val WARN_MIME = setOf(
        "application/zip", "application/x-rar-compressed", "application/x-7z-compressed",
        "application/x-iso9660-image", "application/x-sh",
    )

    fun decide(fileName: String, mimeType: String, url: String = ""): Decision {
        val mime = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
        val extension = extensionOf(fileName.ifBlank { url.substringAfterLast('/') })

        if (mime in BLOCKED_MIME || extension in BLOCKED_EXTENSIONS) {
            return Decision(
                Action.BLOCK,
                "Downloads that install software (${extension.ifEmpty { mime }}) are blocked in the private browser.",
            )
        }
        if (mime in WARN_MIME || extension in WARN_EXTENSIONS) {
            return Decision(
                Action.WARN,
                "This is an archive (${extension.ifEmpty { mime }}); check what is inside before opening it.",
            )
        }
        return Decision(Action.ALLOW, "")
    }

    fun extensionOf(name: String): String {
        val clean = name.substringBefore('?').substringBefore('#').trim().lowercase(Locale.ROOT)
        val base = clean.substringAfterLast('/')
        if (!base.contains('.')) return ""
        val ext = base.substringAfterLast('.')
        return if (ext.length in 1..8 && ext.all { it.isLetterOrDigit() }) ext else ""
    }
}
