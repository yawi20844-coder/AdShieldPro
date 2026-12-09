package com.adshield.pro.core.presentation

/**
 * Stacks rows instead of squeezing them when the font is large (R10-03, Round 10).
 *
 * The telemetry strip puts three counters in a Row. At 1.5x font scale that Row clips the third
 * counter rather than wrapping, which is the classic "my phone shows it cut off" report.
 */
object FontScaleLayoutPolicy {

    enum class Arrangement { INLINE, STACKED }

    /** At or above this scale, horizontally arranged counters stop fitting. */
    const val STACK_THRESHOLD = 1.3f

    fun forCounters(fontScale: Float, count: Int): Arrangement {
        if (count <= 0) return Arrangement.INLINE
        val scale = fontScale.coerceIn(0.85f, 2.0f)
        return if (scale >= STACK_THRESHOLD) Arrangement.STACKED else Arrangement.INLINE
    }

    /** How many lines a two-line row may take before it is clipped. */
    fun labelMaxLines(fontScale: Float): Int = if (fontScale >= 1.5f) 3 else 2
}
