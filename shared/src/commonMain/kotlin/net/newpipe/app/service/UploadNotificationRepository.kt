/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package net.newpipe.app.service

import co.touchlab.kermit.Logger
import com.russhwolf.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.newpipe.app.model.ContentItem
import net.newpipe.app.model.ContentType
import net.newpipe.app.model.SubscribedChannel
import net.newpipe.app.model.UploadNotification

/**
 * Stores the new-upload notifications of subscribed channels and the videos already seen.
 *
 * The repository is the deduplication point: the first successful check of a channel only records
 * its current uploads, so subscribing to a channel never floods the notification list with its
 * whole back catalogue. Later checks create one notification per upload that was not seen before.
 * Both the notifications and the seen video urls are persisted as JSON in the platform settings.
 */
class UploadNotificationRepository(
    private val settings: Settings
) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    private val _notifications = MutableStateFlow(loadNotifications())
    val notifications = _notifications.asStateFlow()

    /** The number of notifications the user has not read yet. */
    val unreadCount: Int
        get() = _notifications.value.count { !it.read }

    /** The url of every video that was already recorded, oldest first. */
    private val seenVideos = loadStringList(KEY_SEEN).toMutableList()

    /** The channels whose current uploads were already recorded without notifying. */
    private val initializedChannels = loadStringList(KEY_INITIALIZED).toMutableSet()

    /**
     * Records the latest uploads of [channel].
     *
     * The first call for a channel marks its uploads as seen without creating notifications. Any
     * later upload that is not in the seen set becomes a notification.
     *
     * @return the notifications created by this call, newest first
     */
    fun recordUploads(
        channel: SubscribedChannel,
        uploads: List<ContentItem>,
        now: Long = System.currentTimeMillis()
    ): List<UploadNotification> {
        if (channel.url.isBlank()) return emptyList()
        val allVideos = uploads
            .filter { it.type == ContentType.STREAM && it.url.isNotBlank() }
            .distinctBy { it.url }
        if (allVideos.isEmpty()) return emptyList()

        synchronized(lock) {
            val firstCheck = channel.url !in initializedChannels
            // The first check records the whole visible back catalogue silently; later checks
            // only look at the newest uploads.
            val videos = if (firstCheck) allVideos else allVideos.take(MAX_UPLOADS_PER_CHANNEL)
            val created = mutableListOf<UploadNotification>()

            videos.forEach { video ->
                if (video.url in seenVideos) return@forEach
                seenVideos += video.url
                if (!firstCheck) {
                    created += UploadNotification(
                        videoUrl = video.url,
                        serviceId = video.serviceId,
                        videoTitle = video.title,
                        channelUrl = channel.url,
                        channelName = channel.name,
                        thumbnailUrl = video.thumbnailUrl,
                        uploadDate = video.uploadDate,
                        discoveredAt = now
                    )
                }
            }

            val boundedSeen = seenVideos.takeLast(MAX_SEEN_VIDEOS)
            seenVideos.clear()
            seenVideos += boundedSeen
            if (firstCheck) {
                initializedChannels += channel.url
                persistStringList(KEY_INITIALIZED, initializedChannels.toList())
            }

            if (created.isEmpty()) {
                persistStringList(KEY_SEEN, seenVideos)
                return emptyList()
            }

            val updated = (created + _notifications.value)
                .distinctBy { it.videoUrl }
                .take(MAX_NOTIFICATIONS)
            _notifications.value = updated
            persistStringList(KEY_SEEN, seenVideos)
            persistNotifications(updated)
            return created
        }
    }

    /**
     * Marks one notification as read.
     */
    fun markRead(videoUrl: String) {
        synchronized(lock) {
            val updated = _notifications.value.map {
                if (it.videoUrl == videoUrl) it.copy(read = true) else it
            }
            if (updated == _notifications.value) return
            _notifications.value = updated
            persistNotifications(updated)
        }
    }

    /**
     * Marks every notification as read.
     */
    fun markAllRead() {
        synchronized(lock) {
            if (_notifications.value.none { !it.read }) return
            val updated = _notifications.value.map { it.copy(read = true) }
            _notifications.value = updated
            persistNotifications(updated)
        }
    }

    /**
     * Removes every notification. The seen videos stay recorded, so clearing the list does not
     * resurrect old uploads on the next check.
     */
    fun clear() {
        synchronized(lock) {
            _notifications.value = emptyList()
            settings.remove(KEY_NOTIFICATIONS)
        }
    }

    /**
     * Forgets the current uploads of a channel, so the next check records them silently again.
     * Used when a channel is unsubscribed from and later subscribed to anew.
     */
    fun resetChannel(channelUrl: String) {
        synchronized(lock) {
            if (initializedChannels.remove(channelUrl)) {
                persistStringList(KEY_INITIALIZED, initializedChannels.toList())
            }
        }
    }

    private fun loadNotifications(): List<UploadNotification> {
        val stored = settings.getStringOrNull(KEY_NOTIFICATIONS) ?: return emptyList()
        return try {
            json.decodeFromString<List<StoredNotification>>(stored)
                .map { it.toNotification() }
        } catch (exception: Exception) {
            Logger.w(
                messageString = "The upload notifications could not be read",
                throwable = exception
            )
            emptyList()
        }
    }

    private fun persistNotifications(items: List<UploadNotification>) {
        try {
            val stored = items.map { StoredNotification.from(it) }
            settings.putString(KEY_NOTIFICATIONS, json.encodeToString(stored))
        } catch (exception: Exception) {
            Logger.w(
                messageString = "The upload notifications could not be saved",
                throwable = exception
            )
        }
    }

    private fun loadStringList(key: String): List<String> {
        val stored = settings.getStringOrNull(key) ?: return emptyList()
        return try {
            json.decodeFromString<List<String>>(stored)
        } catch (exception: Exception) {
            Logger.w(messageString = "The notification state could not be read", throwable = exception)
            emptyList()
        }
    }

    private fun persistStringList(key: String, values: List<String>) {
        try {
            settings.putString(key, json.encodeToString(values))
        } catch (exception: Exception) {
            Logger.w(
                messageString = "The notification state could not be saved",
                throwable = exception
            )
        }
    }

    @Serializable
    private data class StoredNotification(
        val videoUrl: String,
        val serviceId: Int,
        val videoTitle: String,
        val channelUrl: String,
        val channelName: String,
        val thumbnailUrl: String? = null,
        val uploadDate: String? = null,
        val discoveredAt: Long = 0L,
        val read: Boolean = false
    ) {
        fun toNotification() = UploadNotification(
            videoUrl = videoUrl,
            serviceId = serviceId,
            videoTitle = videoTitle,
            channelUrl = channelUrl,
            channelName = channelName,
            thumbnailUrl = thumbnailUrl,
            uploadDate = uploadDate,
            discoveredAt = discoveredAt,
            read = read
        )

        companion object {
            fun from(item: UploadNotification) = StoredNotification(
                videoUrl = item.videoUrl,
                serviceId = item.serviceId,
                videoTitle = item.videoTitle,
                channelUrl = item.channelUrl,
                channelName = item.channelName,
                thumbnailUrl = item.thumbnailUrl,
                uploadDate = item.uploadDate,
                discoveredAt = item.discoveredAt,
                read = item.read
            )
        }
    }

    private companion object {
        const val KEY_NOTIFICATIONS = "upload_notifications_v1"
        const val KEY_SEEN = "upload_notifications_seen_v1"
        const val KEY_INITIALIZED = "upload_notifications_initialized_v1"
        const val MAX_NOTIFICATIONS = 100
        const val MAX_SEEN_VIDEOS = 10_000
        const val MAX_UPLOADS_PER_CHANNEL = 30
    }
}
