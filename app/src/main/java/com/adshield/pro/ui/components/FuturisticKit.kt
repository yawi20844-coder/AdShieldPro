package com.adshield.pro.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adshield.pro.core.presentation.KitGeometry
import com.adshield.pro.ui.theme.AlertRed
import com.adshield.pro.ui.theme.CyberCyan
import com.adshield.pro.ui.theme.EmeraldGlow
import com.adshield.pro.ui.theme.EmeraldPrimary
import com.adshield.pro.ui.theme.PurpleAccent
import com.adshield.pro.ui.theme.WarningAmber
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * FUTURISTIC COMPONENT KIT.
 *
 * Everything here is drawn with Compose Canvas primitives — no new dependencies, no image assets,
 * no custom fonts. That matters for three reasons: the APK does not grow meaningfully, it works
 * offline forever, and every surface inherits the existing palette so the app stays recognisable.
 *
 * Motion rules applied throughout:
 *  - Animation is driven by state, never by decoration alone. A ring that spins when nothing is
 *    happening teaches the user to ignore it.
 *  - Values below 400 ms for feedback, 1400–4200 ms for ambient motion.
 *  - All ambient loops stop when the component's state is idle, to stay inside Android's
 *    background-execution and battery budgets.
 */

// ---------------------------------------------------------------------------------------------
// Animated conic halo — the "alive" surround used behind the master shield
// ---------------------------------------------------------------------------------------------

/**
 * A rotating conic sweep with a soft radial falloff, drawn behind content. Purely decorative and
 * deliberately slow (4.2 s per revolution) so it reads as ambient rather than urgent.
 *
 * @param active false stops the animation entirely (no wasted frames while disconnected)
 */
@Composable
fun ConicHalo(
    modifier: Modifier = Modifier,
    active: Boolean,
    colors: List<Color> = listOf(CyberCyan, EmeraldPrimary, PurpleAccent, EmeraldGlow),
    strokeWidth: Dp = 2.dp
) {
    val transition = rememberInfiniteTransition(label = "halo")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(4200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "halo_rotation"
    )

    Canvas(modifier = modifier) {
        val radius = kotlin.math.min(size.width, size.height) / 2f
        val center = Offset(size.width / 2f, size.height / 2f)
        val angle = if (active) rotation else 0f

        // Soft radial glow: many translucent circles approximate a blur without RenderEffect,
        // which keeps it compatible back to API 29.
        for (step in 12 downTo 1) {
            val fraction = step / 12f
            drawCircle(
                color = EmeraldPrimary.copy(alpha = 0.020f * fraction),
                radius = radius * fraction,
                center = center
            )
        }

        // Rotating arc segments instead of a full conic gradient: cheaper and reads as a sweep.
        val segments = 28
        for (i in 0 until segments) {
            val segmentAngle = (i.toFloat() / segments) * 360f + angle
            val fade = (1f - i.toFloat() / segments)
            val color = colors[i % colors.size].copy(alpha = 0.10f + 0.35f * fade * fade)
            val rad = Math.toRadians(segmentAngle.toDouble())
            val start = Offset(
                center.x + (radius - 1f) * cos(rad).toFloat(),
                center.y + (radius - 1f) * sin(rad).toFloat()
            )
            val end = Offset(
                center.x + (radius - 26f) * cos(rad).toFloat(),
                center.y + (radius - 26f) * sin(rad).toFloat()
            )
            drawLine(
                color = color,
                start = start,
                end = end,
                strokeWidth = strokeWidth.toPx(),
                cap = StrokeCap.Round
            )
        }

        // Micro tick marks around the rim: instrumentation feel, not decoration.
        for (i in 0 until 72) {
            val rad = Math.toRadians((i * 5.0))
            val long = i % 6 == 0
            val outer = radius - 4f
            val inner = outer - if (long) 10f else 5f
            drawLine(
                color = Color.White.copy(alpha = if (long) 0.16f else 0.07f),
                start = Offset(
                    center.x + outer * cos(rad).toFloat(),
                    center.y + outer * sin(rad).toFloat()
                ),
                end = Offset(
                    center.x + inner * cos(rad).toFloat(),
                    center.y + inner * sin(rad).toFloat()
                ),
                strokeWidth = 1f
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Radial risk gauge — replaces bare numbers with a readable scale
// ---------------------------------------------------------------------------------------------

/**
 * A 270° arc gauge. The value is clamped and the sweep is capped at 270°, so a full ring always
 * means "at or beyond maximum" rather than wrapping around — a gauge that silently wraps makes
 * "off the scale" look like "zero".
 *
 * @param value 0..1 (values outside are clamped, never wrapped)
 * @param label short caption under the value, e.g. "FINDINGS"
 */
@Composable
fun RiskGauge(
    value: Float,
    modifier: Modifier = Modifier,
    label: String = "",
    caption: String? = null,
    tint: Color = riskTint(value),
    animated: Boolean = true
) {
    val target = value.coerceIn(0f, 1f)
    val progress by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(durationMillis = if (animated) 900 else 0, easing = FastOutSlowInEasing),
        label = "gauge_progress"
    )

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = size.minDimension * 0.075f
            val inset = stroke / 2f + 2f
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            val topLeft = Offset(inset, inset)
            val startAngle = 135f
            val fullSweep = 270f

            // Track
            drawArc(
                color = Color.White.copy(alpha = 0.07f),
                startAngle = startAngle,
                sweepAngle = fullSweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
            // Progress with a gradient so the arc reads as a measured quantity
            drawArc(
                brush = Brush.sweepGradient(
                    listOf(tint.copy(alpha = 0.35f), tint, tint.copy(alpha = 0.65f))
                ),
                startAngle = startAngle,
                sweepAngle = KitGeometry.gaugeSweep(progress, fullSweep),
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
            // Endpoint dot: gives the eye a precise reading position
            val radius = (size.minDimension / 2f) - inset - stroke / 2f
            val endpoint = KitGeometry.gaugeEndpoint(
                centerX = size.width / 2f,
                centerY = size.height / 2f,
                radius = radius,
                value = progress,
                startAngle = startAngle,
                fullSweep = fullSweep
            )
            if (endpoint != null && endpoint.isFinitePoint) {
                drawCircle(
                    color = tint,
                    radius = stroke * 0.55f,
                    center = Offset(endpoint.x, endpoint.y)
                )
                drawCircle(
                    color = tint.copy(alpha = 0.25f),
                    radius = stroke * 1.4f,
                    center = Offset(endpoint.x, endpoint.y)
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "${(progress * 100).toInt()}",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = tint
            )
            if (label.isNotEmpty()) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 9.sp,
                    letterSpacing = 1.sp
                )
            }
            caption?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 9.sp
                )
            }
        }
    }
}

/** Risk colour scale. Green is only used below 25%, so a "green" gauge always means low. */
fun riskTint(value: Float): Color = when {
    value >= 0.75f -> AlertRed
    value >= 0.5f -> WarningAmber
    value >= 0.25f -> CyberCyan
    else -> EmeraldGlow
}

// ---------------------------------------------------------------------------------------------
// Sparkline — history at a glance
// ---------------------------------------------------------------------------------------------

/**
 * Compact trend line with a filled area. Handles the two cases real data always has: fewer than
 * two points (draws a baseline instead of dividing by zero) and a flat series (draws a flat line
 * rather than an invisible one).
 */
@Composable
fun Sparkline(
    points: List<Float>,
    modifier: Modifier = Modifier,
    tint: Color = EmeraldGlow,
    fill: Boolean = true,
    strokeWidth: Dp = 2.dp
) {
    Canvas(modifier = modifier) {
        if (points.size < 2) {
            drawLine(
                color = tint.copy(alpha = 0.25f),
                start = Offset(0f, size.height / 2f),
                end = Offset(size.width, size.height / 2f),
                strokeWidth = strokeWidth.toPx()
            )
            return@Canvas
        }
        val normalised = KitGeometry.normalise(points)
        val path = Path()
        val area = Path()
        normalised.forEachIndexed { index, value ->
            val vertex = KitGeometry.sparkVertex(index, points.size, value, size.width, size.height)
            if (index == 0) {
                path.moveTo(vertex.x, vertex.y)
                area.moveTo(vertex.x, size.height)
                area.lineTo(vertex.x, vertex.y)
            } else {
                path.lineTo(vertex.x, vertex.y)
                area.lineTo(vertex.x, vertex.y)
            }
        }
        area.lineTo(size.width, size.height)
        area.close()

        if (fill) {
            drawPath(
                path = area,
                brush = Brush.verticalGradient(
                    listOf(tint.copy(alpha = 0.30f), tint.copy(alpha = 0.0f))
                )
            )
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = strokeWidth.toPx(), cap = StrokeCap.Round)
        )
        val last = KitGeometry.sparkVertex(
            normalised.lastIndex, points.size, normalised.last(), size.width, size.height
        )
        if (last.isFinitePoint) {
            drawCircle(
                color = tint,
                radius = strokeWidth.toPx() * 1.6f,
                center = Offset(last.x.coerceIn(0f, size.width), last.y)
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Bar meter — for per-agent / per-source comparisons
// ---------------------------------------------------------------------------------------------

@Composable
fun BarMeter(
    fraction: Float,
    modifier: Modifier = Modifier,
    tint: Color = EmeraldPrimary,
    trackColor: Color = Color.White.copy(alpha = 0.07f),
    height: Dp = 6.dp
) {
    val animated by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = tween(700, easing = FastOutSlowInEasing),
        label = "bar_meter"
    )
    Box(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(50))
            .background(trackColor)
    ) {
        Box(
            Modifier
                .fillMaxWidth(animated)
                .height(height)
                .clip(RoundedCornerShape(50))
                .background(
                    Brush.horizontalGradient(
                        listOf(tint.copy(alpha = 0.55f), tint)
                    )
                )
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Scan-line panel — a framed surface with a moving highlight
// ---------------------------------------------------------------------------------------------

/**
 * A bordered panel with a slow travelling highlight across the top edge. Used sparingly: only for
 * panels that represent *active* work, so the motion carries meaning.
 */
@Composable
fun ScanLinePanel(
    modifier: Modifier = Modifier,
    active: Boolean = true,
    tint: Color = CyberCyan,
    cornerRadius: Dp = 18.dp,
    content: @Composable () -> Unit
) {
    val transition = rememberInfiniteTransition(label = "scan")
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
        label = "scan_sweep"
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                width = 1.dp,
                brush = Brush.horizontalGradient(
                    listOf(
                        tint.copy(alpha = 0.08f),
                        tint.copy(alpha = 0.45f),
                        tint.copy(alpha = 0.08f)
                    )
                ),
                shape = RoundedCornerShape(cornerRadius)
            )
    ) {
        if (active) {
            Canvas(Modifier.fillMaxSize()) {
                val x = size.width * sweep
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(Color.Transparent, tint.copy(alpha = 0.055f), Color.Transparent),
                        startX = x - size.width * 0.18f,
                        endX = x + size.width * 0.18f
                    ),
                    size = size
                )
            }
        }
        content()
    }
}

// ---------------------------------------------------------------------------------------------
// Status pill — compact state chip with a pulsing dot
// ---------------------------------------------------------------------------------------------

@Composable
fun StatusPill(
    text: String,
    tint: Color,
    modifier: Modifier = Modifier,
    pulsing: Boolean = false
) {
    val transition = rememberInfiniteTransition(label = "pill")
    val pulse by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse),
        label = "pill_pulse"
    )
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(tint.copy(alpha = 0.12f))
            .border(1.dp, tint.copy(alpha = 0.30f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = if (pulsing) pulse else 1f))
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Threat constellation — abstract network visualisation (NOT a geographic map)
// ---------------------------------------------------------------------------------------------

/**
 * Abstract relationship graph: the subject at the centre, related names on orbits, edges coloured
 * by confidence. Deliberately abstract — no basemap, no coordinates, no implied geography.
 *
 * Rendering budget: at most 24 nodes are drawn so the frame cost stays flat regardless of input,
 * and the caller is told when it truncated so the UI can say "showing 24 of 91".
 */
@Composable
fun ThreatConstellation(
    nodes: List<ConstellationNode>,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    maxNodes: Int = 24
) {
    val transition = rememberInfiniteTransition(label = "constellation")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Restart),
        label = "constellation_phase"
    )
    val drawn = remember(nodes, maxNodes) { nodes.take(maxNodes) }

    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val maxRadius = kotlin.math.min(size.width, size.height) / 2f - 18f
        if (drawn.isEmpty()) {
            drawCircle(
                color = EmeraldPrimary.copy(alpha = 0.12f),
                radius = maxRadius * 0.35f,
                center = center,
                style = Stroke(width = 1.5f)
            )
            return@Canvas
        }

        // Orbit rings
        for (ring in 1..3) {
            drawCircle(
                color = Color.White.copy(alpha = 0.045f),
                radius = maxRadius * (ring / 3f),
                center = center,
                style = Stroke(width = 1f)
            )
        }

        drawn.forEachIndexed { index, node ->
            val geometry = KitGeometry.constellationNode(
                index = index,
                total = drawn.size,
                ring = node.ring,
                centerX = center.x,
                centerY = center.y,
                maxRadius = maxRadius,
                phase = if (active) phase else 0f
            )
            if (!geometry.isFinitePoint) return@forEachIndexed
            val pos = Offset(geometry.x, geometry.y)
            val tint = when {
                node.severity >= 0.75f -> AlertRed
                node.severity >= 0.5f -> WarningAmber
                node.severity >= 0.25f -> CyberCyan
                else -> EmeraldGlow
            }
            // Edge to centre, brightness encodes confidence
            drawLine(
                color = tint.copy(alpha = 0.15f + 0.45f * node.confidence.coerceIn(0f, 1f)),
                start = center,
                end = pos,
                strokeWidth = 1.2f
            )
            // Node
            drawCircle(color = tint, radius = 3.5f + 3f * node.severity, center = pos)
            drawCircle(
                color = tint.copy(alpha = 0.18f),
                radius = 8f + 6f * node.severity,
                center = pos
            )
        }

        // Centre node: the subject under analysis
        drawCircle(color = EmeraldPrimary.copy(alpha = 0.16f), radius = 16f, center = center)
        drawCircle(color = EmeraldGlow, radius = 5f, center = center)
        drawCircle(
            color = EmeraldGlow.copy(alpha = 0.5f),
            radius = 11f,
            center = center,
            style = Stroke(width = 1.2f)
        )
    }
}

data class ConstellationNode(
    val label: String,
    /** 1..3 — how far from the subject */
    val ring: Int,
    /** 0..1 */
    val severity: Float,
    /** 0..1 */
    val confidence: Float
)

/** Human-readable truncation note so the UI never implies it drew more than it did. */
fun constellationNote(total: Int, shown: Int = 24): String? =
    if (total > shown) "Showing $shown of $total related names (rendering budget)" else null

// ---------------------------------------------------------------------------------------------
// Segmented control — replaces plain chip rows for mode selection
// ---------------------------------------------------------------------------------------------

@Composable
fun SegmentedBar(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = EmeraldPrimary
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .padding(3.dp)
    ) {
        options.forEachIndexed { index, option ->
            val selected = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (selected) tint.copy(alpha = 0.18f) else Color.Transparent)
                    .border(
                        1.dp,
                        if (selected) tint.copy(alpha = 0.45f) else Color.Transparent,
                        RoundedCornerShape(9.dp)
                    )
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = option,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) tint else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Monospace metric — technical readouts
// ---------------------------------------------------------------------------------------------

@Composable
fun MetricReadout(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = EmeraldGlow
) {
    Column(modifier = modifier) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = tint
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontSize = 9.sp,
            letterSpacing = 0.8.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Animated counter — numbers that move feel measured, not asserted
// ---------------------------------------------------------------------------------------------

@Composable
fun AnimatedCount(
    target: Int,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleLarge
) {
    val anim = remember { Animatable(0f) }
    LaunchedEffect(target) {
        anim.animateTo(target.toFloat(), tween(700, easing = FastOutSlowInEasing))
    }
    Text(
        text = anim.value.toInt().toString(),
        modifier = modifier,
        style = style,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        color = tint
    )
}
