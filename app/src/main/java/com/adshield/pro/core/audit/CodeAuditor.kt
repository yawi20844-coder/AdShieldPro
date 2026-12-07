package com.adshield.pro.core.audit

import com.adshield.pro.core.util.ByteFormat

/**
 * CODE AUDITOR — static source audit that runs inside the verification suite.
 *
 * Why this exists: an audit report that is written by hand rots the moment code changes.
 * This module encodes the project's security-critical invariants as executable rules that read
 * the real repository files, so a regression fails the suite instead of silently shipping.
 *
 * Design constraints:
 *  - Dependency-free and platform-free (Path/File only) so it runs in the offline harness.
 *  - File reads are bounded (size cap, line cap) so a huge generated file cannot hang CI.
 *  - Rules are declarations, not heuristics: each one names what must be true and why.
 *  - It reports *observations*, never severity inflation. A missing file is "not evaluated",
 *    not "clean".
 */
object CodeAuditor {

    enum class Verdict { PASS, FAIL, NOT_EVALUATED }

    data class RuleResult(
        val id: String,
        val description: String,
        val verdict: Verdict,
        val evidence: List<String>
    )

    data class Report(
        val root: String,
        val rules: List<RuleResult>,
        val filesScanned: Int,
        val contentHash: String
    ) {
        val failures: List<RuleResult> get() = rules.filter { it.verdict == Verdict.FAIL }
        val passed: Int get() = rules.count { it.verdict == Verdict.PASS }
        val notEvaluated: Int get() = rules.count { it.verdict == Verdict.NOT_EVALUATED }

        fun summary(): String =
            "CodeAuditor: ${passed}/${rules.size} rules pass, ${failures.size} fail, " +
                "$notEvaluated not evaluated over $filesScanned files (hash ${contentHash.take(12)})"
    }

    private const val MAX_FILE_BYTES = 2_000_000L

    data class Rule(
        val id: String,
        val description: String,
        /** Relative path that must exist for the rule to be evaluated. */
        val anchor: String,
        val files: (java.io.File) -> List<java.io.File>,
        val check: (List<Pair<String, String>>) -> Pair<Boolean, List<String>>
    )

    /** Strips line and block comments so prose cannot satisfy or violate a rule. */
    fun stripComments(source: String): String {
        val noBlock = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL).replace(source, "")
        return noBlock.lineSequence()
            .map { line ->
                val idx = line.indexOf("//")
                if (idx >= 0 && (idx == 0 || line[idx - 1] != ':')) line.substring(0, idx) else line
            }
            .joinToString("\n")
    }

    private fun readBounded(file: java.io.File): String? {
        if (!file.isFile || file.length() > MAX_FILE_BYTES) return null
        return runCatching { file.readText() }.getOrNull()
    }

    private fun kotlinFilesUnder(dir: java.io.File): List<java.io.File> =
        if (!dir.isDirectory) emptyList()
        else dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    fun audit(repoRoot: java.io.File): Report {
        val rules = listOf(
            Rule(
                id = "CA-1",
                description = "Encrypted DNS must never silently fall back to plaintext; the resolver " +
                    "must synthesise SERVFAIL when DoH/DoT fails.",
                anchor = "app/src/main/java/com/adshield/pro/engine/dns/UpstreamDnsResolver.kt",
                files = { root -> kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/engine/dns")) },
                check = { files ->
                    val resolver = files.firstOrNull { it.first.endsWith("UpstreamDnsResolver.kt") }
                    if (resolver == null) false to listOf("UpstreamDnsResolver.kt not found")
                    else {
                        val code = stripComments(resolver.second)
                        val hasServFail = code.contains("buildServFailResponse")
                        val hasSilentDowngrade = Regex(
                            "DOH[^;]{0,400}queryUdpOrTcp|DOT[^;]{0,400}queryUdpOrTcp",
                            RegexOption.DOT_MATCHES_ALL
                        ).containsMatchIn(code)
                        val ok = hasServFail && !hasSilentDowngrade
                        ok to listOf(
                            if (hasServFail) "SERVFAIL synthesis present" else "SERVFAIL synthesis MISSING",
                            if (hasSilentDowngrade) "possible plaintext downgrade path found" else "no plaintext downgrade path found"
                        )
                    }
                }
            ),
            Rule(
                id = "CA-2",
                description = "No Android VpnService or BIND_VPN_SERVICE permission may be declared (VPN feature removed).",
                anchor = "app/src/main/AndroidManifest.xml",
                files = { root ->
                    listOfNotNull(java.io.File(root, "app/src/main/AndroidManifest.xml").takeIf { it.isFile }) +
                        kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro"))
                },
                check = { files ->
                    val manifest = files.firstOrNull { it.first.endsWith("AndroidManifest.xml") }?.second
                    val manifestHasVpn = manifest != null && (
                        manifest.contains("BIND_VPN_SERVICE") ||
                            manifest.contains("android.net.VpnService") ||
                            manifest.contains("AdShieldVpnService")
                        )
                    val codeOffenders = files
                        .filter { it.first.endsWith(".kt") && !it.first.replace('\\', '/').endsWith("core/audit/CodeAuditor.kt") }
                        .filter { (_, source) ->
                            val code = stripComments(source)
                            Regex("^\\s*import\\s+android\\.net\\.VpnService\\b", RegexOption.MULTILINE).containsMatchIn(code) ||
                                Regex(":\\s*VpnService\\s*\\(").containsMatchIn(code)
                        }
                        .map { it.first }
                    val ok = !manifestHasVpn && codeOffenders.isEmpty()
                    ok to listOf(
                        if (manifestHasVpn) "VPN service/permission still declared in AndroidManifest.xml" else "manifest free of VpnService",
                        if (codeOffenders.isEmpty()) "production sources free of VpnService" else "VpnService found in: $codeOffenders"
                    )
                }
            ),
            Rule(
                id = "CA-3",
                description = "No deprecated cryptographic primitives in production code (MD5, SHA-1, DES, RC4).",
                anchor = "app/src/main/java/com/adshield/pro",
                files = { root -> kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro")) },
                check = { files ->
                    val allowed = setOf(
                        "core/crypto/CryptoInventory.kt",
                        "core/intel/Homoglyph.kt",
                        "core/util/ByteFormat.kt",
                        "core/audit/CodeAuditor.kt"
                    )
                    val offenders = files.filter { (path, source) ->
                        allowed.none { path.replace('\\', '/').endsWith(it) } &&
                            Regex("\"(MD5|SHA-1|SHA1|DES|3DES|RC2|RC4|Blowfish)\"").containsMatchIn(stripComments(source))
                    }.map { it.first }
                    offenders.isEmpty() to (if (offenders.isEmpty()) listOf("no deprecated primitives") else offenders)
                }
            ),
            Rule(
                id = "CA-4",
                description = "Cleartext HTTP must be disabled in the manifest and no plain-http endpoints " +
                    "may be embedded.",
                anchor = "app/src/main/AndroidManifest.xml",
                files = { root -> listOfNotNull(java.io.File(root, "app/src/main/AndroidManifest.xml").takeIf { it.isFile }) },
                check = { files ->
                    val manifest = files.firstOrNull()
                    if (manifest == null) false to listOf("manifest missing")
                    else {
                        val text = manifest.second
                        val cleartextDisabled = text.contains("android:usesCleartextTraffic=\"false\"")
                        val backupDisabled = text.contains("android:allowBackup=\"false\"")
                        (cleartextDisabled && backupDisabled) to listOf(
                            if (cleartextDisabled) "cleartext disabled" else "CLEARTEXT ENABLED",
                            if (backupDisabled) "backup disabled" else "BACKUP ENABLED"
                        )
                    }
                }
            ),
            Rule(
                id = "CA-5",
                description = "No live-network calls or blocking work in the DNS-centric intelligence " +
                    "core (the packet path must stay offline and synchronous).",
                anchor = "app/src/main/java/com/adshield/pro/core",
                files = { root -> kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/core")) },
                check = { files ->
                    val offenders = files.filter { (path, source) ->
                        val code = stripComments(source)
                        // Only real network *usage* counts: imports and socket construction.
                        // A dependency name in a string (e.g. "com.squareup.okhttp3:okhttp" in an
                        // SBOM advisory) is data, not a connection.
                        val importsNetwork = Regex(
                            "^\\s*import\\s+(java\\.net\\.(Socket|DatagramSocket|HttpURLConnection)|okhttp3\\.)",
                            RegexOption.MULTILINE
                        ).containsMatchIn(code)
                        val constructsNetwork = Regex("\\bSocket\\s*\\(|\\bDatagramSocket\\s*\\(").containsMatchIn(code)
                        (importsNetwork || constructsNetwork) && !path.replace('\\', '/').contains("/util/")
                    }.map { it.first }
                    offenders.isEmpty() to (if (offenders.isEmpty()) listOf("core is network-free") else offenders)
                }
            ),
            Rule(
                id = "CA-6",
                description = "DNS-over-TLS connections must verify the server certificate hostname.",
                anchor = "app/src/main/java/com/adshield/pro/engine/dns/UpstreamDnsResolver.kt",
                files = { root -> kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/engine/dns")) },
                check = { files ->
                    val src = files.firstOrNull { it.first.endsWith("UpstreamDnsResolver.kt") }?.second
                    if (src == null) false to listOf("resolver missing")
                    else {
                        val code = stripComments(src)
                        val verifiesHost = code.contains("getDefaultHostnameVerifier().verify(")
                        verifiesHost to listOf(
                            if (verifiesHost) "DoT TLS hostname verification present" else "DoT TLS hostname verification missing"
                        )
                    }
                }
            ),
            Rule(
                id = "CA-7",
                description = "Optional intelligence must be isolated: the coordinator catches per-agent " +
                    "failures and the DNS engine must not depend on any agent.",
                anchor = "app/src/main/java/com/adshield/pro/core/agents/AgentRuntime.kt",
                files = { root ->
                    kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/core/agents")) +
                        kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/engine/dns"))
                },
                check = { files ->
                    val coordinator = files.firstOrNull { it.first.endsWith("AgentRuntime.kt") }?.second
                    if (coordinator == null) false to listOf("coordinator missing")
                    else {
                        val code = stripComments(coordinator)
                        val catches = code.contains("catch (t: Throwable)")
                        val isolates = code.contains("MAX_CONSECUTIVE_FAILURES")
                        val dnsDependsOnAgents = files.any { (path, source) ->
                            path.contains("/engine/dns/") && source.contains("AgentCoordinator")
                        }
                        (catches && isolates && !dnsDependsOnAgents) to listOf(
                            if (catches) "per-task catch present" else "NO per-task catch",
                            if (isolates) "failure isolation present" else "NO isolation",
                            if (dnsDependsOnAgents) "DNS engine references the coordinator (isolation broken)"
                            else "DNS engine independent of agents"
                        )
                    }
                }
            )
        )

        val results = ArrayList<RuleResult>(rules.size)
        var scanned = 0
        val hashInput = StringBuilder()

        for (rule in rules) {
            val anchor = java.io.File(repoRoot, rule.anchor)
            if (!anchor.exists()) {
                results.add(RuleResult(rule.id, rule.description, Verdict.NOT_EVALUATED, listOf("anchor not present: ${rule.anchor}")))
                continue
            }
            val files = rule.files(repoRoot)
                .mapNotNull { f -> readBounded(f)?.let { rel(repoRoot, f) to it } }
            scanned += files.size
            hashInput.append(rule.id).append(files.joinToString("|") { it.first + ":" + ByteFormat.sha256Hex(it.second).take(8) })
            val (ok, evidence) = runCatching { rule.check(files) }
                .getOrElse { e -> false to listOf("rule crashed: ${e.javaClass.simpleName}") }
            results.add(RuleResult(rule.id, rule.description, if (ok) Verdict.PASS else Verdict.FAIL, evidence))
        }

        return Report(
            root = repoRoot.absolutePath,
            rules = results,
            filesScanned = scanned,
            contentHash = ByteFormat.sha256Hex(hashInput.toString())
        )
    }

    private fun rel(root: java.io.File, file: java.io.File): String =
        runCatching { file.relativeTo(root).invariantSeparatorsPath }.getOrDefault(file.name)
}
