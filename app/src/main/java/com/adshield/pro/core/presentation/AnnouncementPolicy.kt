package com.adshield.pro.core.presentation

/**
 * Decides how loudly a state change is announced (R10-06, Round 10).
 *
 * Announcing every counter change interrupts the user mid-sentence; announcing nothing leaves a
 * screen-reader user unaware that protection stopped. Protection changes are assertive, routine
 * counters are polite, and a repeated identical value is not announced at all.
 */
object AnnouncementPolicy {

    enum class Mode { NONE, POLITE, ASSERTIVE }

    enum class Event { PROTECTION_STARTED, PROTECTION_STOPPED, ERROR_RAISED, COUNTER_CHANGED, LIST_UPDATED, NAVIGATED }

    fun modeFor(event: Event): Mode = when (event) {
        Event.PROTECTION_STARTED, Event.PROTECTION_STOPPED, Event.ERROR_RAISED -> Mode.ASSERTIVE
        Event.COUNTER_CHANGED, Event.LIST_UPDATED, Event.NAVIGATED -> Mode.POLITE
    }

    /** @return the mode to use, or NONE when [newValue] equals [previousValue] */
    fun modeForValueChange(event: Event, previousValue: String?, newValue: String): Mode {
        if (previousValue == newValue) return Mode.NONE
        return modeFor(event)
    }

    fun liveRegion(mode: Mode): String = when (mode) {
        Mode.ASSERTIVE -> "assertive"
        Mode.POLITE -> "polite"
        Mode.NONE -> "none"
    }
}
