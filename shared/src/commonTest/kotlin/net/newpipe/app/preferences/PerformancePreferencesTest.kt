/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.preferences

import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals

class PerformancePreferencesTest {

    @Test
    fun autoModeUsesDetectedTier() {
        val state = PerformanceState(MapSettings(), autoDetected = PerformanceProfile.LITE)
        assertEquals(PerformancePreferences.MODE_AUTO, state.mode.value)
        assertEquals(PerformanceProfile.LITE, state.profile.value)
    }

    @Test
    fun manualModeOverridesAutoAndPersists() {
        val settings = MapSettings()
        val state = PerformanceState(settings, autoDetected = PerformanceProfile.LITE)

        state.setMode(PerformancePreferences.MODE_FULL)
        assertEquals(PerformanceProfile.FULL, state.profile.value)
        assertEquals(
            PerformancePreferences.MODE_FULL,
            settings.getString(PerformancePreferences.KEY_MODE, "")
        )

        val reloaded = PerformanceState(settings, autoDetected = PerformanceProfile.LITE)
        assertEquals(PerformancePreferences.MODE_FULL, reloaded.mode.value)
        assertEquals(PerformanceProfile.FULL, reloaded.profile.value)

        reloaded.setMode(PerformancePreferences.MODE_LITE)
        assertEquals(PerformanceProfile.LITE, reloaded.profile.value)
    }

    @Test
    fun unknownModeFallsBackToAuto() {
        val state = PerformanceState(MapSettings(), autoDetected = PerformanceProfile.FULL)
        state.setMode("unknown")
        assertEquals(PerformancePreferences.MODE_AUTO, state.mode.value)
        assertEquals(PerformanceProfile.FULL, state.profile.value)
        assertEquals(
            PerformanceProfile.LITE,
            PerformanceState.resolve(PerformancePreferences.MODE_AUTO, PerformanceProfile.LITE)
        )
    }
}
