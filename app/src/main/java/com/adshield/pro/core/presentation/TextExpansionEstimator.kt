package com.adshield.pro.core.presentation

import java.util.Locale

/**
 * Predicts whether a translated label will still fit (R11-04, Round 11).
 *
 * German and Russian run 30-35% longer than English; Arabic and Japanese are shorter. A chip sized
 * for "Blocked" clips "Blockiert". This estimates growth so the layout decision is made before the
 * text arrives, not after a user reports a cropped label.
 */
object TextExpansionEstimator {

    /** Relative length change per language, from published software-localisation guidance. */
    private val GROWTH = mapOf(
        "en" to 0.0,
        "fil" to 0.05,
        "es" to 0.20,
        "pt" to 0.20,
        "it" to 0.20,
        "fr" to 0.25,
        "de" to 0.35,
        "ru" to 0.30,
        "pl" to 0.25,
        "ar" to -0.20,
        "ja" to -0.30,
        "ko" to -0.25,
        "zh" to -0.40,
    )

    fun growthFor(languageTag: String): Double {
        val language = languageTag.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
        return GROWTH[language] ?: 0.0
    }

    fun estimatedLength(sourceLength: Int, languageTag: String): Int {
        val base = sourceLength.coerceAtLeast(0)
        return (base * (1.0 + growthFor(languageTag))).toInt().coerceAtLeast(1)
    }

    /**
     * @param availableWidthDp width the label has, in dp
     * @param approximateCharWidthDp average glyph width for the text style at the current font scale
     */
    fun fits(sourceText: String, languageTag: String, availableWidthDp: Float, approximateCharWidthDp: Float): Boolean {
        if (approximateCharWidthDp <= 0f) return false
        val capacity = (availableWidthDp / approximateCharWidthDp).toInt()
        return estimatedLength(sourceText.length, languageTag) <= capacity
    }

    /** Layout decision for a chip: stay on one line, allow two lines, or abbreviate. */
    fun layoutFor(sourceText: String, languageTag: String, availableWidthDp: Float, charWidthDp: Float): Layout = when {
        fits(sourceText, languageTag, availableWidthDp, charWidthDp) -> Layout.SINGLE_LINE
        fits(sourceText, languageTag, availableWidthDp * 2, charWidthDp) -> Layout.TWO_LINES
        else -> Layout.ABBREVIATE
    }

    enum class Layout { SINGLE_LINE, TWO_LINES, ABBREVIATE }
}
