package com.adshield.pro.core.presentation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure geometry used by the futuristic canvas components.
 *
 * Compose Canvas bodies cannot run on the JVM without a graphics backend, so the *maths* lives
 * here where it can be tested. Everything the drawing code does with coordinates is produced by
 * these functions: if they are correct and the canvas code only consumes their output, the risk of
 * a NaN or an off-screen coordinate reaching the renderer is removed.
 *
 * A NaN in a DrawScope does not crash immediately on every Android version; it can produce a
 * silently blank layer, which is exactly the kind of bug that survives a screenshot review.
 */
object KitGeometry {

    data class Point(val x: Float, val y: Float) {
        val isFinitePoint: Boolean get() = x.isFinite() && y.isFinite()
    }

    /** Point on a circle. Angles in degrees, 0 = right, increasing clockwise (screen space). */
    fun onCircle(centerX: Float, centerY: Float, radius: Float, angleDegrees: Float): Point {
        val rad = angleDegrees * PI / 180.0
        return Point(
            centerX + radius * cos(rad).toFloat(),
            centerY + radius * sin(rad).toFloat()
        )
    }

    /** Radial tick marks around a rim, alternating long/short every [longEvery]. */
    fun rimTicks(
        centerX: Float,
        centerY: Float,
        radius: Float,
        count: Int,
        longLength: Float,
        shortLength: Float,
        longEvery: Int = 6
    ): List<Pair<Point, Point>> {
        if (count <= 0 || !radius.isFinite() || radius <= 0f) return emptyList()
        return (0 until count).map { i ->
            val angle = i * (360f / count)
            val isLong = longEvery > 0 && i % longEvery == 0
            val inner = radius - if (isLong) longLength else shortLength
            onCircle(centerX, centerY, radius, angle) to
                onCircle(centerX, centerY, inner.coerceAtLeast(0f), angle)
        }
    }

    /**
     * Arc sweep for a gauge. Clamped to [0, fullSweep] — never wrapped, because a wrapped gauge
     * makes "off the scale" render identically to "zero".
     */
    fun gaugeSweep(value: Float, fullSweep: Float = 270f): Float =
        (value.coerceIn(0f, 1f)) * fullSweep

    /** Endpoint of a gauge arc, or null when the value is effectively zero. */
    fun gaugeEndpoint(
        centerX: Float,
        centerY: Float,
        radius: Float,
        value: Float,
        startAngle: Float = 135f,
        fullSweep: Float = 270f
    ): Point? {
        val sweep = gaugeSweep(value, fullSweep)
        if (sweep <= 0.01f) return null
        return onCircle(centerX, centerY, radius, startAngle + sweep)
    }

    /**
     * Normalises a series to 0..1 for a sparkline.
     * Returns a list of the same length: a flat series maps to 0.5 (a visible centre line) rather
     * than dividing by zero or collapsing to the baseline.
     */
    fun normalise(points: List<Float>): List<Float> {
        if (points.isEmpty()) return emptyList()
        val finite = points.map { if (it.isFinite()) it else 0f }
        val min = finite.min()
        val max = finite.max()
        val range = max - min
        if (range <= 1e-6f) return finite.map { 0.5f }
        return finite.map { (it - min) / range }
    }

    /** Sparkline vertex for index [index] of [size] points inside a box of [width] x [height]. */
    fun sparkVertex(index: Int, size: Int, normalised: Float, width: Float, height: Float): Point {
        if (size <= 0) return Point(0f, height / 2f)
        val stepX = if (size > 1) width / (size - 1) else 0f
        val y = height - normalised.coerceIn(0f, 1f) * (height * 0.86f) - height * 0.07f
        return Point(index * stepX, y)
    }

    /** Node position on a constellation ring. Rings are 1..3 of [maxRadius]. */
    fun constellationNode(
        index: Int,
        total: Int,
        ring: Int,
        centerX: Float,
        centerY: Float,
        maxRadius: Float,
        phase: Float = 0f
    ): Point {
        if (total <= 0) return Point(centerX, centerY)
        val angleDeg = (index.toFloat() / total) * 360f + phase * 360f * 0.08f
        val radius = maxRadius * (ring.coerceIn(1, 3) / 3f)
        return onCircle(centerX, centerY, radius, angleDeg)
    }

    /** True when every sample is finite and the series is safe to render. */
    fun isRenderable(points: List<Float>): Boolean = points.all { it.isFinite() }
}
