/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import android.app.ActivityManager
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import net.newpipe.app.preferences.PerformanceProfile
import net.newpipe.app.ui.LocalPerformanceProfile

internal fun isLowEndTv(context: Context): Boolean {
    val activityManager = context.getSystemService(ActivityManager::class.java)
    return activityManager?.isLowRamDevice == true ||
        (activityManager?.memoryClass ?: 512) <= 384
}

internal fun tvAutoMaxHeight(
    displayHeight: Int,
    lowEnd: Boolean,
    emulator: Boolean
): Int {
    val safeHeight = displayHeight.coerceAtLeast(720)
    val cap = if (emulator || lowEnd) 720 else 1080
    return minOf(safeHeight, cap)
}

/**
 * Focus scale animation that becomes a no-op in the TV LITE profile. Kept as a helper so every
 * TV control follows the same rule instead of each card animating its own graphics layer.
 */
@Composable
internal fun tvFocusScale(
    focused: Boolean,
    focusedScale: Float,
    durationMs: Int
): Float {
    if (LocalPerformanceProfile.current == PerformanceProfile.LITE) return 1f
    return animateFloatAsState(
        targetValue = if (focused) focusedScale else 1f,
        animationSpec = tween(durationMs),
        label = "tvFocusScale"
    ).value
}

@Composable
internal fun tvFocusColor(target: Color, durationMs: Int): Color {
    if (LocalPerformanceProfile.current == PerformanceProfile.LITE) return target
    return animateColorAsState(
        targetValue = target,
        animationSpec = tween(durationMs),
        label = "tvFocusColor"
    ).value
}

@Composable
internal fun Modifier.tvFocusLayer(scale: Float): Modifier {
    if (LocalPerformanceProfile.current == PerformanceProfile.LITE) return this
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
        transformOrigin = TransformOrigin(0.5f, 0.5f)
    }
}
