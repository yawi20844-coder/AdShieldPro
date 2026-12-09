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

    /** `_isFoo.value = true` — the shape of a busy flag that gates a control. */
    private val BUSY_FLAG_SET = Regex("""_\w+\.value\s*=\s*true\b""")

    /** `_isFoo.value = false` — clearing it, wherever that happens. */
    private val BUSY_FLAG_CLEAR = Regex("""_\w+\.value\s*=\s*false\b""")

    data class Rule(
        val id: String,
        val description: String,
        /** Relative path that must exist for the rule to be evaluated. */
        val anchor: String,
        val files: (java.io.File) -> List<java.io.File>,
        val check: (List<Pair<String, String>>) -> Pair<Boolean, List<String>>
    )

    /**
     * Splits a (comment-stripped) Kotlin source file into per-function bodies.
     *
     * A new `fun` starts a new body, except in the property-initializer form
     * `val x: T = fun(...) { ... }`, where the `fun` is part of the current declaration. This is
     * enough structure for the invariants checked here and deliberately avoids a real parser.
     */
    internal fun functionBodies(code: String): List<String> {
        val funStart = Regex("""(?:^|\n)\s*(?:private |internal |public |override |suspend |inline )*fun\s+\w+""")
        val bodies = ArrayList<String>()
        val starts = funStart.findAll(code).map { it.range.first }.toList()
        if (starts.isEmpty()) return emptyList()
        for ((index, start) in starts.withIndex()) {
            val end = if (index + 1 < starts.size) starts[index + 1] else code.length
            bodies.add(code.substring(start, end))
        }
        return bodies
    }

    /** Strips line and block comments so prose cannot satisfy or violate a rule. */

    /**
     * True when a DoH or DoT branch reaches the plaintext UDP/TCP path.
     *
     * The previous rule was a proximity regex over 400 characters, which flagged any `when` that
     * listed the three protocols — the one shape that actually *prevents* downgrades. This checks the
     * branch structure instead:
     *
     *  - `DOH -> ... queryUdpOrTcp` / `DOT -> ... queryUdpOrTcp` on the same or following lines, or
     *  - `if (... DOH ...) { ... queryUdpOrTcp ... }` and likewise for DOT.
     *
     * A `UDP_TCP -> queryUdpOrTcp` branch is correct and is never matched.
     */
    /** Exact import matching: SocketTimeoutException is an exception, not a live Socket. */
    internal fun importsLiveNetwork(code: String): Boolean = Regex(
        "^\\s*import\\s+(java\\.net\\.(Socket|DatagramSocket|HttpURLConnection)(?![A-Za-z0-9_])|okhttp3\\.)",
        RegexOption.MULTILINE
    ).containsMatchIn(code)

    fun hasDohOrDotBranchReachingPlaintext(code: String): Boolean {
        // A downgrade lives INSIDE a single `when` block: one branch serves DoH or DoT and also
        // reaches the plaintext call. Checking braces properly matters - a proximity regex over the
        // whole file both missed real fallbacks (the closing brace stopped the match) and flagged
        // the correct protocol dispatch, which is precisely the shape that prevents downgrades.
        for (w in whenBlockBodies(code)) {
            if (anyEncryptedBranchReachesPlaintext(w)) return true
        }
        // if/else style: a DoH or DoT condition whose body calls the plaintext path.
        return Regex(
            "if\\s*\\([^)]*\\b(DOH|DOT)\\b[^)]*\\)[^{]{0,40}\\{[^}]{0,240}?(?:query(?:Single)?Udp|systemDnsFallback)"
        ).containsMatchIn(code.replace(Regex("\\s+"), " "))
    }

    /** Bodies (including braces) of every `when { ... }` / `when (x) { ... }` in [code]. */
    private fun whenBlockBodies(code: String): List<String> {
        val out = ArrayList<String>()
        var from = 0
        while (true) {
            val at = code.indexOf("when", from)
            if (at < 0) break
            val open = code.indexOf('{', at)
            if (open < 0) break
            var depth = 0
            var i = open
            while (i < code.length) {
                when (code[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) break
                    }
                }
                i++
            }
            if (depth == 0) out.add(code.substring(open, i + 1))
            from = open + 1
        }
        return out
    }

    /**
     * True when a branch introduced by a DOH or DOT head also calls the plaintext path before the
     * next branch begins.
     */
    private fun anyEncryptedBranchReachesPlaintext(block: String): Boolean {
        val flat = block.replace(Regex("\\s+"), " ")
        val branchStarts = Regex("->").findAll(flat).map { it.range.first }.toList()
        if (branchStarts.isEmpty()) return false
        val encryptedHead = Regex("\\b(DOH|DOT)\\b")
        val plaintextCall = Regex("query(?:Single)?Udp|systemDnsFallback")
        branchStarts.forEachIndexed { index, start ->
            val head = flat.substring(maxOf(0, start - 40), start)
            if (!encryptedHead.containsMatchIn(head)) return@forEachIndexed
            val end = if (index + 1 < branchStarts.size) branchStarts[index + 1] else flat.length
            if (plaintextCall.containsMatchIn(flat.substring(start, end))) return true
        }
        return false
    }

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
                        // A genuine silent downgrade is a DOH/DOT *case* whose body reaches the
                        // plaintext path. A `when (protocol)` dispatch -- `DOH -> ..., DOT -> ...,
                        // UDP_TCP -> ...` -- mentions all three transports precisely so that it can
                        // never mix them, and must not be flagged. Distinguish by requiring the
                        // plaintext call to appear inside a DOH/DOT branch rather than on the
                        // UDP_TCP branch.
                        val hasSilentDowngrade = hasDohOrDotBranchReachingPlaintext(code)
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
                        val importsNetwork = importsLiveNetwork(code)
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
                files = { root -> kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/engine/dns")) },
                check = { files ->
                    val src = files.firstOrNull { it.first.endsWith("UpstreamDnsResolver.kt") }?.second
                    if (src == null) false to listOf("resolver missing")
                    else {
                        val code = stripComments(src)
                        val protects = code.contains("currentProtector") || code.contains("protect(")
                        protects to listOf(if (protects) "socket protectors wired" else "socket protection missing")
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
                            path.contains("/service/") && source.contains("AgentCoordinator")
                        }
                        (catches && isolates && !dnsDependsOnAgents) to listOf(
                            if (catches) "per-task catch present" else "NO per-task catch",
                            if (isolates) "failure isolation present" else "NO isolation",
                            if (dnsDependsOnAgents) "DNS service references the coordinator (isolation broken)"
                            else "DNS service independent of agents"
                        )
                    }
                }
            ),
            Rule(
                id = "CA-8",
                description = "A busy flag that gates a UI control (isRunning*/isScanning*/isUpdating*) " +
                    "must be cleared on every path, i.e. inside a `finally`.",
                anchor = "app/src/main/java/com/adshield/pro/ui/viewmodel/AdShieldViewModel.kt",
                files = { root -> kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/ui")) },
                check = { files ->
                    // Every one of these flags is bound to `enabled = !flag`. When it was only
                    // cleared on the success path, a single exception (a full disk during a junk
                    // scan, a revoked storage mount, an OkHttp crash) left the button permanently
                    // greyed out until the process died.
                    //
                    // The check is scoped PER FUNCTION on purpose. A file-level "does this file
                    // contain `finally` anywhere" test passes on the pre-fix source, because the
                    // polling loop's try/finally is in a *different* function — a rule that cannot
                    // fail is decoration, not a gate.
                    val offenders = ArrayList<String>()
                    for ((path, source) in files) {
                        for (function in functionBodies(stripComments(source))) {
                            if (!BUSY_FLAG_SET.containsMatchIn(function)) continue
                            if (!BUSY_FLAG_CLEAR.containsMatchIn(function)) continue
                            if (!function.contains("finally")) {
                                offenders.add("$path: a function sets and clears a busy flag without a finally")
                            }
                        }
                    }
                    offenders.isEmpty() to if (offenders.isEmpty()) {
                        listOf("every busy flag is cleared in a finally block")
                    } else {
                        offenders.distinct()
                    }
                }
            ),
            Rule(
                id = "CA-9",
                description = "Every coroutine entry point in the ViewModel must rethrow " +
                    "CancellationException, so cancellation is never mistaken for a failure.",
                anchor = "app/src/main/java/com/adshield/pro/ui/viewmodel/AdShieldViewModel.kt",
                files = { root -> kotlinFilesUnder(java.io.File(root, "app/src/main/java/com/adshield/pro/ui/viewmodel")) },
                check = { files ->
                    val offenders = ArrayList<String>()
                    for ((path, source) in files) {
                        val code = stripComments(source)
                        // A generic `catch (e: Exception)` that does not first rethrow
                        // CancellationException swallows structured cancellation: the coroutine
                        // reports success, a "finally" can then re-enable a control while the work
                        // is still running, and SupervisorJob caches can leak.
                        val genericCatch = code.contains("catch (e: Exception)") ||
                            code.contains("catch (_: Exception)")
                        val rethrows = code.contains("catch (e: CancellationException)")
                        if (genericCatch && !rethrows) offenders.add("$path: generic Exception catch without CancellationException rethrow")
                    }
                    offenders.isEmpty() to if (offenders.isEmpty()) {
                        listOf("cancellation is rethrown before generic handling")
                    } else {
                        offenders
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
