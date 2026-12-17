/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.ui

import androidx.compose.runtime.staticCompositionLocalOf
import net.newpipe.app.preferences.PerformanceProfile

/**
 * The active performance profile for composables; previews and tests default to [FULL].
 */
val LocalPerformanceProfile = staticCompositionLocalOf { PerformanceProfile.FULL }
