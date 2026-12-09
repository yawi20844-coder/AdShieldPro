package com.adshield.pro.core.dns

import java.util.Locale
import kotlin.math.abs

/**
 * Per-app DNS request budget (R20-01, EV-014).
 *
 * Why this exists: a misbehaving app or a resolver retry loop can emit thousands of queries per
 * second. Today the VPN answers every one of them, which burns battery and heats the radio. We
 * cannot simply *block* overflowing queries - a hard deny would look like a DNS outage and break
 * the app - so the governor only ever chooses between:
 *
 *  - [Verdict.ALLOW]    answer normally,
 *  - [Verdict.COALESCE] answer from cache/coalescer, or fail fast *for this one query* without
 *                       touching the upstream resolver,
 *  - [Verdict.SUPPRESS] drop an exact repeat flood of the same name from the same app, which the
 *                       client will retry anyway once the storm stops.
 *
 * The first query for a name is never suppressed; that keeps cold-start behaviour identical to a
 * build without this class. There is no clock and no randomness inside: callers pass `nowMs`, so
 * the same inputs always produce the same verdict and the logic is testable on the JVM.
 */
class QueryBudgetGovernor(
    /** Number of queries an app may burst before the bucket is empty. */
    private val burstPerUid: Int = 40,
    /** Sustained refill rate per app, in queries per second. */
    private val refillPerSecond: Double = 20.0,
    /** Window in which identical (app, name) repeats are counted. */
    private val repeatWindowMs: Long = 2_000L,
    /** Exact repeats allowed inside one window before the storm is suppressed. */
    private val repeatsPerWindow: Int = 3,
    /** Upper bound on tracked apps; the governor must not become a memory leak. */
    private val maxTrackedUids: Int = 512,
    /** Upper bound on tracked (app, name) repeat windows. */
    private val maxTrackedRepeats: Int = 4_096,
) {

    enum class Verdict { ALLOW, COALESCE, SUPPRESS }

    data class Decision(
        val verdict: Verdict,
        val reason: String,
        val repeatsInWindow: Int,
    )

    private class Bucket(var tokens: Double, var lastMs: Long)

    private class Repeat(var count: Int, var windowStartMs: Long)

    private val burst: Int = burstPerUid.coerceAtLeast(1)
    private val repeats: Int = repeatsPerWindow.coerceAtLeast(0)
    private val rate: Double = if (refillPerSecond.isFinite() && refillPerSecond > 0.0) refillPerSecond else 0.0

    private val buckets = LinkedHashMap<Int, Bucket>()
    private val windows = LinkedHashMap<String, Repeat>()

    /**
     * @param uid Android UID that owns the query. Use [UNATTRIBUTED_UID] when the platform gives
     *        no attribution - unattributed traffic shares one budget on purpose.
     * @param qname queried name, any case, with or without a trailing dot
     * @param nowMs monotonic milliseconds from the caller
     */
    fun admit(uid: Int, qname: String, nowMs: Long): Decision {
        val name = normalise(qname)
        val bucket = bucketFor(uid, nowMs)

        if (bucket.tokens < 1.0) {
            prune(nowMs)
            return Decision(
                Verdict.COALESCE,
                "app exceeded its DNS request budget; serving from cache or failing fast",
                0,
            )
        }
        bucket.tokens -= 1.0

        val key = "$uid|$name"
        val window = windows[key]
        val repeatCount: Int
        if (window == null || nowMs - window.windowStartMs >= repeatWindowMs || nowMs < window.windowStartMs) {
            repeatCount = 1
            putWindow(key, Repeat(1, nowMs))
        } else {
            window.count += 1
            repeatCount = window.count
        }

        prune(nowMs)

        if (repeats > 0 && repeatCount > repeats) {
            return Decision(
                Verdict.SUPPRESS,
                "identical query repeated $repeatCount times in ${repeatWindowMs} ms; storm suppressed",
                repeatCount,
            )
        }
        return Decision(Verdict.ALLOW, "within budget", repeatCount)
    }

    /** Drops all state for one app, e.g. after the VPN is reconfigured. */
    fun forget(uid: Int) {
        buckets.remove(uid)
        val prefix = "$uid|"
        windows.keys.removeAll { it.startsWith(prefix) }
    }

    fun reset() {
        buckets.clear()
        windows.clear()
    }

    /** Diagnostics for the Settings screen; never used in a decision. */
    fun trackedApps(): Int = buckets.size

    fun trackedRepeatWindows(): Int = windows.size

    private fun bucketFor(uid: Int, nowMs: Long): Bucket {
        val existing = buckets[uid]
        if (existing != null) {
            val elapsed = nowMs - existing.lastMs
            if (elapsed > 0) {
                existing.tokens = (existing.tokens + (elapsed / 1000.0) * rate).coerceAtMost(burst.toDouble())
                existing.lastMs = nowMs
            } else if (elapsed < 0) {
                // Clock went backwards (suspend/resume or a fake clock in tests): do not award tokens.
                existing.lastMs = nowMs
            }
            return existing
        }
        val fresh = Bucket(burst.toDouble(), nowMs)
        buckets[uid] = fresh
        if (buckets.size > maxTrackedUids) {
            val eldest = buckets.keys.firstOrNull { it != uid } ?: uid
            buckets.remove(eldest)
        }
        return fresh
    }

    private fun putWindow(key: String, value: Repeat) {
        windows[key] = value
        if (windows.size > maxTrackedRepeats) {
            val eldest = windows.keys.firstOrNull { it != key }
            if (eldest != null) windows.remove(eldest)
        }
    }

    private fun prune(nowMs: Long) {
        if (windows.size <= maxTrackedRepeats / 2) return
        val horizon = repeatWindowMs.coerceAtLeast(1L) * 2
        val stale = windows.entries.filter { abs(nowMs - it.value.windowStartMs) > horizon }.map { it.key }
        stale.forEach { windows.remove(it) }
    }

    private fun normalise(qname: String): String =
        qname.trim().trimEnd('.').lowercase(Locale.ROOT)

    companion object {
        /** Budget shared by every query Android could not attribute to an app. */
        const val UNATTRIBUTED_UID = -1
    }
}
