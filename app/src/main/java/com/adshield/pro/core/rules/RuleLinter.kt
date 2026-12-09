package com.adshield.pro.core.rules

import java.util.Locale

/**
 * Static linter for user-authored rule text (R20-02, EV-015).
 *
 * Users paste lists into the custom rules box. Today a typo is accepted silently and simply never
 * matches, and a rule like `||com^` or a block+allow pair can quietly fight the rest of the engine.
 * The linter explains those cases *before* the rules are saved. It never edits, rewrites or
 * reorders the user's text, and it is deliberately conservative: anything it cannot parse with
 * confidence is reported as an error instead of being "fixed".
 *
 * Pure logic, no Android types, no I/O.
 */
object RuleLinter {

    enum class Severity { ERROR, WARNING, INFO }

    data class Finding(
        val severity: Severity,
        val code: String,
        val line: Int,
        val rule: String,
        val message: String,
    )

    data class Report(
        val totalLines: Int,
        val rules: Int,
        val findings: List<Finding>,
    ) {
        val errors: List<Finding> get() = findings.filter { it.severity == Severity.ERROR }
        val warnings: List<Finding> get() = findings.filter { it.severity == Severity.WARNING }
        val hasErrors: Boolean get() = errors.isNotEmpty()
        val summary: String
            get() = when {
                totalLines == 0 -> "No rules to check."
                findings.isEmpty() -> "$rules rule(s) checked; no problems found."
                else -> "$rules rule(s) checked; ${errors.size} error(s), ${warnings.size} warning(s)."
            }
    }

    private enum class Kind { BLOCK, ALLOW }

    private data class Parsed(val kind: Kind, val domain: String, val line: Int, val raw: String)

    private val HOSTS_PREFIXES = setOf("0.0.0.0", "127.0.0.1", "::", "::1")

    private val LABEL = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")

    /** Hosts-file directives that are configuration, not rules, and must not be flagged. */
    private val HOSTS_NOISE = setOf("localhost", "localhost.localdomain", "broadcasthost", "ip6-localhost", "ip6-loopback")

    fun lint(text: String): Report {
        val findings = ArrayList<Finding>()
        val parsed = ArrayList<Parsed>()
        var lineNo = 0
        var total = 0

        for (rawLine in text.lineSequence()) {
            lineNo += 1
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            total += 1
            if (line.startsWith("!") || line.startsWith("#") || line.startsWith("[")) continue

            val hosts = parseHosts(line)
            if (hosts != null) {
                if (hosts.isEmpty()) {
                    findings += Finding(
                        Severity.WARNING, "HOSTS_MALFORMED", lineNo, line,
                        "Hosts-style line has an address but no domain name.",
                    )
                }
                for (domain in hosts) {
                    if (domain in HOSTS_NOISE) continue
                    if (!isDomain(domain)) {
                        findings += Finding(
                            Severity.ERROR, "INVALID_DOMAIN", lineNo, line,
                            "\"$domain\" is not a valid domain name.",
                        )
                        continue
                    }
                    parsed += Parsed(Kind.BLOCK, domain, lineNo, line)
                }
                continue
            }

            val rule = parseRule(line)
            if (rule == null) {
                findings += Finding(
                    Severity.ERROR, "UNRECOGNISED", lineNo, line,
                    "This line is not a filter rule, a hosts entry or a comment.",
                )
                continue
            }
            if (rule.pathIgnored) {
                findings += Finding(
                    Severity.WARNING, "PATH_IGNORED", lineNo, line,
                    "Path rules are not used by DNS filtering; only \"${rule.domain}\" will be applied.",
                )
            }
            if (!isDomain(rule.domain)) {
                val domain = rule.domain
                if (domain.isNotEmpty() && !domain.contains('.')) {
                    findings += Finding(
                        Severity.ERROR, "TLD_WIDE", lineNo, line,
                        "Blocking a whole top-level domain (\"$domain\") breaks unrelated sites.",
                    )
                } else {
                    findings += Finding(
                        Severity.ERROR, "INVALID_DOMAIN", lineNo, line,
                        "\"$domain\" is not a valid domain name.",
                    )
                }
                continue
            }
            parsed += Parsed(rule.kind, rule.domain, lineNo, line)
        }

        findings += duplicateAndConflictFindings(parsed)
        findings += shadowFindings(parsed)

        return Report(total, parsed.size, findings.sortedWith(compareBy({ it.line }, { it.severity.ordinal }, { it.code })))
    }

    private fun parseHosts(line: String): List<String>? {
        val tokens = line.split(' ', '\t').filter { it.isNotEmpty() }
        if (tokens.isEmpty() || tokens[0] !in HOSTS_PREFIXES) return null
        return tokens.drop(1)
            .map { it.lowercase(Locale.ROOT).trimEnd('.') }
            .filter { it.isNotEmpty() }
    }

    private class ParsedLine(val kind: Kind, val domain: String, val pathIgnored: Boolean)

    /** @return the parsed rule, or null when the line is not a rule this linter understands. */
    private fun parseRule(line: String): ParsedLine? {
        var body = line
        var kind = Kind.BLOCK
        if (body.startsWith("@@")) {
            kind = Kind.ALLOW
            body = body.substring(2)
        }
        if (!body.startsWith("||")) return null
        body = body.substring(2)
        val options = body.indexOf('$')
        if (options >= 0) body = body.substring(0, options)
        val caret = body.indexOf('^')
        if (caret >= 0) {
            // Anything after the separator is a path/pattern this app's engine does not use.
            body = body.substring(0, caret)
        }
        var pathIgnored = false
        val slash = body.indexOf('/')
        if (slash >= 0) {
            pathIgnored = true
            body = body.substring(0, slash)
        }
        val domain = body.lowercase(Locale.ROOT).trimEnd('.')
        if (domain.isEmpty()) return null
        if (domain.contains('*')) return null
        return ParsedLine(kind, domain, pathIgnored)
    }

    private fun isDomain(domain: String): Boolean {
        if (domain.length > 253) return false
        val labels = domain.split('.')
        if (labels.size < 2) return false
        if (labels.any { it.isEmpty() || it.length > 63 || !LABEL.matches(it) }) return false
        val tld = labels.last()
        return tld.length >= 2 && tld.any { it.isLetter() }
    }

    private fun duplicateAndConflictFindings(parsed: List<Parsed>): List<Finding> {
        val out = ArrayList<Finding>()
        val seen = HashMap<String, Parsed>()
        val kindsByDomain = HashMap<String, MutableSet<Kind>>()
        for (p in parsed) {
            val key = "${p.kind}|${p.domain}"
            val first = seen[key]
            if (first != null) {
                out += Finding(
                    Severity.WARNING, "DUPLICATE", p.line, p.raw,
                    "Same rule already appears on line ${first.line}.",
                )
            } else {
                seen[key] = p
            }
            kindsByDomain.getOrPut(p.domain) { LinkedHashSet() }.add(p.kind)
        }
        for ((domain, kinds) in kindsByDomain) {
            if (kinds.size == 2) {
                val line = parsed.first { it.domain == domain }.line
                out += Finding(
                    Severity.ERROR, "ALLOW_BLOCK_CONFLICT", line, domain,
                    "$domain is both blocked and allowed. Allow rules win, so the block does nothing.",
                )
            }
        }
        return out
    }

    private fun shadowFindings(parsed: List<Parsed>): List<Finding> {
        val out = ArrayList<Finding>()
        // Only earlier rules can shadow later ones, and only a parent domain shadows a child.
        for ((index, rule) in parsed.withIndex()) {
            if (!rule.domain.contains('.')) continue
            val parentMatch = parsed.take(index).firstOrNull { earlier ->
                earlier.kind == rule.kind && rule.domain.endsWith(".${earlier.domain}")
            }
            if (parentMatch != null) {
                out += Finding(
                    Severity.INFO, "SHADOWED", rule.line, rule.raw,
                    "Already covered by \"${parentMatch.domain}\" on line ${parentMatch.line}.",
                )
            }
        }
        return out
    }
}
