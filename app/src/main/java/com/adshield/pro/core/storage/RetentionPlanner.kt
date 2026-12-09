package com.adshield.pro.core.storage

import kotlin.math.ceil

/**
 * Plans what to delete when storage must shrink (R09-F02).
 *
 * The app's only retention control today is age: `enforceLogRetentionPolicy()` deletes rows older
 * than the user's day setting. That is not enough, for two reasons that pull in opposite directions.
 *
 *  - **Age cannot bound space.** A device with heavy traffic can exceed any sane cap long before the
 *    cutoff arrives, and the only response available today is to let it grow.
 *  - **Age deletes the most valuable rows first.** A blocked, security-relevant query is treated
 *    exactly like a routine allowed one, so the history that explains what the product *did* expires
 *    as fast as the history that merely records browsing.
 *
 * This planner separates the two decisions. A row is deleted because it is **old** (the user's
 * choice) or because storage must **shrink** (a cap), and shrinking has an order and a floor:
 *
 *  1. Non-protected classes yield first, in a fixed priority order (artefacts and temp before
 *     statistics, allowed-query rows before per-app tallies).
 *  2. Protected classes (blocked/security-relevant rows, open findings) are **never** deleted below
 *     their floor, whatever the pressure.
 *  3. If the cap cannot be met without crossing a floor, the plan says so — [Plan.capSatisfied] is
 *     false and the shortfall is reported. It does not quietly delete protected history to hit a
 *     number, and it does not pretend the device is fine.
 *
 * Every deletion carries a reason, because a user whose history is shorter than expected deserves an
 * explanation rather than silence.
 *
 * Pure and deterministic: callers pass measured usage; no clocks, no I/O, no Android.
 */
object RetentionPlanner {

    /** Order in which classes are allowed to shrink. Earlier yields first. */
    enum class StoreClass(val canShrink: Boolean) {
        /** Downloads staged for an update. Cheapest thing to lose. */
        UPDATE_ARTIFACT(true),

        /** Staging leftovers. */
        TEMP(true),

        /** Rows for allowed (not blocked) queries: the least valuable history. */
        ALLOWED_LOG(true),

        /** Per-app daily tallies. */
        PER_APP_TALLY(true),

        /** Findings that are already closed. */
        EVIDENCE_CLOSED(true),

        /** Rows for blocked or security-relevant queries: they explain what protection did. */
        BLOCKED_LOG(false),

        /** Findings still open: deleting their evidence would make a live claim unexplainable. */
        EVIDENCE_OPEN(false)
    }

    data class Usage(
        val storeClass: StoreClass,
        val rows: Long,
        val bytes: Long
    ) {
        init {
            require(rows >= 0L) { "rows must not be negative" }
            require(bytes >= 0L) { "bytes must not be negative" }
        }

        /** Bytes per row, or null when no rows exist. */
        val bytesPerRow: Double? get() = if (rows <= 0L) null else bytes.toDouble() / rows
    }

    data class Policy(
        /** Total cap for everything the planner manages. Must be positive. */
        val totalByteCap: Long,
        /** Space that must remain free on the device; subtracted from the cap. */
        val reserveBytes: Long = 0L,
        /** Rows older than this are deleted for age, regardless of size. */
        val ageCutoffMs: Long,
        /** Optional per-class caps applied before the total cap. */
        val perClassByteCaps: Map<StoreClass, Long> = emptyMap(),
        /** Minimum rows kept for a protected class, even under total-cap pressure. */
        val protectedFloors: Map<StoreClass, Long> = emptyMap()
    ) {
        init {
            require(totalByteCap > 0L) { "totalByteCap must be positive" }
            require(reserveBytes >= 0L) { "reserveBytes must not be negative" }
            require(ageCutoffMs >= 0L) { "ageCutoffMs must not be negative" }
        }

        /** Effective cap after the device reserve is honoured. */
        val effectiveByteCap: Long get() = (totalByteCap - reserveBytes).coerceAtLeast(0L)
    }

    data class Deletion(
        val storeClass: StoreClass,
        /** Rows the planner recommends deleting; may be less than available. */
        val rows: Long,
        /** Estimated bytes reclaimed. */
        val bytes: Long,
        val reason: Reason,
        val explanation: String
    ) {
        enum class Reason { AGE, CLASS_CAP, TOTAL_CAP, FLOOR_EXCEEDED }
    }

    data class Plan(
        val deletions: List<Deletion>,
        val bytesBefore: Long,
        val bytesAfter: Long,
        /** True when the effective cap is met after applying the plan. */
        val capSatisfied: Boolean,
        /** Bytes that would still exceed the cap because protected floors were respected. */
        val shortfallBytes: Long,
        val notes: List<String>
    ) {
        fun bytesReclaimed(): Long = deletions.sumOf { it.bytes }
        fun rowsDeleted(): Long = deletions.sumOf { it.rows }
        val isEmpty: Boolean get() = deletions.isEmpty()
    }

    /**
     * @param usage measured usage per class (missing classes are treated as empty)
     * @param policy caps, reserve and age cutoff
     * @param ageEligibleRows rows older than the cutoff, per class. The planner cannot see row ages,
     *        so the caller supplies what the age query would delete. Must not exceed the class's
     *        total rows.
     */
    fun plan(
        usage: List<Usage>,
        policy: Policy,
        ageEligibleRows: Map<StoreClass, Long> = emptyMap()
    ): Plan {
        val byClass = StoreClass.entries.associateWith { storeClass ->
            val found = usage.firstOrNull { it.storeClass == storeClass }
            found ?: Usage(storeClass, 0L, 0L)
        }.toMutableMap()

        val deletions = ArrayList<Deletion>()
        val notes = ArrayList<String>()

        // --- 1. Age pass. Applies to every class: the user asked for it, and it is not a size
        //        decision. Protected classes are included here on purpose: age is the user's
        //        retention choice, whereas the floor protects them from *size* pressure.
        for (storeClass in StoreClass.entries) {
            val state = byClass.getValue(storeClass)
            val eligible = (ageEligibleRows[storeClass] ?: 0L).coerceIn(0L, state.rows)
            if (eligible <= 0L) continue
            val bytes = bytesFor(state, eligible)
            deletions.add(
                Deletion(
                    storeClass = storeClass,
                    rows = eligible,
                    bytes = bytes,
                    reason = Deletion.Reason.AGE,
                    explanation = "${state.storeClass.name.lowercase()} rows older than the retention window"
                )
            )
            byClass[storeClass] = state.copy(rows = state.rows - eligible, bytes = state.bytes - bytes)
        }

        // --- 2. Per-class caps (non-protected classes only).
        for (storeClass in StoreClass.entries) {
            if (!storeClass.canShrink) continue
            val cap = policy.perClassByteCaps[storeClass] ?: continue
            val state = byClass.getValue(storeClass)
            if (state.bytes <= cap) continue
            val excess = state.bytes - cap
            val rows = rowsFor(state, excess)
            if (rows <= 0L) continue
            val bytes = bytesFor(state, rows)
            deletions.add(
                Deletion(
                    storeClass = storeClass,
                    rows = rows,
                    bytes = bytes,
                    reason = Deletion.Reason.CLASS_CAP,
                    explanation = "${storeClass.name.lowercase()} exceeded its class cap of $cap bytes"
                )
            )
            byClass[storeClass] = state.copy(rows = state.rows - rows, bytes = state.bytes - bytes)
        }

        // --- 3. Total cap pass, in priority order.
        val bytesBefore = usage.sumOf { it.bytes }
        var currentBytes = byClass.values.sumOf { it.bytes }
        for (storeClass in StoreClass.entries.sortedBy { shrinkOrder(it) }) {
            if (currentBytes <= policy.effectiveByteCap) break
            if (!storeClass.canShrink) continue
            val state = byClass.getValue(storeClass)
            if (state.bytes <= 0L) continue
            val need = currentBytes - policy.effectiveByteCap
            val reclaim = minOf(need, state.bytes)
            val rows = if (reclaim >= state.bytes) state.rows else rowsFor(state, reclaim)
            if (rows <= 0L) continue
            val bytes = bytesFor(state, rows)
            deletions.add(
                Deletion(
                    storeClass = storeClass,
                    rows = rows,
                    bytes = bytes,
                    reason = Deletion.Reason.TOTAL_CAP,
                    explanation = "${storeClass.name.lowercase()} shrank to satisfy the ${policy.effectiveByteCap}-byte cap"
                )
            )
            byClass[storeClass] = state.copy(rows = state.rows - rows, bytes = state.bytes - bytes)
            currentBytes -= bytes
        }

        // --- 4. Protected classes above their floor may yield, but never below it, and only if the
        //        cap is still unmet. This is reported explicitly.
        var shortfall = (currentBytes - policy.effectiveByteCap).coerceAtLeast(0L)
        if (shortfall > 0L) {
            for (storeClass in StoreClass.entries) {
                if (storeClass.canShrink || shortfall <= 0L) continue
                val state = byClass.getValue(storeClass)
                val floorRows = (policy.protectedFloors[storeClass] ?: 0L).coerceAtLeast(0L)
                val deletableRows = (state.rows - floorRows).coerceAtLeast(0L)
                if (deletableRows <= 0L) continue
                val reclaimableBytes = bytesFor(state, deletableRows)
                val bytes = minOf(shortfall, reclaimableBytes)
                val rows = if (bytes >= reclaimableBytes) deletableRows else rowsFor(state, bytes)
                if (rows <= 0L) continue
                val actualBytes = bytesFor(state, rows)
                deletions.add(
                    Deletion(
                        storeClass = storeClass,
                        rows = rows,
                        bytes = actualBytes,
                        reason = Deletion.Reason.FLOOR_EXCEEDED,
                        explanation = "${storeClass.name.lowercase()} shrank above its protected floor of $floorRows rows because the cap could not otherwise be met"
                    )
                )
                byClass[storeClass] = state.copy(rows = state.rows - rows, bytes = state.bytes - actualBytes)
                shortfall = (shortfall - actualBytes).coerceAtLeast(0L)
            }
        }

        val bytesAfter = byClass.values.sumOf { it.bytes }
        val capSatisfied = bytesAfter <= policy.effectiveByteCap
        if (!capSatisfied) {
            notes.add(
                "cap of ${policy.effectiveByteCap} bytes cannot be met without deleting protected " +
                    "history below its floor; ${bytesAfter - policy.effectiveByteCap} bytes remain over"
            )
        }
        if (deletions.any { it.reason == Deletion.Reason.FLOOR_EXCEEDED }) {
            notes.add("protected history was reduced toward (never below) its floor to satisfy the cap")
        }
        if (deletions.isEmpty()) notes.add("nothing to delete: usage is inside every limit")

        return Plan(
            deletions = deletions,
            bytesBefore = bytesBefore,
            bytesAfter = bytesAfter,
            capSatisfied = capSatisfied,
            shortfallBytes = (bytesAfter - policy.effectiveByteCap).coerceAtLeast(0L),
            notes = notes
        )
    }

    private fun shrinkOrder(storeClass: StoreClass): Int = when (storeClass) {
        StoreClass.UPDATE_ARTIFACT -> 0
        StoreClass.TEMP -> 1
        StoreClass.ALLOWED_LOG -> 2
        StoreClass.PER_APP_TALLY -> 3
        StoreClass.EVIDENCE_CLOSED -> 4
        StoreClass.BLOCKED_LOG -> 5
        StoreClass.EVIDENCE_OPEN -> 6
    }

    private fun bytesFor(state: Usage, rows: Long): Long {
        if (rows <= 0L || state.rows <= 0L) return 0L
        if (rows >= state.rows) return state.bytes
        val perRow = state.bytesPerRow ?: return 0L
        return (perRow * rows).toLong().coerceIn(0L, state.bytes)
    }

    private fun rowsFor(state: Usage, bytes: Long): Long {
        if (bytes <= 0L || state.rows <= 0L) return 0L
        if (bytes >= state.bytes) return state.rows
        val perRow = state.bytesPerRow ?: return 0L
        if (perRow <= 0.0) return 0L
        // Round up: deleting a partial row is impossible, and rounding down would leave the class
        // above the cap it was asked to satisfy. Overshooting by less than one row is honest.
        return ceil(bytes / perRow).toLong().coerceIn(0L, state.rows)
    }
}
