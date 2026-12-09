package com.adshield.pro.core.presentation

import kotlin.math.pow

/**
 * WCAG contrast for the app's own status colours (R10-01, Round 10).
 *
 * The Home banner paints red, amber, cyan and green on both light and dark themes. Amber on white
 * is 1.9:1 - readable to nobody, invisible to many. This computes the real ratio and picks a
 * foreground that passes, instead of trusting the palette.
 */
object ContrastCalculator {

    /** WCAG AA for normal text. */
    const val AA_NORMAL = 4.5
    /** WCAG AA for large or bold text. */
    const val AA_LARGE = 3.0

    const val WHITE = 0xFFFFFFFF.toInt()
    const val BLACK = 0xFF000000.toInt()

    fun relativeLuminance(argb: Int): Double {
        val r = channel(argb shr 16 and 0xFF)
        val g = channel(argb shr 8 and 0xFF)
        val b = channel(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun ratio(foreground: Int, background: Int): Double {
        val a = relativeLuminance(foreground)
        val b = relativeLuminance(background)
        val lighter = maxOf(a, b)
        val darker = minOf(a, b)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /**
     * Picks white or black for text drawn on [background], and reports whether either passes
     * [target] so the caller can add an outline or change the background instead of pretending.
     */
    fun readableOn(background: Int, target: Double = AA_NORMAL): Pair<Int, Boolean> {
        val onWhite = ratio(WHITE, background)
        val onBlack = ratio(BLACK, background)
        val best = if (onWhite >= onBlack) WHITE else BLACK
        return best to (maxOf(onWhite, onBlack) >= target)
    }

    /**
     * Darkens or lightens [color] toward [towardWhite] until it reaches [target] against
     * [background], or returns the closest it can get.
     */
    fun ensureRatio(color: Int, background: Int, target: Double = AA_NORMAL, towardWhite: Boolean = true): Int {
        if (ratio(color, background) >= target) return color
        var best = color
        var bestRatio = ratio(color, background)
        for (step in 1..20) {
            val candidate = blend(color, if (towardWhite) WHITE else BLACK, step / 20.0)
            val candidateRatio = ratio(candidate, background)
            if (candidateRatio > bestRatio) {
                bestRatio = candidateRatio
                best = candidate
            }
            if (candidateRatio >= target) return candidate
        }
        return best
    }

    private fun blend(from: Int, to: Int, fraction: Double): Int {
        val f = fraction.coerceIn(0.0, 1.0)
        val a = (from shr 24 and 0xFF)
        val r = (((from shr 16 and 0xFF) * (1 - f)) + ((to shr 16 and 0xFF) * f)).toInt().coerceIn(0, 255)
        val g = (((from shr 8 and 0xFF) * (1 - f)) + ((to shr 8 and 0xFF) * f)).toInt().coerceIn(0, 255)
        val b = (((from and 0xFF) * (1 - f)) + ((to and 0xFF) * f)).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun channel(value: Int): Double {
        val c = value / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
}
