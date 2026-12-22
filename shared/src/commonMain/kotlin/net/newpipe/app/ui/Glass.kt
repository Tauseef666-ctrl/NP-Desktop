/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.newpipe.app.preferences.PerformanceProfile

/**
 * The frosted glass surfaces used across the application.
 *
 * Real glass is not a flat translucent rectangle: it has a tinted body, a bright specular rim
 * where the light catches the edge, a sheen that runs down from the top, a faint diagonal
 * refraction band and a darker foot where the surface meets the background. The primitives here
 * paint those layers in a single pass, so a panel reads as a sheet of glass sitting on the
 * content instead of a coloured box.
 */
object Glass {

    /** How far the tinted body of the glass is lifted above the themed surface. */
    private const val LIFT = 0.05f

    /**
     * The translucent body colour of a glass panel; a high [alpha] is used for panels with
     * small text that must stay readable on top of scrolling content.
     */
    @Composable
    fun color(alpha: Float = 0.86f): Color {
        val surface = MaterialTheme.colorScheme.surface
        return lerp(surface, Color.White, LIFT).copy(alpha = alpha)
    }

    /**
     * A slightly stronger tint for cards that sit on the background rather than over video.
     */
    @Composable
    fun cardColor(alpha: Float = 0.9f): Color {
        val surface = MaterialTheme.colorScheme.surfaceContainerHigh
        return lerp(surface, Color.White, LIFT).copy(alpha = alpha)
    }

    /**
     * The bright rim of a glass panel.
     *
     * The gradient is vertical because the light comes from above: the top edge is almost white,
     * the sides fade into the background, and the bottom picks up a thin reflected highlight.
     */
    val rim: Brush = Brush.verticalGradient(
        0.00f to Color.White.copy(alpha = 0.46f),
        0.07f to Color.White.copy(alpha = 0.20f),
        0.45f to Color.White.copy(alpha = 0.07f),
        0.88f to Color.White.copy(alpha = 0.09f),
        1.00f to Color.White.copy(alpha = 0.20f)
    )

    /**
     * The soft shine that is painted over the upper area of a glass panel.
     */
    val shine: Brush = Brush.verticalGradient(
        0.00f to Color.White.copy(alpha = 0.10f),
        0.28f to Color.White.copy(alpha = 0.025f),
        0.55f to Color.Transparent,
        0.86f to Color.Transparent,
        1.00f to Color.Black.copy(alpha = 0.10f)
    )

    /**
     * A wide, very faint diagonal band that mimics light refracting through the glass body.
     */
    val refraction: Brush = Brush.linearGradient(
        0.00f to Color.Transparent,
        0.34f to Color.White.copy(alpha = 0.035f),
        0.52f to Color.Transparent,
        0.78f to Color.White.copy(alpha = 0.02f),
        1.00f to Color.Transparent
    )

    /**
     * The hairline of light along the top edge, created once instead of per frame.
     */
    internal val topEdge: Brush = Brush.horizontalGradient(
        listOf(
            Color.Transparent,
            Color.White.copy(alpha = 0.30f),
            Color.White.copy(alpha = 0.12f),
            Color.Transparent
        )
    )

    /**
     * The thin bright border stroke of a glass panel.
     */
    fun borderStroke(width: Dp = 1.dp): BorderStroke = BorderStroke(width, rim)

    /**
     * The thin bright border of a glass panel.
     */
    val border: Brush = rim
}

/**
 * Paints the modifier owner as a sheet of glass of the given [shape].
 *
 * The layers are drawn behind the content and clipped to the shape, so the modifier can be
 * applied to any container without adding layout nodes. [elevation] is only used for floating
 * surfaces (menus, dialogs, the player bars); cards keep it at zero so a long feed stays cheap.
 */
@Composable
fun Modifier.liquidGlass(
    shape: Shape,
    alpha: Float = 0.86f,
    elevation: Dp = 0.dp
): Modifier {
    val lite = LocalPerformanceProfile.current == PerformanceProfile.LITE
    val body = Glass.color(alpha)
    val rim = Glass.rim

    if (lite) {
        // Low-end devices get a single flat fill and solid hairline instead of layered glass.
        return this
            .clip(shape)
            .background(body)
            .border(1.dp, Color.White.copy(alpha = 0.14f), shape)
    }

    var glass = this
    if (elevation > 0.dp) {
        glass = glass.shadow(
            elevation = elevation,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = 0.55f),
            spotColor = Color.Black.copy(alpha = 0.65f)
        )
    }

    return glass
        .clip(shape)
        .drawBehind {
            drawRect(body)
            drawRect(Glass.shine)
            drawRect(Glass.refraction)
            // A hairline of light just inside the top edge; this is what makes the surface
            // look like it has thickness rather than being a painted rectangle.
            drawLine(
                brush = Glass.topEdge,
                start = Offset(size.width * 0.04f, 1.2f),
                end = Offset(size.width * 0.96f, 1.2f),
                strokeWidth = 1.2f
            )
        }
        .border(1.dp, rim, shape)
}

/**
 * Paints the modifier owner as a bordered glass card, the surface used by feed entries.
 */
@Composable
fun Modifier.glassCard(shape: Shape): Modifier = liquidGlass(shape = shape, alpha = 0.92f)

/**
 * Paints the modifier owner as a glass panel of the given [shape].
 */
@Composable
fun Modifier.glassPanel(shape: Shape, alpha: Float = 0.88f): Modifier =
    liquidGlass(shape = shape, alpha = alpha)
