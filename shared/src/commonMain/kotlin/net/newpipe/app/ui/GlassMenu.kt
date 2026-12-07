/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * A dropdown menu with the frosted glass surface used by the player and the other overlays.
 *
 * The default Material menu is an opaque box that looks pasted on top of a video. This variant
 * shares the theme-tinted translucency, the thin bright border and the soft elevation of the
 * glass panels, so the option menus (quality, audio, speed, ...) belong to the player.
 */
@Composable
fun GlassDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = RoundedCornerShape(Radius.lg),
        containerColor = Glass.color(0.82f),
        tonalElevation = 0.dp,
        shadowElevation = 18.dp,
        border = Glass.borderStroke()
    ) {
        Column(modifier = Modifier.background(Glass.shine)) {
            content()
        }
    }
}
