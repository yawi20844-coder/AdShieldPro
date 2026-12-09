package com.adshield.pro.core.events

import java.util.Locale

/**
 * Keeps AdShield from becoming a notification spammer (R20-14, EV-027).
 *
 * A DNS blocker can generate a lot of "alert" events: a blocked threat, a broken app, a sync
 * failure, a list that went stale. Users tolerate roughly one of these per day, not twenty. The
 * throttle coalesces related alerts into one digest, enforces a per-category minimum interval and
 * a hard daily cap, and lets genuine security events bypass the interval (but not the cap).
 *
 * Stateful but clock-injected: no timers, no threads, so the behaviour is testable and identical
 * on every device.
 */
class NotificationDigestThrottle(
    private val minIntervalMsPerCategory: Long = 6L * 60 * 60 * 1000,
    private val dailyCap: Int = 6,
    private val criticalDailyCap: Int = 3,
) {

    enum class Priority { CRITICAL, NORMAL, LOW }

    data class Event(
        val category: String,
        val priority: Priority,
        val epochMs: Long,
        val epochDay: Long,
    )

    enum class Decision { SEND, COALESCE, DROP }

    data class Outcome(
        val decision: Decision,
        val reason: String,
        /** Events this decision should be merged with, when [decision] is COALESCE. */
        val coalescedWith: Int,
    )

    private var day: Long = Long.MIN_VALUE
    private var sentToday = 0
    private var criticalToday = 0
    private val lastSentByCategory = HashMap<String, Long>()
    private val pendingByCategory = HashMap<String, MutableList<Event>>()

    fun offer(event: Event): Outcome {
        rollDay(event.epochDay)

        if (event.priority != Priority.CRITICAL && sentToday >= dailyCap) {
            pendingByCategory.getOrPut(category(event)) { ArrayList() }.add(event)
            return Outcome(Decision.DROP, "Daily notification limit of $dailyCap reached; adding to the digest.", 0)
        }
        if (event.priority == Priority.CRITICAL && criticalToday >= criticalDailyCap) {
            pendingByCategory.getOrPut(category(event)) { ArrayList() }.add(event)
            return Outcome(Decision.DROP, "Critical alert limit of $criticalDailyCap reached for today.", 0)
        }

        val category = category(event)
        val last = lastSentByCategory[category]
        if (event.priority != Priority.CRITICAL && last != null && event.epochMs - last < minIntervalMsPerCategory) {
            val pending = pendingByCategory.getOrPut(category) { ArrayList() }
            pending.add(event)
            val minutes = ((minIntervalMsPerCategory - (event.epochMs - last)) / 60_000).coerceAtLeast(1)
            return Outcome(
                Decision.COALESCE,
                "Similar alert sent recently; holding ${pending.size} for a digest in about $minutes min.",
                pending.size,
            )
        }

        lastSentByCategory[category] = event.epochMs
        sentToday += 1
        if (event.priority == Priority.CRITICAL) criticalToday += 1
        return Outcome(
            Decision.SEND,
            if (event.priority == Priority.CRITICAL) "Critical alert delivered." else "Alert delivered.",
            0,
        )
    }

    /** Events held back since the last send, grouped by category, ready for one digest. */
    fun pendingDigest(): Map<String, Int> = pendingByCategory
        .filterValues { it.isNotEmpty() }
        .mapValues { it.value.size }

    fun clearPending(): List<Event> {
        val all = pendingByCategory.values.flatten()
        pendingByCategory.clear()
        return all
    }

    fun reset() {
        day = Long.MIN_VALUE
        sentToday = 0
        criticalToday = 0
        lastSentByCategory.clear()
        pendingByCategory.clear()
    }

    fun sentTodayCount(): Int = sentToday

    private fun rollDay(epochDay: Long) {
        if (epochDay == day) return
        day = epochDay
        sentToday = 0
        criticalToday = 0
        // Category intervals survive the day roll on purpose: a 23:55 alert still suppresses 00:05.
    }

    private fun category(event: Event): String = event.category.trim().lowercase(Locale.ROOT).ifEmpty { "general" }
}
