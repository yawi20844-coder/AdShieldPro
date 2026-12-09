package com.adshield.pro.core.eval

import java.util.Locale

/**
 * Picks which maintenance steps fit in the time a background run actually gets (R8-04, Round 8).
 *
 * The worker ran every step regardless of how long it took, so on a slow device it could run for
 * minutes while the user wondered why the phone was busy. Steps now have a cost, a benefit and a
 * cap, and the ones that fit the budget run first.
 */
object IdleMaintenancePlan {

    enum class Step(val costSeconds: Int, val benefit: Int) {
        TRIM_DNS_CACHE(costSeconds = 1, benefit = 3),
        RETENTION_SWEEP(costSeconds = 2, benefit = 4),
        SAFE_JUNK_CLEAN(costSeconds = 8, benefit = 8),
        RAM_TRIM(costSeconds = 3, benefit = 4),
        FILTER_SYNC(costSeconds = 20, benefit = 6),
    }

    data class Entry(val step: Step, val withinBudget: Boolean)

    data class Plan(val entries: List<Entry>, val budgetSeconds: Int, val usedSeconds: Int, val deferred: List<Step>) {
        val stepsToRun: List<Step> get() = entries.filter { it.withinBudget }.map { it.step }
        val explanation: String
            get() = if (deferred.isEmpty()) {
                String.format(Locale.ROOT, "All %d maintenance steps fit in %ds.", stepsToRun.size, budgetSeconds)
            } else {
                String.format(
                    Locale.ROOT,
                    "Ran %d step(s) in %ds; deferred %s.",
                    stepsToRun.size,
                    usedSeconds,
                    deferred.joinToString(", ") { it.name.lowercase().replace('_', ' ') },
                )
            }
    }

    /** Default budget for one background maintenance run, in seconds. */
    const val DEFAULT_BUDGET_SECONDS = 60

    fun plan(budgetSeconds: Int = DEFAULT_BUDGET_SECONDS, steps: List<Step> = Step.entries): Plan {
        val budget = budgetSeconds.coerceAtLeast(0)
        var used = 0
        val entries = ArrayList<Entry>(steps.size)
        val deferred = ArrayList<Step>()
        // Best benefit per second first; ties keep their declaration order (stable sort).
        val ordered = steps.sortedByDescending { step ->
            step.benefit.toDouble() / step.costSeconds.toDouble()
        }
        for (step in ordered) {
            val fits = used + step.costSeconds <= budget
            entries += Entry(step, fits)
            if (fits) used += step.costSeconds else deferred += step
        }
        return Plan(entries, budget, used, deferred)
    }
}
