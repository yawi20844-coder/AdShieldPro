package com.adshield.pro.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * V5 interface kit — structural upgrades for the v5 UI generation.
 *
 * The pieces here change *how content is presented* (texture, entrance, hierarchy),
 * not the palette: the app keeps its existing Material3 color scheme.
 *
 * Motion budget (mirrors FuturisticKit): entrance feedback <= 400 ms per element,
 * one-shot only — no ambient loops, so nothing here keeps running while the screen
 * is idle.
 */

/**
 * Static aurora wash behind the whole scaffold: three soft radial blobs tinted with
 * the theme's own primary/secondary/tertiary over the background color. Drawn once
 * per composition (no animation) so it costs nothing at idle, while giving every
 * transparent screen surface a sense of depth and texture.
 */
@Composable
fun AuroraBackground(modifier: Modifier = Modifier) {
    val base = MaterialTheme.colorScheme.background
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary
    // Light backgrounds need much fainter blobs or the wash turns into fog.
    val boost = if (base.luminance() < 0.5f) 1f else 0.5f

    Canvas(modifier.fillMaxSize()) {
        drawRect(color = base)

        fun blob(color: Color, alpha: Float, center: Offset, radius: Float) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = alpha * boost), Color.Transparent),
                    center = center,
                    radius = radius
                ),
                radius = radius,
                center = center
            )
        }

        blob(primary, 0.16f, Offset(size.width * 0.12f, size.height * 0.06f), size.width * 0.65f)
        blob(secondary, 0.13f, Offset(size.width * 0.94f, size.height * 0.34f), size.width * 0.55f)
        blob(tertiary, 0.12f, Offset(size.width * 0.50f, size.height * 0.97f), size.width * 0.72f)
        blob(primary, 0.08f, Offset(size.width * 0.86f, size.height * 0.82f), size.width * 0.40f)
    }
}

/**
 * Staggered entrance: fades the element in while it settles upward by 18 dp, delayed
 * by [order] * [stepMs] so a column of sections arrives as a cascade instead of a
 * single block. One-shot — replays only when the composition is recreated (e.g. the
 * tab is reopened), never while the screen sits idle.
 */
fun Modifier.v5Entrance(order: Int, stepMs: Long = 55L): Modifier = composed {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(stepMs * order.coerceAtLeast(0))
        shown = true
    }
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "v5_entrance_$order"
    )
    graphicsLayer {
        alpha = progress
        translationY = (1f - progress) * 18.dp.toPx()
    }
}

/**
 * Section header with an accent tick bar — the shared hierarchy marker of the v5 UI.
 * Subtitle is optional and renders under the title in the secondary text color.
 */
@Composable
fun V5SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    accent: Color = MaterialTheme.colorScheme.primary
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(if (subtitle == null) 22.dp else 34.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(accent, accent.copy(alpha = 0.15f))
                    )
                )
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
            }
        }
    }
}
