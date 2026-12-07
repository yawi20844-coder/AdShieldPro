package com.adshield.pro.core.dns

/**
 * Remembers the last preferences snapshot for a short time.
 *
 * Every DNS query needs the protection mode and resolver config, and the old code fetched them
 * with `settingsFlow.first()` **twice per query**: once in the service, once again inside
 * `recordDnsQueryEvent`. Each fetch is a DataStore read plus a full decode of every preference in
 * the app. On a device resolving 30 queries/second that is a continuous decode loop on the hot
 * path, triggered by the very traffic the app is meant to make cheaper.
 *
 * This memo makes the cost per query a single volatile read. Correctness is preserved by an
 * explicit invalidation hook: whenever settings are written, the memo is cleared, so the next query
 * sees the new mode. A short TTL is the safety net for a write that bypasses the hook - the user
 * sees at most [ttlMs] of staleness, which no setting here is sensitive to.
 *
 * Deliberately platform-free so the expiry and invalidation rules can be unit-tested.
 */
class SettingsMemo<T : Any>(
    private val ttlMs: Long = 2_000L
) {
    @Volatile
    private var cached: T? = null

    @Volatile
    private var cachedAtMs: Long = 0L

    @Volatile
    private var loads: Long = 0L

    /**
     * Returns the cached snapshot, or calls [load] when there is none valid.
     * [load] is a suspend lambda by intent: it performs I/O.
     */
    suspend fun getOrLoad(nowMs: Long, load: suspend () -> T): T {
        val existing = cached
        if (existing != null && nowMs - cachedAtMs < ttlMs && nowMs >= cachedAtMs) return existing
        val fresh = load()
        cached = fresh
        cachedAtMs = nowMs
        loads++
        return fresh
    }

    /** Must be called from every write path. Cheap and safe to over-call. */
    fun invalidate() {
        cached = null
        cachedAtMs = 0L
    }

    /** Number of times [load] actually ran; exposed so tests can prove caching works. */
    fun loadCount(): Long = loads

    fun peek(nowMs: Long): T? {
        val existing = cached ?: return null
        if (nowMs - cachedAtMs >= ttlMs || nowMs < cachedAtMs) return null
        return existing
    }
}
