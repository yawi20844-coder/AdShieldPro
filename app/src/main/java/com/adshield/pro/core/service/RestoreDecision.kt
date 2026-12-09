package com.adshield.pro.core.service

/**
 * Decides whether protection should be restored after a reboot (R03-F36).
 *
 * `BootCompletedReceiver` starts the VPN service today. What it does not have is an explicit answer
 * to three questions that decide whether that is correct:
 *
 *  1. Was protection actually on when the device shut down — or did the user deliberately turn it
 *     off before rebooting? Starting a tunnel the user switched off is a privacy violation in the
 *     other direction: it makes the app un-controllable, which users reasonably read as malware
 *     behaviour.
 *  2. Is the recorded configuration still readable and valid in *this* build? A downgrade or a
 *     corrupted file must not be interpreted as "defaults", because the defaults might be a weaker
 *     protection mode than the user had chosen.
 *  3. When we decline to restore, should the user be told? Always, except in the one case where the
 *     user's own choice explains it. Nagging after a deliberate action trains people to ignore
 *     notifications.
 *
 * Pure by design: the receiver only *performs* the decision. Every branch below is unit-tested,
 * because this code runs on a device that has just booted, before anything else is known to work.
 */
object RestoreDecision {

    /** Version of the restore snapshot format this build understands. */
    const val SUPPORTED_VERSION = 1

    /**
     * What was persisted when protection last changed state.
     *
     * `protectionEnabled` is nullable on purpose: a missing value is "we do not know", which is not
     * the same as "off" and must never silently become "on".
     */
    data class Snapshot(
        val schemaVersion: Int,
        val protectionEnabled: Boolean?,
        /** True when the user explicitly stopped protection (pause switch), not a crash. */
        val stoppedByUser: Boolean,
        val protectionMode: String?,
        /** Protection mode names this build recognises. */
        val knownModes: Set<String>
    )

    sealed interface Outcome {
        /** Start the tunnel, using the stored configuration unchanged. */
        data class Restore(val reason: String) : Outcome

        /**
         * Do not start the tunnel.
         * @param notifyUser true when the user could not have known why, so the app must say so.
         */
        data class Skip(val reason: String, val notifyUser: Boolean) : Outcome
    }

    /**
     * @param snapshot the persisted snapshot, or null when nothing could be read
     */
    fun decide(snapshot: Snapshot?): Outcome {
        if (snapshot == null) {
            return Outcome.Skip(
                "no restore snapshot was recorded; leaving protection off rather than inventing a configuration",
                notifyUser = true
            )
        }
        if (snapshot.schemaVersion > SUPPORTED_VERSION) {
            return Outcome.Skip(
                "restore snapshot version ${snapshot.schemaVersion} is newer than this build supports " +
                    "($SUPPORTED_VERSION); leaving protection off instead of guessing",
                notifyUser = true
            )
        }
        if (snapshot.schemaVersion < 1) {
            return Outcome.Skip(
                "restore snapshot version ${snapshot.schemaVersion} is invalid; leaving protection off",
                notifyUser = true
            )
        }
        // Deliberate user choice comes before everything else: it needs no notification.
        if (snapshot.stoppedByUser) {
            return Outcome.Skip(
                "protection was stopped by the user before shutdown; not restarting it",
                notifyUser = false
            )
        }
        when (snapshot.protectionEnabled) {
            null -> return Outcome.Skip(
                "protection state was not recorded (unknown); not starting a tunnel the user did not ask for",
                notifyUser = true
            )
            false -> return Outcome.Skip(
                "protection was off before shutdown; not starting it",
                notifyUser = false
            )
            true -> Unit
        }
        val mode = snapshot.protectionMode
        if (mode.isNullOrBlank() || mode !in snapshot.knownModes) {
            return Outcome.Skip(
                "recorded protection mode '${mode ?: "none"}' is not recognised by this build; " +
                    "leaving protection off rather than falling back to a different mode",
                notifyUser = true
            )
        }
        return Outcome.Restore("restoring protection in mode $mode, as it was before shutdown")
    }
}
