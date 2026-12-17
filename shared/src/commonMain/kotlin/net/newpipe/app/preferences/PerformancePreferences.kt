/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.preferences

import com.russhwolf.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Preference keys, values, and defaults for the performance mode.
 */
object PerformancePreferences {
    const val KEY_MODE = "performance_mode"

    const val MODE_AUTO = "auto"
    const val MODE_FULL = "full"
    const val MODE_LITE = "lite"

    const val DEFAULT_MODE = MODE_AUTO
}

/**
 * The resolved effects and concurrency tier of the desktop build.
 */
enum class PerformanceProfile {
    /** Full glass effects and the original parallel loading. */
    FULL,

    /** Reduced effects, bounded extraction concurrency and smaller caches for low-end machines. */
    LITE
}

/**
 * The tier detected from the machine at startup when the mode is [PerformancePreferences.MODE_AUTO].
 */
expect fun detectPerformanceProfile(): PerformanceProfile

/**
 * The stored performance mode and its resolved [PerformanceProfile].
 *
 * A manual Full or Lite selection always wins over [autoDetected]. Every change persists the
 * selected mode and publishes the resolved tier to the rest of the process.
 */
class PerformanceState(
    private val settings: Settings,
    val autoDetected: PerformanceProfile = detectPerformanceProfile()
) {

    private val _mode = MutableStateFlow(
        normalize(
            settings.getString(
                PerformancePreferences.KEY_MODE,
                PerformancePreferences.DEFAULT_MODE
            )
        )
    )
    val mode: StateFlow<String> = _mode.asStateFlow()

    private val _profile = MutableStateFlow(resolve(_mode.value, autoDetected))
    val profile: StateFlow<PerformanceProfile> = _profile.asStateFlow()

    init {
        currentProfile = _profile.value
    }

    fun setMode(value: String) {
        val normalized = normalize(value)
        settings.putString(PerformancePreferences.KEY_MODE, normalized)
        _mode.value = normalized
        val resolved = resolve(normalized, autoDetected)
        _profile.value = resolved
        currentProfile = resolved
    }

    companion object {
        /**
         * The resolved profile of the running process, for services created outside Koin.
         */
        @Volatile
        var currentProfile: PerformanceProfile = PerformanceProfile.FULL
            private set

        fun normalize(mode: String): String = when (mode) {
            PerformancePreferences.MODE_FULL, PerformancePreferences.MODE_LITE -> mode
            else -> PerformancePreferences.MODE_AUTO
        }

        fun resolve(mode: String, autoDetected: PerformanceProfile): PerformanceProfile =
            when (normalize(mode)) {
                PerformancePreferences.MODE_LITE -> PerformanceProfile.LITE
                PerformancePreferences.MODE_FULL -> PerformanceProfile.FULL
                else -> autoDetected
            }
    }
}
