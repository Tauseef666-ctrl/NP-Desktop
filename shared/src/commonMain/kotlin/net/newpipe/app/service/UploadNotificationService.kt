/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.newpipe.app.preferences.NotificationPreferences

/**
 * Checks the subscribed channels for new uploads while the app is running.
 *
 * The service never runs in the background: it starts with the application shell and stops with
 * the process. Checks are serialised, spaced out between channels and failures are ignored, so a
 * slow or broken channel never blocks the UI or the other channels. The first check of a channel
 * only records its current uploads, see [UploadNotificationRepository.recordUploads].
 */
class UploadNotificationService(
    private val contentRepository: ContentRepository,
    private val subscriptionRepository: SubscriptionRepository,
    private val notificationRepository: UploadNotificationRepository,
    private val preferences: NotificationPreferences
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val checkMutex = Mutex()

    private var loopJob: Job? = null
    private var rotation = 0

    private val _checking = MutableStateFlow(false)

    /** Whether a check is running right now. */
    val checking = _checking.asStateFlow()

    private val _lastCheck = MutableStateFlow<Long?>(null)

    /** When the last successful check finished, in epoch milliseconds, or `null` before the first. */
    val lastCheck = _lastCheck.asStateFlow()

    /**
     * Starts the periodic check loop. Calling this more than once has no effect.
     */
    fun start() {
        synchronized(this) {
            if (loopJob != null) return
            loopJob = scope.launch {
                while (isActive) {
                    if (preferences.enabled.value) {
                        runCheck()
                        delay(preferences.intervalMinutes.value * MINUTE_MS)
                    } else {
                        // Waiting in small steps lets an interval or enable change take effect
                        // without restarting the process.
                        delay(DISABLED_POLL_MS)
                    }
                }
            }
        }
    }

    /**
     * Runs a check right away, for example from the "check now" button.
     */
    fun checkNow() {
        scope.launch { runCheck() }
    }

    /**
     * Fetches the latest uploads of the subscribed channels and records new notifications.
     *
     * Checks never run concurrently: a manual check during an automatic one is skipped.
     */
    suspend fun runCheck(): Int {
        if (!preferences.enabled.value) return 0
        if (!checkMutex.tryLock()) return 0

        _checking.value = true
        var created = 0
        try {
            val channels = subscriptionRepository.subscriptions.value
            if (channels.isEmpty()) {
                _lastCheck.value = System.currentTimeMillis()
                return 0
            }

            val batch = rotate(channels).take(MAX_CHANNELS_PER_CHECK)
            batch.forEachIndexed { index, channel ->
                if (!preferences.enabled.value) return created
                try {
                    val uploads = contentRepository.channel(channel.serviceId, channel.url).items
                    created += notificationRepository.recordUploads(channel, uploads).size
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    // A broken channel is retried on the next check; it must not hide the others.
                    Logger.w(
                        messageString = "Could not check ${channel.url} for new uploads",
                        throwable = exception
                    )
                }
                if (index < batch.lastIndex) delay(CHANNEL_SPACING_MS)
            }

            _lastCheck.value = System.currentTimeMillis()
            return created
        } finally {
            _checking.value = false
            checkMutex.unlock()
        }
    }

    /**
     * Returns the channels in a rotating order, so a large subscription list is checked across
     * several rounds instead of hammering every channel on every round.
     */
    private fun rotate(channels: List<net.newpipe.app.model.SubscribedChannel>): List<net.newpipe.app.model.SubscribedChannel> {
        if (channels.size <= MAX_CHANNELS_PER_CHECK) return channels
        val start = rotation % channels.size
        rotation = (rotation + MAX_CHANNELS_PER_CHECK) % channels.size
        return channels.drop(start) + channels.take(start)
    }

    private companion object {
        const val MINUTE_MS = 60_000L
        const val DISABLED_POLL_MS = 60_000L
        const val CHANNEL_SPACING_MS = 400L
        const val MAX_CHANNELS_PER_CHECK = 25
    }
}
