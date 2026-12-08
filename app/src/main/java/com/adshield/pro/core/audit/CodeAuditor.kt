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

    /** Strips line and block comments without treating `//` inside string literals as a comment. */
    fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var index = 0
        var blockDepth = 0
        while (index < source.length) {
            val current = source[index]
            val next = source.getOrNull(index + 1)
            if (blockDepth > 0) {
                if (current == '/' && next == '*') {
                    blockDepth++
                    index += 2
                } else if (current == '*' && next == '/') {
                    blockDepth--
                    index += 2
                } else {
                    if (current == '\n') out.append(current)
                    index++
                }
                continue
            }
            when {
                current == '/' && next == '/' -> {
                    index += 2
                    while (index < source.length && source[index] != '\n') index++
                }
                current == '/' && next == '*' -> {
                    blockDepth = 1
                    index += 2
                }
                current == '"' && next == '"' && source.getOrNull(index + 2) == '"' -> {
                    out.append("\"\"\"")
                    index += 3
                    while (index < source.length) {
                        if (source[index] == '"' && source.getOrNull(index + 1) == '"' &&
                            source.getOrNull(index + 2) == '"'
                        ) {
                            out.append("\"\"\"")
                            index += 3
                            break
                        }
                        out.append(source[index])
                        index++
                    }
                }
                current == '"' || current == '\'' -> {
                    val quote = current
                    out.append(quote)
                    index++
                    while (index < source.length) {
                        val ch = source[index]
                        out.append(ch)
                        index++
                        if (ch == '\\' && index < source.length) {
                            out.append(source[index])
                            index++
                        } else if (ch == quote) {
                            break
                        }
                    }
                }
                else -> {
                    out.append(current)
                    index++
                }
            }
        }
        return out.toString()
    }

    private fun readBounded(file: java.io.File): String? {
        if (!file.isFile || file.length() > MAX_FILE_BYTES) return null
        return runCatching { file.readText() }.getOrNull()
    }

    private fun kotlinFilesUnder(dir: java.io.File): List<java.io.File> =
        if (!dir.isDirectory) emptyList()
        else dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    /** Returns the body of the first balanced brace block following [marker]. */
    private fun blockAfter(source: String, marker: String): String? {
        val markerIndex = source.indexOf(marker)
        if (markerIndex < 0) return null
        val open = if (marker.endsWith("{")) {
            markerIndex + marker.length - 1
        } else {
            source.indexOf('{', markerIndex + marker.length)
        }
        if (open < 0) return null
        var depth = 0
        for (index in open until source.length) {
            when (source[index]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(open + 1, index)
                }
            }
        }
        return null
    }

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
                        val dohBlock = blockAfter(code, "DnsProtocol.DOH -> {")
                        val dotBlock = blockAfter(code, "DnsProtocol.DOT -> {")
                        val dohFailsClosed = dohBlock?.contains("buildServFailResponse") == true
                        val dotFailsClosed = dotBlock?.contains("buildServFailResponse") == true
                        val plaintextCalls = listOf("queryUdpOrTcp", "querySingleUdpServer")
                        val hasSilentDowngrade = plaintextCalls.any { call ->
                            dohBlock?.contains(call) == true || dotBlock?.contains(call) == true
                        }
                        val ok = dohFailsClosed && dotFailsClosed && !hasSilentDowngrade
                        ok to listOf(
                            if (dohFailsClosed) "DoH fails closed with SERVFAIL" else "DoH SERVFAIL synthesis MISSING",
                            if (dotFailsClosed) "DoT fails closed with SERVFAIL" else "DoT SERVFAIL synthesis MISSING",
                            if (hasSilentDowngrade) "possible plaintext downgrade path found" else "no plaintext downgrade path found"
                        )
                    }
                }
            ),
            Rule(
                id = "CA-2",
                description = "Only DNS virtual addresses may be routed into the tunnel (no 0.0.0.0/0).",
                anchor = "app/src/main/java/com/adshield/pro/service/AdShieldVpnService.kt",
                files = { root -> kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/service")) },
                check = { files ->
                    val svc = files.firstOrNull { it.first.endsWith("AdShieldVpnService.kt") }
                    if (svc == null) false to listOf("AdShieldVpnService.kt not found")
                    else {
                        val code = stripComments(svc.second)
                        val fullTunnel = Regex("addRoute\\(\\s*\"(0\\.0\\.0\\.0|::)/0\"").containsMatchIn(code)
                        val dnsRoute = code.contains("addRoute(VIRTUAL_IPV4_DNS, 32)")
                        val dnsRoute6 = code.contains("addRoute(VIRTUAL_IPV6_DNS, 128)")
                        val ok = !fullTunnel && dnsRoute && dnsRoute6
                        ok to listOf(
                            if (fullTunnel) "FULL-TUNNEL ROUTE FOUND (policy violation)" else "no full-tunnel route",
                            if (dnsRoute) "IPv4 /32 DNS route present" else "IPv4 /32 DNS route missing",
                            if (dnsRoute6) "IPv6 /128 DNS route present" else "IPv6 /128 DNS route missing"
                        )
                    }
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
                files = { root ->
                    kotlinFilesUnder(java.io.File(root, "app/src/main/java")) +
                        java.io.File(root, "app/src/main/res").walkTopDown()
                            .filter { it.isFile && it.extension == "xml" }.toList() +
                        listOfNotNull(java.io.File(root, "app/src/main/AndroidManifest.xml").takeIf { it.isFile })
                },
                check = { files ->
                    val manifest = files.firstOrNull { it.first.endsWith("AndroidManifest.xml") }
                    if (manifest == null) false to listOf("manifest missing")
                    else {
                        val text = manifest.second
                        val cleartextDisabled = text.contains("android:usesCleartextTraffic=\"false\"")
                        val backupDisabled = text.contains("android:allowBackup=\"false\"")
                        val httpEndpoint = Regex("\"http://[A-Za-z0-9]")
                        val offenders = files.filter { (path, source) ->
                            if (path.endsWith("CodeAuditor.kt")) false
                            else {
                                val code = stripComments(source)
                                // Android XML namespaces are identifiers, not network endpoints.
                                val withoutNamespaces = code.replace(
                                    Regex("http://schemas\\.android\\.com/[^\"\\s]+"),
                                    ""
                                )
                                httpEndpoint.containsMatchIn(withoutNamespaces)
                            }
                        }.map { it.first }
                        val ok = cleartextDisabled && backupDisabled && offenders.isEmpty()
                        ok to listOf(
                            if (cleartextDisabled) "cleartext disabled" else "CLEARTEXT ENABLED",
                            if (backupDisabled) "backup disabled" else "BACKUP ENABLED",
                            if (offenders.isEmpty()) "no embedded plain-HTTP endpoints"
                            else "plain-HTTP endpoints found: $offenders"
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
                description = "Upstream sockets must be protected from the tunnel (VpnService.protect).",
                anchor = "app/src/main/java/com/adshield/pro/engine/dns/UpstreamDnsResolver.kt",
                files = { root ->
                    kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/engine/dns")) +
                        kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/service"))
                },
                check = { files ->
                    val src = files.firstOrNull { it.first.endsWith("UpstreamDnsResolver.kt") }?.second
                    val service = files.firstOrNull { it.first.endsWith("AdShieldVpnService.kt") }?.second
                    if (src == null || service == null) false to listOf("resolver or VPN service missing")
                    else {
                        val code = stripComments(src)
                        val serviceCode = stripComments(service)
                        val dotBlock = blockAfter(code, "private fun queryDotServer")
                        val tcpBlock = blockAfter(code, "fun querySingleTcpServer")
                        val udpBlock = blockAfter(code, "private fun querySingleUdpServer")
                        val httpsFactoryBlock = blockAfter(code, "private val protectedSocketFactory")
                        val protectsTcp = dotBlock?.contains("protectTcpSocket(rawSocket)") == true &&
                            tcpBlock?.contains("protectTcpSocket(socket)") == true
                        val protectsUdp = udpBlock?.contains("protectDatagramSocket(socket)") == true
                        val protectsHttps = code.contains(".socketFactory(protectedSocketFactory)") &&
                            httpsFactoryBlock?.contains("protectTcpSocket(socket)") == true
                        val wired = serviceCode.contains("upstreamDnsResolver.bindVpnSocketProtectors") &&
                            serviceCode.contains("protectTcp = { socket -> protect(socket) }") &&
                            serviceCode.contains("protectUdp = { datagramSocket -> protect(datagramSocket) }")
                        val protects = protectsTcp && protectsUdp && protectsHttps && wired
                        protects to listOf(
                            if (protectsTcp) "DoT/TCP sockets protected before connect" else "TCP socket protection missing",
                            if (protectsUdp) "UDP socket protected before connect" else "UDP socket protection missing",
                            if (protectsHttps) "HTTPS uses protected socket factory" else "HTTPS protection missing",
                            if (wired) "VPN protectors bound" else "VPN protectors not bound"
                        )
                    }
                }
            ),
            Rule(
                id = "CA-7",
                description = "Optional intelligence must be isolated: the coordinator catches per-agent " +
                    "failures and the DNS service must not depend on any agent.",
                anchor = "app/src/main/java/com/adshield/pro/core/agents/AgentRuntime.kt",
                files = { root ->
                    kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/core/agents")) +
                        kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/service"))
                },
                check = { files ->
                    val coordinator = files.firstOrNull { it.first.endsWith("AgentRuntime.kt") }?.second
                    if (coordinator == null) false to listOf("coordinator missing")
                    else {
                        val code = stripComments(coordinator)
                        val catches = code.contains("catch (t: Throwable)")
                        val isolates = code.contains("MAX_CONSECUTIVE_FAILURES")
                        val dnsDependsOnAgents = files.any { (path, source) ->
                            path.contains("/service/") && stripComments(source).contains("AgentCoordinator")
                        }
                        (catches && isolates && !dnsDependsOnAgents) to listOf(
                            if (catches) "per-task catch present" else "NO per-task catch",
                            if (isolates) "failure isolation present" else "NO isolation",
                            if (dnsDependsOnAgents) "DNS service references the coordinator (isolation broken)"
                            else "DNS service independent of agents"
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
