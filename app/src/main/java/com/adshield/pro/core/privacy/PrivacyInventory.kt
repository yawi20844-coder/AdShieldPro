package com.adshield.pro.core.privacy

/**
 * The catalogue of everything this app keeps about the user (R19-F01).
 *
 * Retention lives in one setting, backups carry configuration, the support bundle is planned by
 * FX-10 — and nothing enumerates the stores themselves. So "what does this app keep, for how long,
 * and where does it go?" has no answer that code can be held to, and a privacy screen written from
 * memory would drift from the schema the first time a table is added.
 *
 * This module is a catalogue, not a measurement: it declares each store's kind, how its retention is
 * decided, whether it travels in a backup or a bundle, and how the user removes it. It deliberately
 * reads nothing — no table, no file — because a store that counts rows to describe itself has started
 * inspecting behaviour.
 *
 * Two rules give the catalogue teeth:
 *
 *  - **Every store declares a deletion path**, and the path is an enum the clear action must handle.
 *  - **Membership is declared once**; the backup and bundle read the same table, so an export cannot
 *    silently disagree with the inventory.
 *
 * Pure and deterministic.
 */
object PrivacyInventory {

    enum class Kind { USER_DATA, DERIVED, CONFIGURATION, TECHNICAL }

    /** How long an entry lives. Session entries die with the process. */
    sealed interface Retention {
        data class Days(val fromSetting: Boolean = false) : Retention
        object UntilDeleted : Retention
        object Session : Retention
        data class Fixed(val days: Int) : Retention
    }

    enum class DeletePath {
        /** Removed by the "clear history" action. */
        CLEAR_HISTORY,

        /** Removed by "clear evidence". */
        CLEAR_EVIDENCE,

        /** Removed by deleting the rule or source. */
        PER_ITEM,

        /** Removed by clearing staged files. */
        CLEAR_STAGED,

        /** Removed on process death. */
        PROCESS_EXIT,

        /** Removed by the settings reset. */
        SETTINGS_RESET,

        /** Not user-removable; the reason is the store's own note. */
        NOT_USER_REMOVABLE
    }

    data class Store(
        val name: String,
        val kind: Kind,
        val retention: Retention,
        val inBackup: Boolean,
        /** True when the store may appear in a support bundle at all. */
        val bundleEligible: Boolean,
        val deletePath: DeletePath,
        val note: String
    )

    /** The catalogue. Adding a table without adding an entry here fails the suite (F25). */
    val STORES: List<Store> = listOf(
        Store(
            "allowed_query_log", Kind.USER_DATA, Retention.Days(fromSetting = true),
            inBackup = false, bundleEligible = false, DeletePath.CLEAR_HISTORY,
            note = "the domains you resolved, kept for the retention window you chose"
        ),
        Store(
            "blocked_query_log", Kind.USER_DATA, Retention.Days(fromSetting = true),
            inBackup = false, bundleEligible = false, DeletePath.CLEAR_HISTORY,
            note = "the domains protection stopped, kept for the same window because they explain what it did"
        ),
        Store(
            "daily_statistics", Kind.DERIVED, Retention.Days(fromSetting = true),
            inBackup = false, bundleEligible = true, DeletePath.CLEAR_HISTORY,
            note = "per-day counts computed from the log; they outlive the rows they came from"
        ),
        Store(
            "app_tallies", Kind.DERIVED, Retention.Days(fromSetting = true),
            inBackup = false, bundleEligible = false, DeletePath.CLEAR_HISTORY,
            note = "per-app counts; the most identifying aggregate the app keeps, and it never leaves the device"
        ),
        Store(
            "evidence_receipts", Kind.USER_DATA, Retention.Days(fromSetting = true),
            inBackup = false, bundleEligible = true, DeletePath.CLEAR_EVIDENCE,
            note = "hashed receipts that prove what protection did; they need a separate opt-in to leave the device"
        ),
        Store(
            "custom_rules", Kind.CONFIGURATION, Retention.UntilDeleted,
            inBackup = true, bundleEligible = false, DeletePath.PER_ITEM,
            note = "the rules you wrote; they are configuration, so they travel in a backup"
        ),
        Store("filter_sources", Kind.CONFIGURATION, Retention.UntilDeleted,
            inBackup = true, bundleEligible = false, DeletePath.PER_ITEM,
            note = "which lists are enabled and when they last updated"
        ),
        Store("settings", Kind.CONFIGURATION, Retention.UntilDeleted,
            inBackup = true, bundleEligible = false, DeletePath.SETTINGS_RESET,
            note = "your preferences and exceptions; they travel in a backup"
        ),
        Store("update_artifacts", Kind.TECHNICAL, Retention.Fixed(0),
            inBackup = false, bundleEligible = false, DeletePath.CLEAR_STAGED,
            note = "staged update files, removed when a download is cancelled or expires"
        ),
        Store("diagnostics_ring", Kind.TECHNICAL, Retention.Session,
            inBackup = false, bundleEligible = true, DeletePath.PROCESS_EXIT,
            note = "a fixed-size ring of recent event codes; counts only, no domains"
        ),
        Store("notification_history", Kind.TECHNICAL, Retention.Session,
            inBackup = false, bundleEligible = false, DeletePath.PROCESS_EXIT,
            note = "in-memory record of what was shown, used for de-duplication only"
        )
    )

    enum class WarningId { LONG_RETENTION_WITH_DETAILED_LOGGING, USER_DATA_IN_BUNDLE, NO_DELETION_PATH }

    data class Warning(val id: WarningId, val stores: List<String>, val explanation: String)

    data class Inventory(
        val entries: List<Store>,
        val retentionDays: Int,
        val warnings: List<Warning>,
        /** Counts by kind: no byte totals, because this module does not measure. */
        val countsByKind: Map<Kind, Int>
    ) {
        fun userDataStores(): List<Store> = entries.filter { it.kind == Kind.USER_DATA }

        fun storesWithoutDeletionPath(): List<Store> =
            entries.filter { it.deletePath == DeletePath.NOT_USER_REMOVABLE }

        fun describeForUser(): String {
            val user = userDataStores().size
            val total = entries.size
            val base = "This app keeps $total kind(s) of data; $user of them contain something about your " +
                "browsing and are kept for $retentionDays day(s) unless you clear them sooner."
            val caveat = if (storesWithoutDeletionPath().isEmpty()) {
                " Every store can be removed in the app."
            } else {
                " ${storesWithoutDeletionPath().size} store(s) cannot be removed in the app and say so."
            }
            val warn = if (warnings.isEmpty()) "" else " ${warnings.size} combination(s) need attention."
            return base + caveat + warn
        }
    }

    /**
     * @param retentionDays the resolved retention setting (R13 clamps it to 1..90)
     * @param includeUserDataInBundle whether the bundle policy allows user data at all
     */
    fun build(
        retentionDays: Int,
        includeUserDataInBundle: Boolean = false,
        detailedLogging: Boolean = true
    ): Inventory {
        val effectiveDays = retentionDays.coerceIn(1, 90)
        val warnings = ArrayList<Warning>()

        if (detailedLogging && effectiveDays >= 30) {
            warnings.add(
                Warning(
                    WarningId.LONG_RETENTION_WITH_DETAILED_LOGGING,
                    listOf("allowed_query_log", "blocked_query_log"),
                    "detailed logging with a $effectiveDays-day window keeps up to $effectiveDays days of query history"
                )
            )
        }
        if (includeUserDataInBundle) {
            val eligible = STORES.filter { it.bundleEligible && it.kind == Kind.USER_DATA }.map { it.name }
            if (eligible.isNotEmpty()) {
                warnings.add(
                    Warning(
                        WarningId.USER_DATA_IN_BUNDLE,
                        eligible,
                        "the bundle policy allows user data, so these stores can leave the device with your consent"
                    )
                )
            }
        }
        if (STORES.any { it.deletePath == DeletePath.NOT_USER_REMOVABLE }) {
            warnings.add(
                Warning(
                    WarningId.NO_DELETION_PATH,
                    STORES.filter { it.deletePath == DeletePath.NOT_USER_REMOVABLE }.map { it.name },
                    "a store has no in-app deletion path; it must state why"
                )
            )
        }

        return Inventory(
            entries = STORES.sortedWith(compareBy({ it.kind.ordinal }, { it.name })),
            retentionDays = effectiveDays,
            warnings = warnings.sortedBy { it.id.ordinal },
            countsByKind = Kind.entries.associateWith { kind -> STORES.count { it.kind == kind } }
        )
    }
}
