/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.preferences

import net.newpipe.app.di.settings.desktopSettings

private const val LOW_END_MAX_CORES = 2
private const val LOW_END_MAX_HEAP_BYTES = 1_536L * 1024 * 1024

/**
 * Auto-detects the desktop performance tier from the environment and process limits.
 */
actual fun detectPerformanceProfile(): PerformanceProfile {
    val forced = System.getenv("NP_DESKTOP_LOW_END").orEmpty().lowercase()
    val forcedLowEnd = forced == "1" || forced == "true" || forced == "yes"
    val runtime = Runtime.getRuntime()
    val lowCores = runtime.availableProcessors() <= LOW_END_MAX_CORES
    val lowHeap = runtime.maxMemory() <= LOW_END_MAX_HEAP_BYTES
    return if (forcedLowEnd || lowCores || lowHeap) {
        PerformanceProfile.LITE
    } else {
        PerformanceProfile.FULL
    }
}

/**
 * Reads the persisted performance mode once at startup, before Koin owns the settings store.
 * The result also updates [PerformanceState.currentProfile] for services created early.
 */
fun startupPerformanceProfile(): PerformanceProfile =
    PerformanceState(desktopSettings()).profile.value
