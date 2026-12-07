package com.adshield.pro.core.dns

/**
 * Decides whether the VPN packet loop may keep running after a read.
 *
 * This exists because of a real hazard in file-descriptor loops: when the tunnel interface is
 * replaced or torn down, the descriptor under a blocked `read()` closes. Every subsequent read
 * fails **immediately**, and the old code answered every failure with `continue` while testing a
 * shared, reassigned `vpnInterface != null` field. Once the new interface was installed that check
 * was true again, so the stale loop kept looping on a dead descriptor as fast as the CPU allowed:
 * one core pinned at 100%, no progress, for as long as the process lived.
 *
 * The rule is simple and testable: a dead descriptor ends the loop, and a run of consecutive
 * failures ends the loop, so no failure mode can spin.
 */
object TunnelLoopGuard {

    /** Consecutive read failures tolerated before the loop gives up. */
    const val MAX_CONSECUTIVE_READ_ERRORS = 5

    enum class Action {
        /** Try the next packet. */
        CONTINUE,

        /** Exit the loop; this descriptor or service is finished. */
        BREAK
    }

    /**
     * @param descriptorStillValid false once the file descriptor behind the loop is closed
     * @param consecutiveErrors number of read failures since the last successful read
     * @param serviceActive false once the owning scope/job is cancelled
     */
    fun afterReadError(
        descriptorStillValid: Boolean,
        consecutiveErrors: Int,
        serviceActive: Boolean
    ): Action = when {
        !serviceActive -> Action.BREAK
        // A closed descriptor never recovers and fails instantly; continuing is a busy loop.
        !descriptorStillValid -> Action.BREAK
        consecutiveErrors >= MAX_CONSECUTIVE_READ_ERRORS -> Action.BREAK
        else -> Action.CONTINUE
    }

    /** A zero/negative read means the interface produced nothing usable; it must never spin. */
    fun afterEmptyRead(serviceActive: Boolean): Action =
        if (serviceActive) Action.CONTINUE else Action.BREAK
}
