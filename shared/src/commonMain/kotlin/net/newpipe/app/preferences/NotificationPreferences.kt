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
 * Persists the new-upload notification settings.
 *
 * Notifications are checked while the app runs; there is no background service, so nothing is
 * fetched while the app is closed. The interval is stored in minutes and defaults to one hour.
 */
class NotificationPreferences(
    private val settings: Settings
) {

    private val _enabled = MutableStateFlow(
        settings.getBoolean(KEY_ENABLED, DEFAULT_ENABLED)
    )

    /** Whether uploads of subscribed channels are checked at all. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _intervalMinutes = MutableStateFlow(
        settings.getInt(KEY_INTERVAL, DEFAULT_INTERVAL_MINUTES)
            .coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES)
    )

    /** The number of minutes between two automatic checks. */
    val intervalMinutes: StateFlow<Int> = _intervalMinutes.asStateFlow()

    fun setEnabled(enabled: Boolean) {
        _enabled.value = enabled
        settings.putBoolean(KEY_ENABLED, enabled)
    }

    fun setIntervalMinutes(minutes: Int) {
        val coerced = minutes.coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES)
        _intervalMinutes.value = coerced
        settings.putInt(KEY_INTERVAL, coerced)
    }

    companion object {
        const val DEFAULT_ENABLED = true
        const val DEFAULT_INTERVAL_MINUTES = 60
        const val MIN_INTERVAL_MINUTES = 15
        const val MAX_INTERVAL_MINUTES = 360

        /** The selectable intervals shown in the settings, in minutes. */
        val INTERVAL_CHOICES = listOf(15, 30, 60, 120, 240, 360)

        private const val KEY_ENABLED = "upload_notifications_enabled_v1"
        private const val KEY_INTERVAL = "upload_notifications_interval_v1"
    }
}
