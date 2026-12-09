package com.adshield.pro.core.events

import com.adshield.pro.core.rules.QuietHoursPolicy
import java.util.Locale

/**
 * Decides whether an alert may interrupt the user right now (R9-02, Round 9).
 *
 * Quiet hours existed as arithmetic with nothing consulting it. This turns a severity, a quiet
 * window, a clock reading and an active focus session into one verdict, and keeps the reason so the
 * digest can explain what was held back.
 */
object AlertDeliveryPolicy {

    enum class Action { DELIVER, HOLD, SUPPRESS }

    data class Decision(val action: Action, val reason: String, val deliverAtMinuteOfDay: Int? = null) {
        val delivered: Boolean get() = action == Action.DELIVER
    }

    data class Input(
        val kind: AlertSeverityMap.Kind,
        val minuteOfDay: Int,
        val quietHoursEnabled: Boolean,
        val quietWindow: QuietHoursPolicy.Window?,
        val focusSessionActive: Boolean = false,
        val forceDeliverCritical: Boolean = true,
    )

    const val MAX_HOLD_MINUTES = 12 * 60

    fun decide(input: Input): Decision {
        val kind = input.kind
        val severity = AlertSeverityMap.severityOf(kind)
        val bypass = input.forceDeliverCritical && AlertSeverityMap.mayBypassQuietHours(kind)

        if (severity == AlertSeverityMap.Severity.CRITICAL && bypass) {
            return Decision(Action.DELIVER, "")
        }
        if (input.focusSessionActive) {
            return Decision(
                Action.HOLD,
                "A focus session is running; this alert waits until it ends.",
            )
        }
        if (input.quietHoursEnabled && input.quietWindow != null && input.quietWindow.contains(input.minuteOfDay)) {
            val deliverAt = input.quietWindow.end
            val waitMinutes = ((deliverAt - input.minuteOfDay) + QuietHoursPolicy.MINUTES_PER_DAY) % QuietHoursPolicy.MINUTES_PER_DAY
            if (waitMinutes > MAX_HOLD_MINUTES) {
                return Decision(
                    Action.SUPPRESS,
                    String.format(Locale.ROOT, "Quiet hours run for %d more minutes; this alert is added to the morning digest.", waitMinutes),
                )
            }
            return Decision(
                Action.HOLD,
                String.format(Locale.ROOT, "Quiet hours: this alert waits %d minutes.", waitMinutes),
                deliverAtMinuteOfDay = deliverAt,
            )
        }
        return Decision(Action.DELIVER, "")
    }
}
