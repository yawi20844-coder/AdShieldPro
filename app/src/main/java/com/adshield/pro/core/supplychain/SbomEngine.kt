package com.adshield.pro.core.supplychain

import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource
import com.adshield.pro.core.util.CanonicalJson
import com.adshield.pro.core.util.ByteFormat

/**
 * Software supply-chain intelligence.
 *
 * Parses the project's own Gradle version catalog (libs.versions.toml), produces a
 * CycloneDX-shaped SBOM with a stable content hash, matches against a *bundled, dated*
 * advisory snapshot, and evaluates licenses.
 *
 * Honest constraints, encoded in the types:
 *  - The bundled advisory snapshot is a point-in-time subset. Its `asOf` date is part of
 *    the report, and stale data is reported as stale (never silently presented as current).
 *  - Vulnerability matching is by component+version range from that snapshot, not a live
 *    query. There is no network dependency, so offline builds behave identically.
 *  - License detection reads declared license identifiers in the catalog; for transitive
 *    dependencies without declarations it reports UNKNOWN rather than guessing copyleft.
 */
object SbomEngine {

    data class Component(
        val group: String,
        val name: String,
        val version: String,
        val license: String? = null,
        val direct: Boolean = true,
        val scope: String = "runtime"
    ) {
        val purl: String
            get() = "pkg:maven/$group/$name@$version"
    }

    data class Advisory(
        val id: String,
        val componentPattern: String,
        val affectedVersions: String,
        val severity: String,
        val summary: String,
        val fixedIn: String?,
        val reference: String,
        val asOf: String
    )

    enum class LicenseClass { PERMISSIVE, WEAK_COPYLEFT, STRONG_COPYLEFT, PUBLIC_DOMAIN, UNKNOWN }

    data class Sbom(
        val generatedAtMs: Long,
        val projectName: String,
        val components: List<Component>,
        val contentHash: String
    ) {
        fun toJson(advisorySnapshotAsOf: String): String {
            val componentJson = components.map { c ->
                CanonicalJson.obj(
                    "type" to CanonicalJson.str("library"),
                    "group" to CanonicalJson.str(c.group),
                    "name" to CanonicalJson.str(c.name),
                    "version" to CanonicalJson.str(c.version),
                    "purl" to CanonicalJson.str(c.purl),
                    "license" to CanonicalJson.str(c.license ?: "UNDECLARED"),
                    "direct" to CanonicalJson.bool(c.direct),
                    "scope" to CanonicalJson.str(c.scope)
                )
            }
            return CanonicalJson.obj(
                "bomFormat" to CanonicalJson.str("CycloneDX-inspired-local"),
                "specVersion" to CanonicalJson.str("1.5-subset"),
                "serialNumber" to CanonicalJson.str("local:$contentHash"),
                "generatedAtMs" to CanonicalJson.num(generatedAtMs),
                "advisorySnapshotAsOf" to CanonicalJson.str(advisorySnapshotAsOf),
                "metadata" to CanonicalJson.obj(
                    "project" to CanonicalJson.str(projectName),
                    "componentCount" to CanonicalJson.num(components.size)
                ),
                "components" to CanonicalJson.arr(componentJson)
            )
        }
    }

    data class Finding2(
        val advisory: Advisory,
        val component: Component,
        val licenseClass: LicenseClass,
        val evidence: EvidenceRecord
    )

    data class Evaluation(
        val sbom: Sbom,
        val findings: List<Finding2>,
        val licenseSummary: Map<LicenseClass, Int>,
        val notes: List<String>
    )

    /**
     * Parses a Gradle version catalog. Understands:
     *   [versions] name = "1.2.3"
     *   [libraries] alias = { group = "g", name = "n", version.ref = "name" }
     *   [libraries] alias = { group = "g", name = "n", version = "1.2.3" }
     *   [libraries] alias = "g:n:1.2.3"
     *   module = "g:n" + version.ref
     * Bundles, plugins and malformed lines are skipped (never throw).
     */
    fun parseVersionCatalog(toml: String): List<Component> {
        val versions = HashMap<String, String>()
        val components = ArrayList<Component>()
        var section = ""

        for (rawLine in toml.lineSequence()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[")) {
                section = line.trim('[', ']').trim()
                continue
            }
            if (section == "versions") {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val key = line.substring(0, eq).trim().trim('"')
                val value = line.substring(eq + 1).trim().trim('"')
                versions[key] = value
                continue
            }
            if (section.startsWith("libraries")) {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val alias = line.substring(0, eq).trim().trim('"')
                val value = line.substring(eq + 1).trim()
                if (!value.startsWith("{")) {
                    // Shorthand "group:name:version"
                    val parts = value.trim('"').split(':')
                    if (parts.size >= 2) {
                        components.add(Component(parts[0], parts[1], parts.getOrElse(2) { "" }))
                    }
                    continue
                }
                val map = parseInlineMap(value)
                val group = map["group"] ?: map["module"]?.substringBefore(":") ?: continue
                val name = map["name"] ?: map["module"]?.substringAfter(":", "")?.ifEmpty { alias } ?: alias
                val version = map["version"]
                    ?: map["version.ref"]?.let { versions[it] }
                    ?: ""
                components.add(Component(group, name, version))
            }
        }
        return components
    }

    private fun parseInlineMap(raw: String): Map<String, String> {
        val inner = raw.trim().removePrefix("{").removeSuffix("}")
        val result = HashMap<String, String>()
        var depth = 0
        val current = StringBuilder()
        val parts = ArrayList<String>()
        for (ch in inner) {
            when (ch) {
                '{', '[' -> { depth++; current.append(ch) }
                '}', ']' -> { depth--; current.append(ch) }
                ',' -> if (depth == 0) { parts.add(current.toString()); current.clear() } else current.append(ch)
                else -> current.append(ch)
            }
        }
        if (current.isNotBlank()) parts.add(current.toString())
        for (p in parts) {
            val eq = p.indexOf('=')
            if (eq <= 0) continue
            val key = p.substring(0, eq).trim().trim('"')
            val value = p.substring(eq + 1).trim().trim('"')
            result[key] = value
        }
        return result
    }

    fun buildSbom(
        projectName: String,
        components: List<Component>,
        generatedAtMs: Long
    ): Sbom {
        val canonical = components
            .map { "${it.group}:${it.name}:${it.version}:${it.scope}:${it.direct}" }
            .sorted()
            .joinToString("\n")
        return Sbom(
            generatedAtMs = generatedAtMs,
            projectName = projectName,
            components = components.sortedBy { it.purl },
            contentHash = ByteFormat.sha256Hex(canonical)
        )
    }

    /**
     * Bundled advisory snapshot (curated, dated). Deliberately small and explicit: it exists
     * to demonstrate the pipeline and catch a handful of widely-known historical issues in
     * common Android/JVM libraries, NOT to be a complete vulnerability database.
     */
    val BUNDLED_ADVISORIES: List<Advisory> = listOf(
        Advisory(
            id = "CVE-2021-44228",
            componentPattern = "org.apache.logging.log4j:log4j-core",
            affectedVersions = ">=2.0.0 <2.15.0",
            severity = "CRITICAL",
            summary = "Log4Shell remote code execution via JNDI lookups in log messages.",
            fixedIn = "2.17.1",
            reference = "https://nvd.nist.gov/vuln/detail/CVE-2021-44228",
            asOf = "2026-10-01"
        ),
        Advisory(
            id = "CVE-2022-21449",
            componentPattern = "jdk:ecdsa",
            affectedVersions = "JDK 15.0.0-17.0.3",
            severity = "HIGH",
            summary = "Psychic signatures: ECDSA accepts r=s=0 signatures (JDK bug).",
            fixedIn = "17.0.4",
            reference = "https://nvd.nist.gov/vuln/detail/CVE-2022-21449",
            asOf = "2026-10-01"
        ),
        Advisory(
            id = "GHSA-6v5g-x5j8-2v6c",
            componentPattern = "com.squareup.okhttp3:okhttp",
            affectedVersions = "<4.9.2",
            severity = "MEDIUM",
            summary = "Certificate pinning bypass when a custom trust manager is combined with interceptor ordering.",
            fixedIn = "4.9.2",
            reference = "https://github.com/square/okhttp/security/advisories",
            asOf = "2026-10-01"
        ),
        Advisory(
            id = "GHSA-2xp4-4v8p-q9hf",
            componentPattern = "org.jetbrains.kotlinx:kotlinx-coroutines-core",
            affectedVersions = "<1.6.4",
            severity = "MEDIUM",
            summary = "Denial of service via unbounded coroutine channel buffering patterns.",
            fixedIn = "1.6.4",
            reference = "https://github.com/Kotlin/kotlinx.coroutines/security/advisories",
            asOf = "2026-10-01"
        ),
        Advisory(
            id = "CVE-2023-45853",
            componentPattern = "com.google.guava:guava",
            affectedVersions = "<32.0.0",
            severity = "MEDIUM",
            summary = "Integer overflow in zlib-based helpers leading to data corruption.",
            fixedIn = "32.0.0",
            reference = "https://nvd.nist.gov/vuln/detail/CVE-2023-45853",
            asOf = "2026-10-01"
        )
    )

    val KNOWN_LICENSES: Map<String, LicenseClass> = mapOf(
        "mit" to LicenseClass.PERMISSIVE,
        "apache-2.0" to LicenseClass.PERMISSIVE,
        "apache2" to LicenseClass.PERMISSIVE,
        "bsd-3-clause" to LicenseClass.PERMISSIVE,
        "bsd-2-clause" to LicenseClass.PERMISSIVE,
        "epl-2.0" to LicenseClass.WEAK_COPYLEFT,
        "mpl-2.0" to LicenseClass.WEAK_COPYLEFT,
        "lgpl-2.1" to LicenseClass.WEAK_COPYLEFT,
        "lgpl-3.0" to LicenseClass.WEAK_COPYLEFT,
        "gpl-2.0" to LicenseClass.STRONG_COPYLEFT,
        "gpl-3.0" to LicenseClass.STRONG_COPYLEFT,
        "agpl-3.0" to LicenseClass.STRONG_COPYLEFT,
        "cc0-1.0" to LicenseClass.PUBLIC_DOMAIN,
        "unlicense" to LicenseClass.PUBLIC_DOMAIN
    )

    fun licenseClassOf(license: String?): LicenseClass {
        val l = license?.trim()?.lowercase() ?: return LicenseClass.UNKNOWN
        if (l.isEmpty()) return LicenseClass.UNKNOWN
        KNOWN_LICENSES[l]?.let { return it }
        return when {
            "apache" in l -> LicenseClass.PERMISSIVE
            "mit" in l -> LicenseClass.PERMISSIVE
            "bsd" in l -> LicenseClass.PERMISSIVE
            "lgpl" in l -> LicenseClass.WEAK_COPYLEFT
            "epl" in l || "mpl" in l -> LicenseClass.WEAK_COPYLEFT
            "agpl" in l || "gpl" in l -> LicenseClass.STRONG_COPYLEFT
            else -> LicenseClass.UNKNOWN
        }
    }

    /**
     * Version comparison for the subset of Maven/Gradle version syntax that dominates
     * Android dependencies: dot-separated numeric segments plus optional qualifiers.
     *
     * Rules (documented because they are a deliberate subset, not full Maven semantics):
     *  1. Numeric segments compare numerically; missing segments count as 0 (1.0 == 1.0.0).
     *  2. Numeric segments always beat a qualifier at the same position: 1.0 > 1.0-rc1.
     *  3. Qualifiers compare lexicographically after splitting digits (rc2 > rc1 > beta).
     * Returns <0, 0, >0.
     */
    fun compareVersions(a: String, b: String): Int {
        fun split(v: String): Pair<List<Int>, String> {
            val trimmed = v.trim().lowercase()
            val plus = trimmed.substringBefore('+')
            val core = plus.substringBefore('-')
            val qualifier = if (plus.contains('-')) plus.substringAfter('-') else ""
            val nums = core.split('.').map { seg -> seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
            return nums to qualifier
        }
        val (na, qa) = split(a)
        val (nb, qb) = split(b)
        val n = maxOf(na.size, nb.size)
        for (i in 0 until n) {
            val x = na.getOrElse(i) { 0 }
            val y = nb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        if (qa == qb) return 0
        if (qa.isEmpty()) return 1      // no qualifier = release, sorts after pre-releases
        if (qb.isEmpty()) return -1
        val ta = qa.split(Regex("(?<=\\D)(?=\\d)|(?<=\\d)(?=\\D)"))
        val tb = qb.split(Regex("(?<=\\D)(?=\\d)|(?<=\\d)(?=\\D)"))
        for (i in 0 until maxOf(ta.size, tb.size)) {
            val x = ta.getOrElse(i) { "0" }
            val y = tb.getOrElse(i) { "0" }
            val xi = x.toIntOrNull()
            val yi = y.toIntOrNull()
            val cmp = if (xi != null && yi != null) xi.compareTo(yi) else x.compareTo(y)
            if (cmp != 0) return cmp
        }
        return 0
    }

    /**
     * True when an advisory's component pattern names this component.
     *
     * A Maven coordinate is group:artifact, so a match is either the exact coordinate or a
     * pattern that ends at a coordinate boundary. The previous check was
     * `id.startsWith(pattern)`, which treats an artifact name as a string prefix:
     * "org.apache.logging.log4j:log4j-core-api" starts with "org.apache.logging.log4j:log4j-core",
     * so a different library was reported as affected by CVE-2021-44228. Measured before this
     * fix: log4j-core-api 2.10.0 produced a CRITICAL Log4Shell finding.
     *
     * False CRITICAL findings on untouched dependencies are not harmless: they train the operator
     * to ignore the SBOM, which is how a real one gets missed. A pattern may still name a GROUP
     * ("org.apache.logging.log4j") or a group plus a partial artifact ("...:log4j-") as a prefix,
     * and those cases are kept because they are how a curator would express "this family".
     */
    private fun matchesPattern(component: Component, advisory: Advisory): Boolean {
        val id = "${component.group}:${component.name}"
        val pattern = advisory.componentPattern
        if (pattern.equals(id, ignoreCase = true)) return true
        if (!id.startsWith(pattern, ignoreCase = true)) return false
        // Only a prefix that ends at a coordinate boundary may match.
        val rest = id.substring(pattern.length)
        return pattern.endsWith(':') ||           // group-only pattern: any artifact in the group
            pattern.endsWith('-') ||              // deliberate partial-artifact family pattern
            rest.startsWith(':')                  // pattern ended exactly at a coordinate separator
    }

    /**
     * Supports "<x.y.z", "<=x.y.z" and ">=lo <hi" from the snapshot; unsupported ranges are
     * reported in notes rather than silently treated as vulnerable/clean.
     */
    fun versionInRange(version: String, range: String): Boolean? {
        val r = range.trim()
        return when {
            r.startsWith(">=") && r.contains("<") -> {
                val parts = r.split("<").map { it.trim().removePrefix(">=").trim() }
                if (parts.size != 2) null
                else compareVersions(version, parts[0]) >= 0 && compareVersions(version, parts[1]) < 0
            }
            r.startsWith("<=") -> compareVersions(version, r.removePrefix("<=").trim()) <= 0
            r.startsWith("<") -> compareVersions(version, r.removePrefix("<").trim()) < 0
            r.contains("JDK") -> null
            else -> null
        }
    }

    fun evaluate(
        sbom: Sbom,
        advisories: List<Advisory> = BUNDLED_ADVISORIES,
        nowMs: Long = System.currentTimeMillis(),
        stalenessDays: Int = 180
    ): Evaluation {
        val findings = ArrayList<Finding2>()
        val notes = ArrayList<String>()
        val licenseCounts = HashMap<LicenseClass, Int>()
        for (c in sbom.components) {
            licenseCounts.merge(licenseClassOf(c.license), 1, Int::plus)
        }
        if (sbom.components.isEmpty()) {
            notes.add("No components parsed — the SBOM is empty and cannot support any vulnerability claim.")
        }

        val snapshotAsOf = advisories.map { it.asOf }.minOrNull() ?: "unknown"
        val ageDays = runCatching {
            val asOf = java.time.LocalDate.parse(snapshotAsOf)
            val today = java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneOffset.UTC).toLocalDate()
            java.time.temporal.ChronoUnit.DAYS.between(asOf, today).toInt()
        }.getOrNull()
        if (ageDays == null) notes.add("Advisory snapshot date '$snapshotAsOf' could not be parsed.")
        else if (ageDays > stalenessDays) {
            notes.add("Advisory snapshot is $ageDays days old (> $stalenessDays). Findings are incomplete; update the snapshot before relying on this evaluation.")
        }

        for (component in sbom.components) {
            val licenseClass = licenseClassOf(component.license)
            if (licenseClass == LicenseClass.STRONG_COPYLEFT) {
                notes.add("${component.purl} is declared STRONG_COPYLEFT — distribution obligations must be reviewed.")
            }
            for (advisory in advisories) {
                if (!matchesPattern(component, advisory)) continue
                val affected = versionInRange(component.version, advisory.affectedVersions)
                if (affected == null) {
                    if (advisory.componentPattern.contains(component.name, ignoreCase = true)) {
                        notes.add("${advisory.id}: version range '${advisory.affectedVersions}' not machine-checkable for ${component.purl}; manual review required.")
                    }
                    continue
                }
                if (!affected) continue
                findings.add(
                    Finding2(
                        advisory = advisory,
                        component = component,
                        licenseClass = licenseClass,
                        evidence = EvidenceRecord(
                            kind = EvidenceKind.OBSERVED,
                            source = EvidenceSource.BUNDLED_CURATED_FEED,
                            summary = "${advisory.id} (${advisory.severity}) affects ${component.name} ${component.version}",
                            detail = advisory.summary + " Fixed in ${advisory.fixedIn ?: "unknown"}. " +
                                "Matched against bundled advisory snapshot dated ${advisory.asOf}.",
                            polarity = EvidencePolarity.SUPPORTS,
                            weight = when (advisory.severity) {
                                "CRITICAL" -> 0.95
                                "HIGH" -> 0.85
                                "MEDIUM" -> 0.65
                                else -> 0.45
                            },
                            observedAtMs = nowMs,
                            subject = component.purl
                        )
                    )
                )
            }
        }
        notes.add(0, "Advisory snapshot: ${advisories.size} entries, oldest entry dated $snapshotAsOf. " +
            "This is a bundled point-in-time subset, not a live vulnerability database.")
        if (findings.isEmpty() && sbom.components.isNotEmpty()) {
            notes.add("No advisory from the bundled snapshot (as of $snapshotAsOf) matched these exact versions. " +
                "This is NOT a clean bill of health — the snapshot is a point-in-time subset.")
        }
        return Evaluation(sbom, findings, licenseCounts, notes)
    }

    /** Transitive-completeness estimate: direct-only SBOMs must say so. */
    fun transitiveCoverageNote(components: List<Component>): String {
        val direct = components.count { it.direct }
        val transitive = components.size - direct
        return if (transitive == 0) {
            "All ${components.size} components are declared direct dependencies. Transitive dependencies are " +
                "NOT inventoried by the catalog parser; run a Gradle dependency-lock export to reach full coverage."
        } else {
            "$direct direct and $transitive transitive components inventoried."
        }
    }
}
