package com.adshield.pro.core.presentation

/**
 * Keeps every control big enough to hit (R10-02, Round 10).
 *
 * 48dp is the platform minimum, and a user who has raised the font scale usually needs more. Rows
 * with icon buttons at 32dp were technically usable and practically not.
 */
object TouchTargetPolicy {

    const val MIN_DP = 48
    /** Above this font scale, targets grow with it. */
    const val SCALE_THRESHOLD = 1.3f
    const val MAX_DP = 72

    fun targetDp(fontScale: Float): Int {
        val scale = fontScale.coerceIn(0.85f, 2.0f)
        if (scale <= SCALE_THRESHOLD) return MIN_DP
        return (MIN_DP * scale / SCALE_THRESHOLD).toInt().coerceIn(MIN_DP, MAX_DP)
    }

    /** Extra vertical padding for list rows, so a 2-line label is still one target. */
    fun rowPaddingDp(fontScale: Float): Int = if (fontScale > SCALE_THRESHOLD) 16 else 8

    fun meetsMinimum(dp: Int): Boolean = dp >= MIN_DP
}
