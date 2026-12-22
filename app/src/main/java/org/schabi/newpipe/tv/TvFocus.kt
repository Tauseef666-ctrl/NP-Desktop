/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.delay

/**
 * Requests focus once the target has had a frame to attach, instead of sleeping a fixed time
 * that is too short on slow TVs and wasted on fast ones.
 */
internal suspend fun FocusRequester.requestFocusWhenReady(
    attempts: Int = 8,
    canFocus: () -> Boolean = { true }
): Boolean {
    repeat(attempts) {
        withFrameNanos { }
        if (!canFocus()) return false
        if (runCatching { requestFocus() }.isSuccess) return true
        delay(16)
    }
    return false
}
