package com.adshield.pro.core.notify

/**
 * Decides whether an event should reach the user, and why not when it should not (R14-F01).
 *
 * Today three call sites create their own channels and post unconditionally. Nothing deduplicates,
 * nothing rate-limits, nothing respects a quiet period, and nothing checks whether the user has
 * blocked the channel. On a VPN that is not merely untidy: the mandatory foreground notification is
 * the only place the app can say "protection is degraded", so noise there trains the user to ignore
 * the one message that matters.
 *
 * Three rules shape every decision:
 *
 *  - **A blocked channel is final.** The decision never names a different channel as a fallback;
 *    posting elsewhere after a mute would override an explicit choice.
 *  - **Critical events win over quiet hours and rate limits, but not over the user.** They are a
 *    closed set (protection stopped, permission revoked, filtering degraded), enumerated in code.
 *  - **Nothing is dropped silently.** A suppressed event carries a reason, and rate-limited events
 *    are counted so a single summary can state how many were held back.
 *
 * Pure and deterministic; `now` and history are inputs, so midnight and window boundaries are
 * testable without waiting for them.
 */
object NotificationPolicy {

    /** Only operational events exist here; there is deliberately no promotional kind. */
    enum class Event(val critical: Boolean) {
        VPN_STARTED(false),
        VPN_STOPPED(false),
        VPN_PAUSED(false),
        VPN_RESUMED(false),
        PROTECTION_DEGRADED(true),
        VPN_PERMISSION_REVOKED(true),
        UPDATE_AVAILABLE(false),
        UPDATE_INSTALLED(false),
        UPDATE_FAILED(false),
        OPTIMIZATION_FINISHED(false),
        STORAGE_PRESSURE(false),
        HANDOVER_RETRIES_EXHAUSTED(false)
    }

    enum class Channel(val id: String) {
        VPN_STATUS("vpn_status"),
        APP_UPDATES("app_updates"),
        OPTIMIZER("optimizer"),
        ALERTS("protection_alerts")
    }

    enum class Importance { NONE, MIN, LOW, DEFAULT, HIGH }

    data class ChannelState(val channel: Channel, val importance: Importance) {
        /** Importance `NONE` is how Android reports a channel the user switched off. */
        val isBlocked: Boolean get() = importance == Importance.NONE
    }

    /** One previously delivered notification, kept in memory only. */
    data class Shown(val event: Event, val fingerprint: String, val atMs: Long, val dismissed: Boolean = false)

    /**
     * Quiet window as minutes of day. `startMinute > endMinute` means the window wraps midnight
     * (for example 22:00 → 07:00), which is the common case and the easy one to get wrong.
     */
    data class QuietHours(val startMinute: Int, val endMinute: Int) {
        init {
            require(startMinute in 0..1_440) { "startMinute must be within a day" }
            require(endMinute in 0..1_440) { "endMinute must be within a day" }
        }

        fun contains(minuteOfDay: Int): Boolean = when {
            startMinute == endMinute -> false
            startMinute < endMinute -> minuteOfDay >= startMinute && minuteOfDay < endMinute
            else -> minuteOfDay >= startMinute || minuteOfDay < endMinute
        }
    }

    data class Policy(
        val quietHours: QuietHours? = null,
        val dedupWindowMs: Long = 30 * 60_000L,
        val dismissalWindowMs: Long = 6 * 60 * 60_000L,
        val maxPerHourPerChannel: Int = 4,
        val maxPerHourCritical: Int = Int.MAX_VALUE
    ) {
        init {
            require(dedupWindowMs >= 0L) { "dedupWindowMs must not be negative" }
            require(dismissalWindowMs >= 0L) { "dismissalWindowMs must not be negative" }
            require(maxPerHourPerChannel >= 0) { "maxPerHourPerChannel must not be negative" }
            require(maxPerHourCritical >= 0) { "maxPerHourCritical must not be negative" }
        }
    }

    enum class Outcome {
        SHOW,

        /** The user switched the channel off. Never substituted with another channel. */
        SUPPRESS_CHANNEL_DISABLED,

        /** The same thing was already said inside the de-duplication window. */
        SUPPRESS_DUPLICATE,

        /** The user dismissed it recently and it is not critical. */
        SUPPRESS_DISMISSED,

        /** The channel's hourly budget is spent; counted for the summary. */
        SUPPRESS_RATE_LIMITED,

        /** Inside quiet hours; held until they end rather than dropped. */
        DEFER_UNTIL_QUIET_ENDS
    }

    data class Decision(
        val event: Event,
        val channel: Channel,
        val outcome: Outcome,
        /** Non-empty whenever something was not shown now. */
        val reason: String,
        /** When the event should be shown instead, for deferrals. */
        val resumeAtMs: Long? = null
    ) {
        val shouldShowNow: Boolean get() = outcome == Outcome.SHOW
    }

    const val MINUTES_PER_DAY = 1_440
    private const val MILLIS_PER_MINUTE = 60_000L
    private const val MILLIS_PER_HOUR = 60 * MILLIS_PER_MINUTE

    fun decide(
        event: Event,
        channelState: ChannelState,
        history: List<Shown>,
        nowMs: Long,
        policy: Policy = Policy()
    ): Decision {
        // The channel is a function of the event, so a call site cannot route an alert to a quiet
        // channel by mistake.
        val channel = channelOf(event)
        require(channelState.channel == channel) { "channel state does not describe this event's channel" }

        // 1. The user's mute is final, including for critical events.
        if (channelState.isBlocked) {
            return Decision(event, channel, Outcome.SUPPRESS_CHANNEL_DISABLED, "this notification channel is turned off")
        }

        val sameChannel = history.filter { channelOf(it.event) == channel }

        // 2. A dismissal is respected for its own window; critical events are not silenced by it.
        //    This is checked before de-duplication because the user's explicit action is the more
        //    specific explanation when both apply.
        val fingerprint = fingerprintOf(event)
        if (!event.critical) {
            val dismissed = sameChannel.firstOrNull {
                it.fingerprint == fingerprint && it.dismissed && nowMs - it.atMs < policy.dismissalWindowMs
            }
            if (dismissed != null) {
                return Decision(event, channel, Outcome.SUPPRESS_DISMISSED, "it was dismissed recently and has not changed")
            }
        }

        // 3. De-duplication: the same subject within the window, critical events included — a
        //    repeated critical notice is the fastest way to make critical notices ignorable.
        val recentDuplicate = sameChannel.firstOrNull {
            it.fingerprint == fingerprint && nowMs - it.atMs < policy.dedupWindowMs
        }
        if (recentDuplicate != null) {
            return Decision(
                event,
                channel,
                Outcome.SUPPRESS_DUPLICATE,
                "the same event was already shown ${nowMs - recentDuplicate.atMs}ms ago"
            )
        }

        // 4. Rate limit, per channel per rolling hour.
        val recentHour = sameChannel.count { nowMs - it.atMs < MILLIS_PER_HOUR }
        val limit = if (event.critical) policy.maxPerHourCritical else policy.maxPerHourPerChannel
        if (recentHour >= limit) {
            return Decision(
                event,
                channel,
                Outcome.SUPPRESS_RATE_LIMITED,
                "this channel already showed $recentHour notification(s) in the last hour (limit $limit)"
            )
        }

        // 5. Quiet hours defer rather than drop, and never hold a critical event.
        val quiet = policy.quietHours
        if (quiet != null && !event.critical) {
            val minuteOfDay = minuteOfDay(nowMs)
            if (quiet.contains(minuteOfDay)) {
                val resume = nextQuietEnd(nowMs, quiet)
                return Decision(
                    event,
                    channel,
                    Outcome.DEFER_UNTIL_QUIET_ENDS,
                    "quiet hours are active (${quiet.startMinute / 60}:00 to ${quiet.endMinute / 60}:00)",
                    resumeAtMs = resume
                )
            }
        }

        return Decision(event, channel, Outcome.SHOW, "")
    }

    /** Which channel an event belongs to; one mapping, used by the notifier and the tests. */
    fun channelOf(event: Event): Channel = when (event) {
        Event.VPN_STARTED, Event.VPN_STOPPED, Event.VPN_PAUSED, Event.VPN_RESUMED -> Channel.VPN_STATUS
        Event.PROTECTION_DEGRADED, Event.VPN_PERMISSION_REVOKED, Event.HANDOVER_RETRIES_EXHAUSTED -> Channel.ALERTS
        Event.UPDATE_AVAILABLE, Event.UPDATE_INSTALLED, Event.UPDATE_FAILED -> Channel.APP_UPDATES
        Event.OPTIMIZATION_FINISHED, Event.STORAGE_PRESSURE -> Channel.OPTIMIZER
    }

    /**
     * Stable key for de-duplication. Built from enums only, so it cannot slowly grow into a domain
     * or package-name key by accident.
     */
    fun fingerprintOf(event: Event): String = event.name

    /** Whether the current minute falls inside the quiet window; surfaced for the diagnostics screen. */
    fun isQuietNow(nowMs: Long, policy: Policy): Boolean =
        policy.quietHours?.contains(minuteOfDay(nowMs)) ?: false

    private fun minuteOfDay(nowMs: Long): Int {
        val dayMs = 24 * MILLIS_PER_HOUR
        val withinDay = Math.floorMod(nowMs, dayMs)
        return (withinDay / MILLIS_PER_MINUTE).toInt().coerceIn(0, MINUTES_PER_DAY - 1)
    }

    private fun nextQuietEnd(nowMs: Long, quiet: QuietHours): Long {
        val now = minuteOfDay(nowMs)
        val minutesUntilEnd = when {
            quiet.startMinute < quiet.endMinute -> quiet.endMinute - now
            now >= quiet.startMinute -> (MINUTES_PER_DAY - now) + quiet.endMinute
            else -> quiet.endMinute - now
        }
        return nowMs + minutesUntilEnd.coerceAtLeast(0) * MILLIS_PER_MINUTE
    }
}
