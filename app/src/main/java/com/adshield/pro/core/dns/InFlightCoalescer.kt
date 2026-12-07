package com.adshield.pro.core.dns

/**
 * Collapses concurrent identical DNS lookups into one upstream query.
 *
 * [QueryDispatcher] decides *whether* a lookup may start; this decides *whether the work is
 * already happening*. They are separate because the failure modes are separate: the dispatcher
 * protects against a stalled upstream, this protects against the same question being asked a dozen
 * times at once. A page load repeats every subresource name, and several apps routinely ask for
 * the same tracker name within the same second, so without this N identical queries cost N round
 * trips for one answer.
 *
 * The contract has exactly three parts:
 *
 *  - **[begin]** returns LEADER (this caller performs the lookup) or FOLLOWER (it waits for the
 *    leader's answer and must never call upstream itself).
 *  - **[await]** blocks a follower until the leader publishes, with a bounded timeout. Waiting
 *    forever is worse than a duplicate lookup, so a timeout means "go do it yourself".
 *  - **[finish]** publishes and wakes every follower. It must be called in a `finally`, it is
 *    idempotent, and a null argument means "the leader failed" - followers then retry rather than
 *    being handed an error the leader could not resolve.
 *
 * Kept free of coroutines and Android types so the ordering rules are executable on the JVM. The
 * service adapts this onto its own concurrency primitive.
 */
class InFlightCoalescer(
    private val maxTrackedKeys: Int = DEFAULT_MAX_TRACKED_KEYS
) {

    sealed class Role {
        /** Perform the lookup, then call [finish]. */
        data class Leader(val key: String) : Role()

        /** Do not perform the lookup; wait for the leader. */
        data class Follower(val key: String) : Role()
    }

    /** Published outcome of a leader's lookup. */
    private class Entry {
        /** Waiters handed a wake callback. Invoked exactly once by finish(). */
        val waiters: MutableList<(ByteArray?) -> Unit> = ArrayList()

        /**
         * Dedicated monitor. Java's wait/notifyAll live on Object, and Kotlin does not surface them
         * on an arbitrary class, so they are reached through this explicitly typed handle. Holding
         * the monitor separately also keeps the map lock (the coalescer itself) out of the wait.
         */
        val monitor: Any = Any()

        var completed = false
        var outcome: ByteArray? = null
    }

    private val entries = LinkedHashMap<String, Entry>()

    /** Number of lookups currently in flight. Diagnostics and tests. */
    fun inFlight(): Int = synchronized(this) { entries.size }

    /**
     * Registers this caller for [key]. The role is final for this caller. A FOLLOWER must call
     * [await] (or [onCompleted]) and must never resolve the query itself.
     */
    fun begin(key: String): Role = synchronized(this) {
        val existing = entries[key]
        if (existing != null && !existing.completed) return Role.Follower(key)

        // Bound the map before inserting: drop finished entries first, then the oldest.
        if (entries.size >= maxTrackedKeys) {
            entries.entries.removeIf { it.value.completed }
            while (entries.size >= maxTrackedKeys) {
                entries.remove(entries.keys.iterator().next())
            }
        }
        entries[key] = Entry()
        Role.Leader(key)
    }

    /**
     * Waits for the leader of [key] to publish.
     *
     * @return the shared answer bytes, or null when the leader failed, timed out, or never existed.
     *         A null result means the caller should run its own lookup.
     */
    fun await(key: String, timeoutMs: Long, pollMs: Long = 5L): ByteArray? {
        val entry: Entry = synchronized(this) { entries[key] } ?: return null
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(entry.monitor) {
            while (!entry.completed) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) return null
                try {
                    (entry.monitor as java.lang.Object).wait(remaining.coerceAtMost(pollMs))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
            return entry.outcome
        }
    }

    /**
     * Publishes [answer] and wakes every follower. Call from a `finally`.
     *
     * A null [answer] deliberately means "the leader failed": followers retry instead of sharing a
     * failure, because one cancelled coroutine should not fail a lookup it never attempted.
     */
    fun finish(key: String, answer: ByteArray?) {
        synchronized(this) {
            val entry = entries[key] ?: return
            if (entry.completed) return
            entry.completed = true
            entry.outcome = answer
            val waiters = entry.waiters.toList()
            entry.waiters.clear()
            synchronized(entry.monitor) { (entry.monitor as java.lang.Object).notifyAll() }
            waiters.forEach { it(answer) }
        }
    }

    /**
     * Callback form of [await], for a caller that cannot block the thread it is on.
     * Invoked immediately when the leader has already finished. Returns true when the callback was
     * registered or invoked, false when there is no tracked leader for [key].
     */
    fun onCompleted(key: String, callback: (ByteArray?) -> Unit): Boolean {
        synchronized(this) {
            val entry = entries[key] ?: return false
            if (entry.completed) {
                callback(entry.outcome)
                return true
            }
            entry.waiters.add(callback)
            return true
        }
    }

    /** Drops all state. Safe at any time: existing waiters simply see no result and retry. */
    fun clear() {
        synchronized(this) {
            val all = entries.values.toList()
            entries.clear()
            all.forEach { entry ->
                synchronized(entry.monitor) {
                    entry.completed = true
                    entry.outcome = null
                    (entry.monitor as java.lang.Object).notifyAll()
                }
                entry.waiters.forEach { it(null) }
            }
        }
    }

    companion object {
        /** Far more names in flight than a phone ever needs; the ceiling only stops a flood. */
        const val DEFAULT_MAX_TRACKED_KEYS = 256

        /** Default patience for a follower. Matches the upstream UDP budget (2.5s) plus slack. */
        const val DEFAULT_AWAIT_TIMEOUT_MS = 3_000L
    }
}
