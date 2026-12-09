package com.adshield.pro.core.dns

/**
 * Collapses concurrent identical DNS lookups into one upstream query.
 *
 * [QueryDispatcher] decides whether a lookup may start; this decides whether the work is already
 * happening. Every registration receives a generation token. A late completion from an older
 * leader must never complete a newer lookup for the same name, so every waiter/publisher operation
 * is scoped to the token returned by [begin].
 *
 * Kept free of coroutines and Android types so the ordering rules are executable on the JVM.
 */
class InFlightCoalescer(
    private val maxTrackedKeys: Int = DEFAULT_MAX_TRACKED_KEYS
) {

    init {
        require(maxTrackedKeys > 0) { "maxTrackedKeys must be positive" }
    }

    sealed class Role {
        /** Perform the lookup, then call [finish] with this role's key and token. */
        data class Leader(val key: String, val token: Long) : Role()

        /** Do not perform the lookup; wait using this role's key and token. */
        data class Follower(val key: String, val token: Long) : Role()
    }

    private class Entry(val token: Long) {
        val waiters: MutableList<(ByteArray?) -> Unit> = ArrayList()
        val monitor: Any = Any()
        var completed = false
        var outcome: ByteArray? = null
    }

    private val entries = LinkedHashMap<String, Entry>()
    private var nextToken = 0L

    /** Number of lookups currently tracked, including just-completed entries. */
    fun inFlight(): Int = synchronized(this) { entries.size }

    /**
     * Registers this caller for [key]. The returned role is final for this caller.
     *
     * When [admissionToken] is supplied by QueryDispatcher, a matching completed entry remains
     * joinable for that admission generation. This closes the race where the leader has published
     * its answer but has not yet released its dispatcher slot: the next caller must receive that
     * answer, not become a new leader that does not own the slot.
     */
    fun begin(key: String, admissionToken: Long? = null): Role = synchronized(this) {
        val existing = entries[key]
        if (existing != null) {
            if (admissionToken != null && existing.token == admissionToken) {
                return Role.Follower(key, existing.token)
            }
            if (admissionToken == null && !existing.completed) {
                return Role.Follower(key, existing.token)
            }
        }

        // Bound the map before inserting: drop finished entries first, then the oldest.
        if (entries.size >= maxTrackedKeys) {
            entries.entries.removeIf { it.value.completed }
            while (entries.size >= maxTrackedKeys) {
                entries.remove(entries.keys.iterator().next())
            }
        }
        val token = admissionToken ?: ++nextToken
        if (admissionToken != null) nextToken = maxOf(nextToken, admissionToken)
        entries[key] = Entry(token)
        Role.Leader(key, token)
    }

    /**
     * Waits for the leader generation identified by [token].
     *
     * @return the shared answer bytes, or null when the leader failed, timed out, was cleared, or
     *         no longer owns this generation. A null result means the caller should run its own
     *         lookup rather than share a failure or an obsolete result.
     */
    fun await(key: String, token: Long, timeoutMs: Long, pollMs: Long = 5L): ByteArray? {
        val entry: Entry = synchronized(this) {
            entries[key]?.takeIf { it.token == token }
        } ?: return null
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
     * Publishes [answer] for exactly one leader generation and wakes its followers.
     *
     * Idempotent for the same token; a stale token cannot complete a replacement lookup. A null
     * [answer] deliberately means "the leader failed", so followers retry instead of sharing one
     * cancelled caller's failure.
     */
    fun finish(key: String, token: Long, answer: ByteArray?) {
        val callbacks: List<(ByteArray?) -> Unit>
        synchronized(this) {
            val entry = entries[key]?.takeIf { it.token == token } ?: return
            if (entry.completed) return
            entry.completed = true
            entry.outcome = answer
            callbacks = entry.waiters.toList()
            entry.waiters.clear()
            synchronized(entry.monitor) { (entry.monitor as java.lang.Object).notifyAll() }
        }
        // Never execute caller code while holding the map monitor.
        callbacks.forEach { it(answer) }
    }

    /**
     * Callback form of [await]. Returns false when the requested generation is no longer tracked.
     * The callback is invoked immediately when that generation has already finished.
     */
    fun onCompleted(key: String, token: Long, callback: (ByteArray?) -> Unit): Boolean {
        val invokeNow: ByteArray?
        synchronized(this) {
            val entry = entries[key]?.takeIf { it.token == token } ?: return false
            if (entry.completed) {
                invokeNow = entry.outcome
            } else {
                entry.waiters.add(callback)
                return true
            }
        }
        callback(invokeNow)
        return true
    }

    /** Drops all state and releases every waiter with a retryable null result. */
    fun clear() {
        val callbacks = ArrayList<(ByteArray?) -> Unit>()
        synchronized(this) {
            for (entry in entries.values) {
                synchronized(entry.monitor) {
                    entry.completed = true
                    entry.outcome = null
                    (entry.monitor as java.lang.Object).notifyAll()
                }
                callbacks.addAll(entry.waiters)
                entry.waiters.clear()
            }
            entries.clear()
        }
        callbacks.forEach { it(null) }
    }

    companion object {
        /** Far more names in flight than a phone ever needs; the ceiling only stops a flood. */
        const val DEFAULT_MAX_TRACKED_KEYS = 256

        /** Default patience for a follower. Matches the upstream UDP budget (2.5s) plus slack. */
        const val DEFAULT_AWAIT_TIMEOUT_MS = 3_000L
    }
}
