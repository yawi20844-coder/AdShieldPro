package com.adshield.pro.core.apk

import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource
import com.adshield.pro.core.intel.UrlInspector

/**
 * APK static risk assessment over a parsed manifest (plus optional string-pool domains).
 *
 * This is STATIC analysis only. It reasons about declarations, not behaviour: a manifest
 * can be honest and the code still malicious, or the manifest can look alarming and the app
 * be benign. Every finding therefore carries that limitation explicitly, and the report
 * separates:
 *   - permission risk (dangerous + signature perms, grouped by capability)
 *   - component exposure (exported without permission, deep links)
 *   - transport posture (cleartext allowed, no network security config)
 *   - backup/debug posture
 *   - embedded infrastructure (tracker/ad SDK attribution from domains)
 *
 * Signature verification is intentionally NOT done here: it requires X.509 parsing against
 * the APK signing block, which is implemented on the Android side with
 * PackageManager/Signature APIs and reported separately, so this pure module stays
 * dependency-free and testable.
 */
object ApkRiskAssessor {

    data class PermissionRisk(
        val permission: String,
        val level: Level,
        val capability: String,
        val note: String
    ) {
        enum class Level(val label: String, val weight: Int) {
            NORMAL("Normal", 0),
            DANGEROUS("Dangerous", 3),
            SPECIAL("Special access", 4),
            SIGNATURE("Signature/privileged", 5)
        }
    }

    private val DANGEROUS_PERMISSIONS: Map<String, Pair<String, String>> = mapOf(
        "android.permission.READ_SMS" to ("SMS" to "Can read all SMS messages, including one-time passcodes."),
        "android.permission.RECEIVE_SMS" to ("SMS" to "Can receive SMS, a common OTP-interception vector."),
        "android.permission.SEND_SMS" to ("SMS" to "Can send SMS, enabling premium-rate fraud."),
        "android.permission.READ_CONTACTS" to ("Contacts" to "Can read the full contact list for spam or doxxing."),
        "android.permission.WRITE_CONTACTS" to ("Contacts" to "Can modify contacts."),
        "android.permission.READ_CALL_LOG" to ("Call log" to "Can read call history."),
        "android.permission.CALL_PHONE" to ("Calls" to "Can place calls, including premium numbers."),
        "android.permission.READ_PHONE_STATE" to ("Telephony" to "Exposes device identifiers and call state."),
        "android.permission.ACCESS_FINE_LOCATION" to ("Location" to "Precise location tracking."),
        "android.permission.ACCESS_COARSE_LOCATION" to ("Location" to "Approximate location."),
        "android.permission.ACCESS_BACKGROUND_LOCATION" to ("Location" to "Location tracking while the app is in the background."),
        "android.permission.CAMERA" to ("Camera" to "Can capture photos/video."),
        "android.permission.RECORD_AUDIO" to ("Microphone" to "Can record audio."),
        "android.permission.READ_EXTERNAL_STORAGE" to ("Storage" to "Can read shared storage such as photos and documents."),
        "android.permission.WRITE_EXTERNAL_STORAGE" to ("Storage" to "Can modify shared storage."),
        "android.permission.MANAGE_EXTERNAL_STORAGE" to ("Storage" to "Broad file access; Play policy restricts this heavily."),
        "android.permission.READ_MEDIA_IMAGES" to ("Media" to "Can read all images."),
        "android.permission.READ_MEDIA_VIDEO" to ("Media" to "Can read all videos."),
        "android.permission.READ_MEDIA_AUDIO" to ("Media" to "Can read all audio."),
        "android.permission.BODY_SENSORS" to ("Sensors" to "Can read health sensors such as heart rate."),
        "android.permission.ACTIVITY_RECOGNITION" to ("Activity" to "Can infer physical activity."),
        "android.permission.POST_NOTIFICATIONS" to ("Notifications" to "Can post notifications."),
        "android.permission.SYSTEM_ALERT_WINDOW" to ("Overlay" to "Can draw over other apps — a classic tap-jacking enabler."),
        "android.permission.PACKAGE_USAGE_STATS" to ("Usage access" to "Can enumerate other apps' usage."),
        "android.permission.BIND_ACCESSIBILITY_SERVICE" to ("Accessibility" to "Accessibility services can read screens and perform actions."),
        "android.permission.BIND_DEVICE_ADMIN" to ("Device admin" to "Device administration capability."),
        "android.permission.REQUEST_INSTALL_PACKAGES" to ("Install packages" to "Can prompt installs of other APKs."),
        "android.permission.SCHEDULE_EXACT_ALARM" to ("Alarms" to "Can schedule exact alarms."),
        "android.permission.QUERY_ALL_PACKAGES" to ("Package visibility" to "Can enumerate installed apps; Play policy restricts this.")
    )

    private val SPECIAL_PERMISSIONS = setOf(
        "android.permission.SYSTEM_ALERT_WINDOW",
        "android.permission.PACKAGE_USAGE_STATS",
        "android.permission.BIND_ACCESSIBILITY_SERVICE",
        "android.permission.BIND_DEVICE_ADMIN",
        "android.permission.BIND_VPN_SERVICE",
        "android.permission.MANAGE_EXTERNAL_STORAGE",
        "android.permission.WRITE_SETTINGS",
        "android.permission.WRITE_SECURE_SETTINGS"
    )

    fun permissionRisks(permissions: List<String>): List<PermissionRisk> =
        // De-duplicated before classification. APK manifest merging routinely lists the same
        // permission more than once (a library and the app both declare it), and the old map()
        // emitted one PermissionRisk per occurrence: an app declaring two risky permissions
        // reported three, with the duplicate shown as a separate finding. distinct() is on the
        // normalised name so a case difference cannot smuggle a second entry through.
        permissions.map { it.trim() }.distinctBy { it.lowercase(java.util.Locale.ROOT) }.map { perm ->
            val canonical = if (perm.startsWith("android.permission.", ignoreCase = true)) {
                perm.lowercase(java.util.Locale.ROOT)
            } else perm
            val dangerous = DANGEROUS_PERMISSIONS[canonical]
            when {
                // Android permission names are case-sensitive on the platform, but analysis must
                // not let casing differences hide a dangerous declaration from classification.
                canonical in SPECIAL_PERMISSIONS ->
                    PermissionRisk(
                        perm,
                        PermissionRisk.Level.SPECIAL,
                        dangerous?.first ?: "Special access",
                        dangerous?.second ?: "Requires special user grant or privileged install."
                    )
                dangerous != null -> PermissionRisk(perm, PermissionRisk.Level.DANGEROUS, dangerous.first, dangerous.second)
                canonical.startsWith("android.permission.") -> PermissionRisk(perm, PermissionRisk.Level.NORMAL, "Platform", "Normal platform permission.")
                else -> PermissionRisk(perm, PermissionRisk.Level.SIGNATURE, "Custom", "Custom permission; level depends on declaring app's protectionLevel.")
            }
        }

    data class Report(
        val packageName: String,
        val riskScore: Int,
        val permissionRisks: List<PermissionRisk>,
        val componentFindings: List<String>,
        val postureFindings: List<String>,
        val trackerHits: Map<String, Int>,
        val embeddedDomains: List<String>,
        val evidence: List<EvidenceRecord>,
        val limitations: String
    )

    fun assess(
        manifest: BinaryXmlParser.Manifest,
        embeddedDomains: List<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): Report {
        val evidence = ArrayList<EvidenceRecord>()
        var score = 0.0
        fun add(subject: String, summary: String, detail: String, weight: Double, kind: EvidenceKind = EvidenceKind.OBSERVED) {
            evidence.add(
                EvidenceRecord(
                    kind = kind,
                    source = EvidenceSource.APK_STATIC_ANALYSIS,
                    summary = summary,
                    detail = detail,
                    polarity = EvidencePolarity.SUPPORTS,
                    weight = weight,
                    observedAtMs = nowMs,
                    subject = subject
                )
            )
            score += weight * 20.0
        }

        val permRisks = permissionRisks(manifest.permissions)
        val capabilities = permRisks.filter { it.level != PermissionRisk.Level.NORMAL }
            .groupBy { it.capability }
            .mapValues { entry -> entry.value.map { it.permission } }

        // Dangerous capability combinations: each pair is a known abuse pattern.
        val combos = listOf(
            setOf("SMS", "Location") to "Reads SMS and location: OTP interception + victim tracking pattern.",
            setOf("SMS", "Camera") to "Reads SMS and uses camera: credential-stealing pattern.",
            setOf("Accessibility", "SMS") to "Accessibility + SMS: banking-trojan capability profile.",
            setOf("Overlay", "SMS") to "Overlay + SMS: phishing overlay (tap-jacking) profile.",
            setOf("Overlay", "Accessibility") to "Overlay + Accessibility: remote-control malware profile.",
            setOf("Contacts", "SMS") to "Contacts + SMS: spam worm profile.",
            setOf("Device admin", "Install packages") to "Device admin + install packages: persistent dropper profile."
        )
        for ((combo, note) in combos) {
            if (combo.all { capabilities.containsKey(it) }) {
                add(
                    manifest.packageName,
                    "High-risk permission combination",
                    note + " Capabilities: ${combo.joinToString()}. Presence of permissions is not evidence of misuse; it defines the capability surface.",
                    weight = 0.75,
                    kind = EvidenceKind.DERIVED
                )
            }
        }

        if (capabilities.containsKey("Accessibility")) {
            add(
                manifest.packageName,
                "Accessibility service declared",
                "Accessibility can observe and automate other apps' UI. Legitimate uses exist (screen readers), " +
                    "but this is the single most abused permission for banking malware.",
                weight = 0.5
            )
        }

        val componentFindings = ArrayList<String>()
        for (c in manifest.components) {
            val exported = c.exported == true || (c.exported == null && c.hasIntentFilter) // pre-31 default
            val deepLink = c.intentActions.any {
                it == "android.intent.action.VIEW" || it == "android.nfc.action.NDEF_DISCOVERED"
            }
            val protected = c.permission != null
            if (exported && !protected) {
                val detail = "${c.type} '${c.name}' is exported without a permission" +
                    (if (deepLink) " and handles VIEW/deep links (attack surface for link-based attacks)" else "")
                componentFindings.add(detail)
                add(manifest.packageName, "Exported ${c.type} without permission", detail + ".", if (deepLink) 0.55 else 0.35)
            }
            if (c.type == "provider" && exported && !protected) {
                add(
                    manifest.packageName,
                    "Exported content provider",
                    "Provider '${c.name}' is reachable by other apps. Provider path permissions and grantUriPermissions decide the actual exposure.",
                    weight = 0.5
                )
            }
        }
        if (manifest.components.count { it.type == "activity" } > 30) {
            add(manifest.packageName, "Large activity surface", "${manifest.components.size} components declared; attack surface grows with each exported entry point.", 0.15)
        }

        val posture = ArrayList<String>()
        if (manifest.usesCleartextTraffic == true) {
            posture.add("Cleartext traffic is explicitly allowed (android:usesCleartextTraffic=true).")
            add(manifest.packageName, "Cleartext traffic allowed", "HTTP is permitted; user data can transit unencrypted networks in plaintext.", 0.6)
        }
        if (manifest.usesCleartextTraffic == null && manifest.targetSdk < 28) {
            posture.add("No usesCleartextTraffic declared and targetSdk < 28: cleartext is allowed by default.")
            add(manifest.packageName, "Legacy cleartext default", "targetSdk ${manifest.targetSdk} < 28 permits cleartext by default.", 0.5)
        }
        if (manifest.networkSecurityConfig == null) {
            posture.add("No networkSecurityConfig: no pinning or explicit trust anchors declared.")
            add(manifest.packageName, "No network security config", "Transport trust relies on the platform default trust store.", 0.25)
        }
        if (manifest.allowBackup != false) {
            posture.add("allowBackup is not disabled: app data can be included in device backups unless excluded by rules.")
            add(manifest.packageName, "Backup may include app data", "allowBackup is ${manifest.allowBackup ?: "unset (defaults to true)"}.", 0.2)
        }
        if (manifest.debuggable == true) {
            posture.add("android:debuggable=true: this is a debug build and must not be distributed.")
            add(manifest.packageName, "Debuggable build", "A debuggable APK allows runtime inspection and is not a release artifact.", 0.8)
        }
        if (manifest.minSdk in 0..23) {
            posture.add("minSdk ${manifest.minSdk}: devices below API 28 lack modern TLS/keystore defaults.")
            add(manifest.packageName, "Old minimum SDK", "minSdk ${manifest.minSdk} accepts Android versions without current security defaults.", 0.3)
        }
        if (manifest.targetSdk in 1..30) {
            posture.add("targetSdk ${manifest.targetSdk}: below 31, exported components default to exported, and Play rejects old targets.")
        }

        // Tracker / ad SDK attribution from embedded domains.
        val trackerHits = HashMap<String, Int>()
        val domains = embeddedDomains.map { it.lowercase() }.distinct()
        for (domain in domains) {
            val rule = com.adshield.pro.core.intel.AetherPlaybook.classify(domain)
            if (rule != null) {
                trackerHits[rule.vendor] = (trackerHits[rule.vendor] ?: 0) + 1
            }
        }
        if (trackerHits.isNotEmpty()) {
            add(
                manifest.packageName,
                "Embedded tracking/ad infrastructure",
                "Domains attributed to ${trackerHits.keys.joinToString()}. Presence indicates SDKs that " +
                    "collect telemetry or serve ads; it does not by itself indicate malicious behaviour.",
                weight = 0.2,
                kind = EvidenceKind.DERIVED
            )
        }

        // Suspicious embedded infrastructure.
        val suspiciousDomains = domains.filter { d ->
            val parsed = UrlInspector.parse("https://$d/")
            UrlInspector.structuralEvidence(parsed, nowMs).any { it.weight >= 0.5 }
        }.take(10)
        if (suspiciousDomains.isNotEmpty()) {
            add(
                manifest.packageName,
                "Structurally suspicious embedded domains",
                "Embedded hosts with lure structure: ${suspiciousDomains.joinToString().take(200)}. " +
                    "Could be legitimately named services; verify before acting.",
                weight = 0.45,
                kind = EvidenceKind.HYPOTHESIS
            )
        }

        val clamped = score.coerceIn(0.0, 100.0).toInt()
        return Report(
            packageName = manifest.packageName,
            riskScore = clamped,
            permissionRisks = permRisks,
            componentFindings = componentFindings,
            postureFindings = posture,
            trackerHits = trackerHits,
            embeddedDomains = domains.take(200),
            evidence = evidence,
            limitations = "Static manifest analysis only. It cannot observe runtime behaviour, does not verify " +
                "native code, and does not prove an APK is safe or malicious. Signature verification is reported " +
                "separately by the Android signature inspector."
        )
    }

    /**
     * Interpretation band for the static score. Deliberately conservative: even the top
     * band says "review", not "malware".
     */
    fun interpret(score: Int): String = when {
        score <= 0 -> "No declared risk signals."
        score < 20 -> "Low declared risk. Normal capabilities for a typical app."
        score < 40 -> "Moderate declared risk. Review permissions against what the app does."
        score < 65 -> "Elevated declared risk. Several sensitive capabilities; justify each one."
        score < 85 -> "High declared risk. Capability profile overlaps known abuse patterns."
        else -> "Very high declared risk. Unless this is a security tool with clear justification, treat with suspicion."
    }
}
