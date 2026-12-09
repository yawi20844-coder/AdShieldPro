package com.adshield.pro.core.scope

/**
 * Decides which apps the DNS tunnel covers, and what happened to everything the user asked for
 * (R15-F01).
 *
 * Today the only per-app control is an exclusion list that is never checked against the device,
 * carried straight into `addDisallowedApplication`. Three things follow from that, all of them
 * invisible to the user:
 *
 *  - There is no way to protect *only* chosen apps; `addAllowedApplication` is never called.
 *  - Packages from an old phone accumulate forever, because nothing ever compares the list with what
 *    is installed.
 *  - A list that excludes everything still reports protection as "on", because nothing counts
 *    coverage.
 *
 * This planner is the single place where those questions are answered. It produces **exactly one**
 * directive set — disallowed apps for [Mode.EXCLUDE_ONLY], allowed apps for [Mode.INCLUDE_ONLY] — and
 * a refusal when the requested scope would protect nothing the user asked for. The app's own package
 * is always pinned into the set, because its upstream resolution must never enter its own tunnel.
 *
 * Pure and deterministic; the installed set is an input, so every case is testable on the JVM.
 */
object AppScopePlan {

    enum class Mode { EXCLUDE_ONLY, INCLUDE_ONLY }

    /** Kept in step with the settings validator's bound; unifying them is R15-F40. */
    const val MAX_PACKAGES = 2_000

    /**
     * Packages whose exclusion is more likely to break the device than to help the user. Deliberately
     * short and explicit: a heuristic over package names would be wrong in both directions.
     */
    val DEFAULT_PROTECTED_SYSTEM_PACKAGES: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.providers.settings",
        "com.google.android.gms"
    )

    data class Request(
        val mode: Mode,
        val ownPackage: String,
        val configuredPackages: Set<String> = emptySet(),
        val installedPackages: Set<String> = emptySet(),
        val protectedSystemPackages: Set<String> = DEFAULT_PROTECTED_SYSTEM_PACKAGES,
        val maxPackages: Int = MAX_PACKAGES
    ) {
        init {
            require(ownPackage.isNotBlank()) { "ownPackage must not be blank" }
            require(maxPackages > 0) { "maxPackages must be positive" }
        }
    }

    enum class DropReason {
        /** Configured but not present on this device. */
        NOT_INSTALLED,

        /** A system package that must not be excluded. */
        SYSTEM_PROTECTED,

        /** Beyond the configured bound; dropped in a stable order. */
        OVER_LIMIT,

        /** Not a package name at all. */
        INVALID_NAME,

        /** The app itself; always included, so a configured entry adds nothing. */
        OWN_PACKAGE
    }

    data class Dropped(val packageName: String, val reason: DropReason, val explanation: String)

    sealed interface Result {
        data class Plan(
            val mode: Mode,
            /** Non-empty only in [Mode.INCLUDE_ONLY]; own package first. */
            val allowed: List<String>,
            /** Non-empty only in [Mode.EXCLUDE_ONLY]; own package first. */
            val excluded: List<String>,
            val dropped: List<Dropped>,
            val installedCount: Int,
            /** How many installed apps the tunnel actually covers. */
            val filteredCount: Int,
            /** True when protection runs but no installed app is filtered. */
            val coversNothing: Boolean,
            val notes: List<String>
        ) : Result

        data class Refused(val reason: String, val dropped: List<Dropped>) : Result
    }

    fun plan(request: Request): Result {
        val installed = request.installedPackages.mapNotNull { canonical(it) }.toSet()
        val protected = request.protectedSystemPackages.mapNotNull { canonical(it) }.toSet()
        val own = canonical(request.ownPackage)
            ?: return Result.Refused("the app's own package name is not valid, so the tunnel cannot exclude itself", emptyList())

        val dropped = ArrayList<Dropped>()
        val selected = LinkedHashSet<String>()

        request.configuredPackages.sorted().forEach { raw ->
            val name = canonical(raw)
            if (name == null) {
                dropped.add(Dropped(raw, DropReason.INVALID_NAME, "'$raw' is not a valid package name"))
                return@forEach
            }
            if (name == own) {
                dropped.add(Dropped(name, DropReason.OWN_PACKAGE, "the app is always included in the scope and needs no entry"))
                return@forEach
            }
            if (request.mode == Mode.EXCLUDE_ONLY && name in protected) {
                dropped.add(
                    Dropped(
                        name,
                        DropReason.SYSTEM_PROTECTED,
                        "this is a system package whose DNS must keep working; it is never excluded"
                    )
                )
                return@forEach
            }
            if (name !in installed) {
                dropped.add(
                    Dropped(name, DropReason.NOT_INSTALLED, "not installed on this device; the saved entry is kept but has no effect")
                )
                return@forEach
            }
            selected.add(name)
        }

        // Budget is spent on the user's choices, never on the mandatory own package.
        val ordered = selected.sorted()
        val kept = ArrayList<String>()
        ordered.forEach { name ->
            if (kept.size >= request.maxPackages) {
                dropped.add(
                    Dropped(name, DropReason.OVER_LIMIT, "the scope is limited to ${request.maxPackages} apps and this entry came after the limit")
                )
            } else {
                kept.add(name)
            }
        }

        return when (request.mode) {
            Mode.EXCLUDE_ONLY -> {
                val excluded = listOf(own) + kept
                val filtered = (installed - excluded.toSet()).size
                val coversNothing = filtered == 0
                val notes = ArrayList<String>()
                notes.add(
                    "exclusion mode: every installed app is filtered except ${kept.size} chosen one(s); " +
                        "this app is always outside the tunnel so its own lookups can reach the upstream"
                )
                if (coversNothing) {
                    notes.add("no installed app is filtered: this scope protects nothing")
                }
                if (dropped.isNotEmpty()) notes.add("${dropped.size} saved entr(y/ies) had no effect; each is listed with its reason")
                Result.Plan(
                    mode = request.mode,
                    allowed = emptyList(),
                    excluded = excluded,
                    dropped = dropped.sortedWith(compareBy({ it.packageName }, { it.reason.ordinal })),
                    installedCount = installed.size,
                    filteredCount = filtered,
                    coversNothing = coversNothing,
                    notes = notes
                )
            }

            Mode.INCLUDE_ONLY -> {
                if (kept.isEmpty()) {
                    val reason = if (installed.isEmpty()) {
                        "no apps were found on this device, so an allow-list would protect nothing"
                    } else {
                        "no installed app was selected, so an allow-list would carry no traffic and protect nothing"
                    }
                    return Result.Refused(reason, dropped.sortedBy { it.packageName })
                }
                val allowed = listOf(own) + kept
                Result.Plan(
                    mode = request.mode,
                    allowed = allowed,
                    excluded = emptyList(),
                    dropped = dropped.sortedWith(compareBy({ it.packageName }, { it.reason.ordinal })),
                    installedCount = installed.size,
                    filteredCount = kept.size,
                    coversNothing = kept.isEmpty(),
                    notes = listOf(
                        "inclusion mode: only ${kept.size} chosen app(s) are filtered; this app is always inside the " +
                            "tunnel so its own DNS is filtered too, which is safe",
                        "apps that are not selected use the network's own resolver, unfiltered by this app"
                    )
                )
            }
        }
    }

    /** Lowercase, trimmed, and validated against the same shape the settings validator accepts. */
    fun canonical(raw: String): String? {
        val trimmed = raw.trim().lowercase()
        if (trimmed.length !in 1..255) return null
        return trimmed.takeIf { ANDROID_PACKAGE_REGEX.matches(it) }
    }

    private val ANDROID_PACKAGE_REGEX = Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*")
}
